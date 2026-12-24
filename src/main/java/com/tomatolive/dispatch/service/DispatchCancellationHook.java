package com.tomatolive.dispatch.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import com.tomatolive.dispatch.entity.Offer;
import com.tomatolive.dispatch.enums.OfferStatus;
import com.tomatolive.dispatch.repository.OfferRepository;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.service.OrderQueryService;
import com.tomatolive.order.state.OrderCancellationOfferHook;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.service.RiderService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class DispatchCancellationHook implements OrderCancellationOfferHook {

	private final OfferRepository offerRepository;
	private final RiderService riderService;
	private final OrderQueryService orderQueryService;
	private final Clock clock;

	public DispatchCancellationHook(
			OfferRepository offerRepository,
			RiderService riderService,
			OrderQueryService orderQueryService,
			Clock clock
	) {
		this.offerRepository = offerRepository;
		this.riderService = riderService;
		this.orderQueryService = orderQueryService;
		this.clock = clock;
	}

	/**
	 * Invoked inside OrderStateTransactionService while the order row lock is ALREADY held.
	 * Acquires locks in global order (order -> rider -> offer), cancels any pending offer,
	 * and releases the rider's reserved capacity slot.
	 */
	@Override
	@Transactional
	public void onOrderCancelled(Order lockedOrder) {
		Optional<Offer> pendingOpt = offerRepository.findFirstByOrderIdAndStatus(
				lockedOrder.getId(),
				OfferStatus.PENDING
		);
		if (pendingOpt.isEmpty()) {
			return;
		}

		Offer pendingMeta = pendingOpt.get();
		Rider rider = riderService.lockRiderForUpdate(pendingMeta.getRiderId());
		Optional<Offer> lockedOfferOpt = offerRepository.findByIdForUpdate(pendingMeta.getId());
		if (lockedOfferOpt.isEmpty() || lockedOfferOpt.get().getStatus() != OfferStatus.PENDING) {
			return;
		}

		Instant now = clock.instant();
		Offer offer = lockedOfferOpt.get();
		offer.setStatus(OfferStatus.CANCELLED);
		offer.setUpdatedAt(now);
		offerRepository.save(offer);

		riderService.releaseReservedSlot(rider, now);
		orderQueryService.recordEvent(
				lockedOrder.getId(),
				"OFFER_CANCELLED",
				Map.of("offer_id", offer.getId(), "rider_id", rider.getId(), "reason", "order_cancelled"),
				now
		);
	}

}
