package com.tomatolive.delay.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.tomatolive.common.exception.ServiceUnavailableException;
import com.tomatolive.delay.dto.response.AdminDelaysResponse;
import com.tomatolive.delay.dto.response.DelayedOrderResponse;
import com.tomatolive.delay.enums.DelayReason;
import com.tomatolive.delay.transformer.DelayTransformer;
import com.tomatolive.dispatch.service.OfferQueryService;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderEvent;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.enums.PaymentStatus;
import com.tomatolive.order.service.OrderQueryService;
import com.tomatolive.rider.service.RiderLocationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class DelayClassificationService {

	private final OrderQueryService orderQueryService;
	private final OfferQueryService offerQueryService;
	private final RiderLocationService riderLocationService;
	private final DelayClassificationProperties properties;
	private final DelayTransformer delayTransformer;
	private final Clock clock;

	/**
	 * Deterministically classifies delay reason for a single order strictly from MySQL and Redis state:
	 * - PAYMENT_PENDING: PLACED and not PAID after 5 min
	 * - RESTAURANT_NOT_ACCEPTED: PLACED and PAID, not accepted after 5 min
	 * - PREP_SLOW: ACCEPTED and not READY 20 min after accepted_at
	 * - OFFERS_EXPIRED: READY, unassigned, and >= 2 expired offers
	 * - NO_RIDER: READY, unassigned, and order_events contains NO_RIDER
	 * - RIDER_SIGNAL_LOST: Assigned rider silent for >= 60 sec
	 * - TRANSIT_SLOW: PICKED_UP and past promised_eta
	 * - NONE: Otherwise
	 */
	@Transactional(readOnly = true)
	public DelayAssessment classifyOrder(Order order) {
		Instant now = clock.instant();
		OrderStatus status = order.getStatus();

		if (status == OrderStatus.DELIVERED || status == OrderStatus.CANCELLED) {
			return new DelayAssessment(DelayReason.NONE, "Order is already in terminal state " + status);
		}

		if (status == OrderStatus.PLACED) {
			if (order.getPaymentStatus() != PaymentStatus.PAID) {
				long ageSec = elapsedSeconds(order.getCreatedAt(), now);
				if (ageSec >= properties.getPaymentPendingThresholdSeconds()) {
					return new DelayAssessment(
							DelayReason.PAYMENT_PENDING,
							"Payment has remained pending for " + ageSec + " seconds"
					);
				}
				return new DelayAssessment(DelayReason.NONE, "Awaiting payment within normal window");
			}

			// Paid, waiting for restaurant acceptance
			List<OrderEvent> events = orderQueryService.getOrderEvents(order.getId());
			Instant paidSince = events.stream()
					.filter(e -> "PAYMENT_SUCCEEDED".equals(e.getType()))
					.map(OrderEvent::getCreatedAt)
					.findFirst()
					.orElse(order.getCreatedAt());
			long waitSec = elapsedSeconds(paidSince, now);
			if (waitSec >= properties.getRestaurantAcceptThresholdSeconds()) {
				return new DelayAssessment(
						DelayReason.RESTAURANT_NOT_ACCEPTED,
						"Restaurant has not accepted the paid order after " + waitSec + " seconds"
				);
			}
			return new DelayAssessment(DelayReason.NONE, "Awaiting restaurant acceptance within normal window");
		}

		if (status == OrderStatus.ACCEPTED) {
			Instant acceptedAt = order.getAcceptedAt() != null ? order.getAcceptedAt() : order.getUpdatedAt();
			long prepSec = elapsedSeconds(acceptedAt, now);
			if (prepSec >= properties.getPrepSlowThresholdSeconds()) {
				return new DelayAssessment(
						DelayReason.PREP_SLOW,
						"Order preparation has exceeded threshold (" + prepSec + " seconds since acceptance)"
				);
			}
			return new DelayAssessment(DelayReason.NONE, "Order is being prepared within normal window");
		}

		if (status == OrderStatus.READY) {
			if (order.getRiderId() != null) {
				Optional<DelayAssessment> signalLost = checkRiderSignalLost(order.getRiderId(), now);
				return signalLost.orElse(new DelayAssessment(DelayReason.NONE, "Rider assigned and active"));
			}

			long expiredCount = offerQueryService.countExpiredOffers(order.getId());
			if (expiredCount >= properties.getOffersExpiredMinCount()) {
				return new DelayAssessment(
						DelayReason.OFFERS_EXPIRED,
						expiredCount + " delivery offers have expired without rider acceptance"
				);
			}

			boolean hasNoRiderEvent = orderQueryService.getOrderEvents(order.getId()).stream()
					.anyMatch(e -> "NO_RIDER".equals(e.getType()));
			if (hasNoRiderEvent) {
				return new DelayAssessment(
						DelayReason.NO_RIDER,
						"No eligible nearby rider was available during dispatch"
				);
			}
			return new DelayAssessment(DelayReason.NONE, "Dispatch in progress");
		}

		if (status == OrderStatus.PICKED_UP) {
			if (order.getRiderId() != null) {
				Optional<DelayAssessment> signalLost = checkRiderSignalLost(order.getRiderId(), now);
				if (signalLost.isPresent()) {
					return signalLost.get();
				}
			}
			if (order.getPromisedEta() != null && now.isAfter(order.getPromisedEta())) {
				long overdueSec = elapsedSeconds(order.getPromisedEta(), now);
				return new DelayAssessment(
						DelayReason.TRANSIT_SLOW,
						"Order in transit is " + overdueSec + " seconds past promised ETA"
				);
			}
			return new DelayAssessment(DelayReason.NONE, "Order is in transit within promised ETA");
		}

		return new DelayAssessment(DelayReason.NONE, "On track");
	}

	@Transactional(readOnly = true)
	public AdminDelaysResponse getAdminDelaysReport(boolean includeNone) {
		Instant now = clock.instant();
		List<Order> activeOrders = orderQueryService.findAllActiveOrders();
		List<DelayedOrderResponse> results = new ArrayList<>();

		for (Order order : activeOrders) {
			DelayAssessment assessment = classifyOrder(order);
			if (includeNone || assessment.reason() != DelayReason.NONE) {
				results.add(delayTransformer.toDelayedOrderResponse(order, assessment.reason(), assessment.detail()));
			}
		}

		return delayTransformer.toAdminDelaysResponse(now, results);
	}

	private Optional<DelayAssessment> checkRiderSignalLost(Long riderId, Instant now) {
		try {
			Optional<Long> lastSeenMs = riderLocationService.getLastSeenEpochMillis(riderId);
			if (lastSeenMs.isEmpty()) {
				return Optional.of(new DelayAssessment(
						DelayReason.RIDER_SIGNAL_LOST,
						"Assigned rider " + riderId + " has no active location signal in Redis"
				));
			}
			long silentMs = now.toEpochMilli() - lastSeenMs.get();
			if (silentMs >= properties.getRiderSignalLostThresholdMs()) {
				return Optional.of(new DelayAssessment(
						DelayReason.RIDER_SIGNAL_LOST,
						"Assigned rider " + riderId + " has been silent for " + (silentMs / 1000L) + " seconds"
				));
			}
			return Optional.empty();
		} catch (ServiceUnavailableException ex) {
			log.warn("Redis unavailable while checking rider signal for riderId={}", riderId);
			return Optional.empty();
		}
	}

	private static long elapsedSeconds(Instant from, Instant to) {
		if (from == null || to == null) {
			return 0L;
		}
		return Math.max(0L, Duration.between(from, to).getSeconds());
	}

	public record DelayAssessment(DelayReason reason, String detail) {
	}

}
