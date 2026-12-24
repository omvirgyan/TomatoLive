package com.tomatolive.dispatch.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import com.tomatolive.dispatch.entity.Offer;
import com.tomatolive.dispatch.enums.OfferStatus;
import com.tomatolive.dispatch.publisher.DispatchOutboxPublisher;
import com.tomatolive.dispatch.repository.OfferRepository;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.service.OrderQueryService;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.service.RiderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OfferExpiryTransactionService {

	private static final Logger log = LoggerFactory.getLogger(OfferExpiryTransactionService.class);

	private final OfferRepository offerRepository;
	private final OrderQueryService orderQueryService;
	private final RiderService riderService;
	private final DispatchOutboxPublisher outboxPublisher;
	private final Clock clock;

	public OfferExpiryTransactionService(
			OfferRepository offerRepository,
			OrderQueryService orderQueryService,
			RiderService riderService,
			DispatchOutboxPublisher outboxPublisher,
			Clock clock
	) {
		this.offerRepository = offerRepository;
		this.orderQueryService = orderQueryService;
		this.riderService = riderService;
		this.outboxPublisher = outboxPublisher;
		this.clock = clock;
	}

	/**
	 * Expires an overdue PENDING offer using the EXACT same lock order as accept:
	 * order -> rider -> offer. Releases reserved slot and requeues order for dispatch.
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public boolean expireInNewTransaction(Long offerId) {
		Optional<Offer> metaOpt = offerRepository.findById(offerId);
		if (metaOpt.isEmpty()) {
			return false;
		}
		Offer meta = metaOpt.get();

		// Lock order: 1. order -> 2. rider -> 3. offer
		Optional<Order> orderOpt = orderQueryService.findOrderForUpdateOptional(meta.getOrderId());
		if (orderOpt.isEmpty()) {
			return false;
		}
		Order order = orderOpt.get();
		Rider rider = riderService.lockRiderForUpdate(meta.getRiderId());
		Optional<Offer> offerOpt = offerRepository.findByIdForUpdate(offerId);
		if (offerOpt.isEmpty()) {
			return false;
		}

		Offer offer = offerOpt.get();
		if (offer.getStatus() != OfferStatus.PENDING) {
			return false;
		}
		Instant now = clock.instant();
		if (offer.getExpiresAt().isAfter(now)) {
			long remainingMs = offer.getExpiresAt().toEpochMilli() - now.toEpochMilli();
			if (remainingMs <= 1_500L) {
				// Absorb minor sub-second timer/rounding jitter instead of dropping a valid expiry timer
				try {
					Thread.sleep(remainingMs + 20L);
				} catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
					return false;
				}
				now = clock.instant();
			}
			if (offer.getExpiresAt().isAfter(now)) {
				return false;
			}
		}

		offer.setStatus(OfferStatus.EXPIRED);
		offer.setUpdatedAt(now);
		offerRepository.save(offer);

		riderService.releaseReservedSlot(rider, now);
		orderQueryService.recordEvent(
				order.getId(),
				"OFFER_EXPIRED",
				Map.of("offer_id", offer.getId(), "rider_id", rider.getId()),
				now
		);

		if (order.getStatus() == OrderStatus.READY && order.getRiderId() == null) {
			outboxPublisher.enqueueDispatch(order.getId());
		}

		log.info("Expired offerId={} orderId={} riderId={}; slot released and order requeued",
				offer.getId(), order.getId(), rider.getId());
		return true;
	}

}
