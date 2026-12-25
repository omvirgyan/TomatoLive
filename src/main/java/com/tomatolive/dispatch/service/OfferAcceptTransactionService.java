package com.tomatolive.dispatch.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;

import com.tomatolive.common.exception.ConflictException;
import com.tomatolive.common.exception.ForbiddenException;
import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.dispatch.dto.response.OfferAcceptResponse;
import com.tomatolive.dispatch.entity.Offer;
import com.tomatolive.dispatch.enums.OfferStatus;
import com.tomatolive.dispatch.repository.OfferLockTarget;
import com.tomatolive.dispatch.repository.OfferRepository;
import com.tomatolive.dispatch.transformer.OfferTransformer;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.service.OrderQueryService;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.service.RiderService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OfferAcceptTransactionService {

	private final OfferRepository offerRepository;
	private final OrderQueryService orderQueryService;
	private final RiderService riderService;
	private final OfferTransformer offerTransformer;
	private final Clock clock;

	/**
	 * Accepts an offer with strict lock order: order -> rider -> offer.
	 * Guarantees accept vs expiry and parallel accepts have at most one winner.
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public OfferAcceptResponse acceptInNewTransaction(Long riderId, Long offerId) {
		OfferLockTarget target = offerRepository.findLockTargetById(offerId)
				.orElseThrow(() -> new ResourceNotFoundException("OFFER_NOT_FOUND", "Offer not found"));

		if (!Objects.equals(target.riderId(), riderId)) {
			throw new ForbiddenException("OFFER_OWNERSHIP_REQUIRED", "Offer does not belong to this rider");
		}

		// Lock order: 1. order -> 2. rider -> 3. offer (Offer entity is loaded ONLY after locks are held)
		Order order = orderQueryService.lockOrderForUpdate(target.orderId());
		Rider rider = riderService.lockRiderForUpdate(target.riderId());
		Offer offer = offerRepository.findByIdForUpdate(offerId)
				.orElseThrow(() -> new ResourceNotFoundException("OFFER_NOT_FOUND", "Offer not found"));

		if (!Objects.equals(offer.getRiderId(), riderId)) {
			throw new ForbiddenException("OFFER_OWNERSHIP_REQUIRED", "Offer does not belong to this rider");
		}

		// Idempotent repeat accept by the same winning rider
		if (offer.getStatus() == OfferStatus.ACCEPTED && Objects.equals(order.getRiderId(), riderId)) {
			return offerTransformer.toOfferAcceptResponse(offer, order.getStatus());
		}

		Instant now = clock.instant();
		if (offer.getStatus() != OfferStatus.PENDING || !offer.getExpiresAt().isAfter(now)) {
			throw new ConflictException("OFFER_EXPIRED", "Offer is no longer pending or has expired");
		}

		if (order.getStatus() != OrderStatus.READY || order.getRiderId() != null) {
			throw new ConflictException("ORDER_NOT_ASSIGNABLE", "Order is not READY or already has an assigned rider");
		}

		offer.setStatus(OfferStatus.ACCEPTED);
		offer.setUpdatedAt(now);
		offerRepository.save(offer);

		riderService.confirmReservedSlotToActive(rider, now);
		orderQueryService.assignRiderToLockedOrder(order, riderId, now);
		orderQueryService.recordEvent(
				order.getId(),
				"OFFER_ACCEPTED",
				Map.of("offer_id", offer.getId(), "rider_id", riderId),
				now
		);

		return offerTransformer.toOfferAcceptResponse(offer, order.getStatus());
	}

}
