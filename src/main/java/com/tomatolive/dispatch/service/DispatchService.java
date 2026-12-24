package com.tomatolive.dispatch.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.tomatolive.dispatch.entity.Offer;
import com.tomatolive.dispatch.enums.OfferStatus;
import com.tomatolive.dispatch.publisher.DispatchOutboxPublisher;
import com.tomatolive.dispatch.repository.OfferRepository;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.service.OrderQueryService;
import com.tomatolive.restaurant.entity.Restaurant;
import com.tomatolive.restaurant.service.RestaurantService;
import com.tomatolive.rider.service.RiderLocationService;
import com.tomatolive.rider.service.RiderLocationService.NearbyRiderCandidate;
import com.tomatolive.rider.service.RiderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DispatchService {

	private static final Logger log = LoggerFactory.getLogger(DispatchService.class);

	private final OrderQueryService orderQueryService;
	private final RestaurantService restaurantService;
	private final RiderService riderService;
	private final RiderLocationService riderLocationService;
	private final OfferRepository offerRepository;
	private final DispatchOutboxPublisher outboxPublisher;
	private final DispatchProperties properties;
	private final Clock clock;

	public DispatchService(
			OrderQueryService orderQueryService,
			RestaurantService restaurantService,
			RiderService riderService,
			RiderLocationService riderLocationService,
			OfferRepository offerRepository,
			DispatchOutboxPublisher outboxPublisher,
			DispatchProperties properties,
			Clock clock
	) {
		this.orderQueryService = orderQueryService;
		this.restaurantService = restaurantService;
		this.riderService = riderService;
		this.riderLocationService = riderLocationService;
		this.offerRepository = offerRepository;
		this.outboxPublisher = outboxPublisher;
		this.properties = properties;
		this.clock = clock;
	}

	/**
	 * Executes the Guide Section 11 dispatch algorithm inside a single MySQL transaction:
	 * 1. Lock order first.
	 * 2. Stop unless READY, rider_id is NULL, and no pending offer exists.
	 * 3. GEOSEARCH 20 nearest fresh riders within 5 km.
	 * 4. Exclude stale riders (done in RiderLocationService) and riders offered this order in prior 2 minutes.
	 * 5. Nearest-first conditional SQL capacity reservation in MySQL -> insert PENDING offer + offer.timer outbox.
	 * 6. If none qualifies -> record NO_RIDER and enqueue dispatch.retry (5s) via outbox.
	 */
	@Transactional
	public DispatchOutcome dispatchOrder(Long orderId) {
		Optional<Order> orderOpt = orderQueryService.findOrderForUpdateOptional(orderId);
		if (orderOpt.isEmpty()) {
			log.debug("Dispatch skipped: orderId={} not found", orderId);
			return DispatchOutcome.SKIPPED;
		}

		Order order = orderOpt.get();
		if (order.getStatus() != OrderStatus.READY
				|| order.getRiderId() != null
				|| offerRepository.existsByOrderIdAndStatus(orderId, OfferStatus.PENDING)) {
			log.debug("Dispatch skipped (idempotent): orderId={} status={} riderId={}",
					orderId, order.getStatus(), order.getRiderId());
			return DispatchOutcome.SKIPPED;
		}

		Restaurant restaurant = restaurantService.getRequiredById(order.getRestaurantId());
		List<NearbyRiderCandidate> candidates = riderLocationService.findNearestFreshRiders(
				restaurant.getLat().doubleValue(),
				restaurant.getLng().doubleValue(),
				properties.getSearchRadiusKm(),
				properties.getSearchLimit()
		);

		Instant now = clock.instant();
		Set<Long> cooldownRiders = offerRepository.findRiderIdsOfferedSince(
				orderId,
				now.minusSeconds(properties.getCooldownSeconds())
		);

		for (NearbyRiderCandidate candidate : candidates) {
			Long riderId = candidate.riderId();
			if (cooldownRiders.contains(riderId)) {
				continue;
			}
			// Conditional SQL UPDATE in MySQL is the sole authority for capacity reservation
			if (riderService.tryReserveCapacitySlot(riderId, now)) {
				// Truncate to whole seconds so MySQL TIMESTAMP storage never rounds expires_at past the RabbitMQ timer
				Instant expiresAt = now.plusMillis(properties.getOfferTtlMs()).truncatedTo(ChronoUnit.SECONDS);
				Offer offer = offerRepository.saveAndFlush(new Offer(orderId, riderId, expiresAt, now));

				orderQueryService.recordEvent(
						orderId,
						"ORDER_OFFER_CREATED",
						Map.of("offer_id", offer.getId(), "rider_id", riderId, "expires_at", expiresAt.toString()),
						now
				);
				outboxPublisher.enqueueOfferTimer(offer.getId(), orderId);
				log.info("Dispatched offerId={} orderId={} to riderId={} (distanceKm={})",
						offer.getId(), orderId, riderId, candidate.distanceKm());
				return DispatchOutcome.OFFERED;
			}
		}

		orderQueryService.recordEvent(
				orderId,
				"NO_RIDER",
				Map.of("candidates_checked", candidates.size(), "cooldown_excluded", cooldownRiders.size()),
				now
		);
		outboxPublisher.enqueueDispatchRetry(orderId);
		log.info("No eligible rider for orderId={}; recorded NO_RIDER and scheduled retry", orderId);
		return DispatchOutcome.NO_RIDER;
	}

	public enum DispatchOutcome {
		OFFERED,
		NO_RIDER,
		SKIPPED
	}

}
