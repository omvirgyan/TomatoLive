package com.tomatolive.dispatch.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.tomatolive.dispatch.entity.Offer;
import com.tomatolive.dispatch.enums.OfferStatus;
import com.tomatolive.dispatch.publisher.DispatchOutboxPublisher;
import com.tomatolive.dispatch.repository.OfferRepository;
import com.tomatolive.dispatch.service.DispatchService.DispatchOutcome;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.service.OrderQueryService;
import com.tomatolive.restaurant.entity.Restaurant;
import com.tomatolive.restaurant.service.RestaurantService;
import com.tomatolive.rider.service.RiderLocationService;
import com.tomatolive.rider.service.RiderLocationService.NearbyRiderCandidate;
import com.tomatolive.rider.service.RiderService;
import com.tomatolive.tracking.service.EtaCalculationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class DispatchTransactionService {

	private final OrderQueryService orderQueryService;
	private final RestaurantService restaurantService;
	private final RiderService riderService;
	private final RiderLocationService riderLocationService;
	private final OfferRepository offerRepository;
	private final DispatchOutboxPublisher outboxPublisher;
	private final DispatchProperties properties;
	private final Clock clock;

	/**
	 * Executes the Guide Section 11 + Bonus Section 19 dispatch algorithm inside an isolated MySQL transaction:
	 * 1. Lock order first; stop unless READY, rider_id is NULL, and no pending offer exists.
	 * 2. Detect surge condition (unassigned READY orders > riders with free capacity) to widen radius/limit.
	 * 3. Optional batching: offer second order to a fresh rider heading to the same restaurant when drop
	 *    locations are within configured max distance, strictly preserving MySQL capacity constraints.
	 * 4. Standard / surge GEOSEARCH nearest fresh riders within effective radius; exclude cooldown riders
	 *    and pre-filter full riders via non-locking read.
	 * 5. Conditional SQL capacity reservation in MySQL -> insert PENDING offer + offer.timer outbox.
	 * 6. If none qualifies -> record NO_RIDER and enqueue dispatch.retry (5s) via outbox.
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public DispatchOutcome dispatchInNewTransaction(Long orderId) {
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

		Instant now = clock.instant();
		Set<Long> cooldownRiders = offerRepository.findRiderIdsOfferedSince(
				orderId,
				now.minusSeconds(properties.getCooldownSeconds())
		);

		boolean surgeActive = properties.isSurgeEnabled()
				&& (orderQueryService.countReadyUnassignedOrders() > riderService.countRidersWithFreeCapacity());
		double effectiveRadiusKm = surgeActive
				? properties.getSurgeSearchRadiusKm()
				: properties.getSearchRadiusKm();
		int effectiveLimit = surgeActive
				? properties.getSurgeSearchLimit()
				: properties.getSearchLimit();

		// Bonus: Same-restaurant batching when drops are close and rider still has free capacity
		if (properties.isBatchingEnabled()) {
			Optional<DispatchOutcome> batched = tryDispatchBatched(order, cooldownRiders, surgeActive, now);
			if (batched.isPresent()) {
				return batched.get();
			}
		}

		Restaurant restaurant = restaurantService.getRequiredById(order.getRestaurantId());
		List<NearbyRiderCandidate> candidates = riderLocationService.findNearestFreshRiders(
				restaurant.getLat().doubleValue(),
				restaurant.getLng().doubleValue(),
				effectiveRadiusKm,
				effectiveLimit
		);

		List<NearbyRiderCandidate> nonCooldownCandidates = candidates.stream()
				.filter(c -> !cooldownRiders.contains(c.riderId()))
				.toList();

		if (!nonCooldownCandidates.isEmpty()) {
			List<Long> candidateIds = nonCooldownCandidates.stream()
					.map(NearbyRiderCandidate::riderId)
					.toList();
			Set<Long> availableIds = riderService.findAvailableRiderIds(candidateIds);

			for (NearbyRiderCandidate candidate : nonCooldownCandidates) {
				Long riderId = candidate.riderId();
				if (!availableIds.contains(riderId)) {
					continue;
				}
				// Conditional SQL UPDATE in MySQL remains the sole authority for capacity reservation
				if (riderService.tryReserveCapacitySlot(riderId, now)) {
					Instant expiresAt = now.plusMillis(properties.getOfferTtlMs()).truncatedTo(ChronoUnit.SECONDS);
					Offer offer = offerRepository.saveAndFlush(new Offer(orderId, riderId, expiresAt, now));

					Map<String, Object> detail = new LinkedHashMap<>();
					detail.put("offer_id", offer.getId());
					detail.put("rider_id", riderId);
					detail.put("expires_at", expiresAt.toString());
					detail.put("surge_active", surgeActive);
					detail.put("effective_radius_km", effectiveRadiusKm);
					detail.put("batched", false);
					orderQueryService.recordEvent(orderId, "ORDER_OFFER_CREATED", detail, now);

					outboxPublisher.enqueueOfferTimer(offer.getId(), orderId);
					log.info("Dispatched offerId={} orderId={} to riderId={} (distanceKm={}, surge={}, radiusKm={})",
							offer.getId(), orderId, riderId, candidate.distanceKm(), surgeActive, effectiveRadiusKm);
					return DispatchOutcome.OFFERED;
				}
			}
		}

		Map<String, Object> noRiderDetail = new LinkedHashMap<>();
		noRiderDetail.put("candidates_checked", candidates.size());
		noRiderDetail.put("cooldown_excluded", cooldownRiders.size());
		noRiderDetail.put("surge_active", surgeActive);
		noRiderDetail.put("effective_radius_km", effectiveRadiusKm);
		orderQueryService.recordEvent(orderId, "NO_RIDER", noRiderDetail, now);

		outboxPublisher.enqueueDispatchRetry(orderId);
		log.info("No eligible rider for orderId={} (surge={}, radiusKm={}); recorded NO_RIDER and scheduled retry",
				orderId, surgeActive, effectiveRadiusKm);
		return DispatchOutcome.NO_RIDER;
	}

	private Optional<DispatchOutcome> tryDispatchBatched(
			Order order,
			Set<Long> cooldownRiders,
			boolean surgeActive,
			Instant now
	) {
		List<Order> sameRestaurantOrders = orderQueryService.findHeadingToSameRestaurantAssignedOrders(
				order.getRestaurantId(),
				order.getId()
		);
		if (sameRestaurantOrders.isEmpty()) {
			return Optional.empty();
		}

		double targetDropLat = order.getDropLat().doubleValue();
		double targetDropLng = order.getDropLng().doubleValue();
		double maxDropKm = properties.getBatchMaxDropDistanceKm();

		Map<Long, BatchCandidate> bestByRider = new LinkedHashMap<>();
		for (Order existing : sameRestaurantOrders) {
			Long riderId = existing.getRiderId();
			if (riderId == null || cooldownRiders.contains(riderId)) {
				continue;
			}
			double dropDistKm = EtaCalculationService.haversineKm(
					targetDropLat,
					targetDropLng,
					existing.getDropLat().doubleValue(),
					existing.getDropLng().doubleValue()
			);
			if (dropDistKm > maxDropKm) {
				continue;
			}
			if (!riderLocationService.isRiderFresh(riderId)) {
				continue;
			}
			BatchCandidate current = bestByRider.get(riderId);
			if (current == null || dropDistKm < current.dropDistanceKm()) {
				bestByRider.put(riderId, new BatchCandidate(riderId, existing.getId(), dropDistKm));
			}
		}

		if (bestByRider.isEmpty()) {
			return Optional.empty();
		}

		Set<Long> availableIds = riderService.findAvailableRiderIds(bestByRider.keySet());
		List<BatchCandidate> sortedCandidates = new ArrayList<>(bestByRider.values());
		sortedCandidates.sort(Comparator.comparingDouble(BatchCandidate::dropDistanceKm));

		for (BatchCandidate candidate : sortedCandidates) {
			Long riderId = candidate.riderId();
			if (!availableIds.contains(riderId)) {
				continue;
			}
			// Conditional SQL UPDATE in MySQL preserves active_count + reserved_count <= capacity
			if (riderService.tryReserveCapacitySlot(riderId, now)) {
				Instant expiresAt = now.plusMillis(properties.getOfferTtlMs()).truncatedTo(ChronoUnit.SECONDS);
				Offer offer = offerRepository.saveAndFlush(new Offer(order.getId(), riderId, expiresAt, now));

				Map<String, Object> detail = new LinkedHashMap<>();
				detail.put("offer_id", offer.getId());
				detail.put("rider_id", riderId);
				detail.put("expires_at", expiresAt.toString());
				detail.put("surge_active", surgeActive);
				detail.put("batched", true);
				detail.put("batched_with_order_id", candidate.existingOrderId());
				detail.put("drop_distance_km", Math.round(candidate.dropDistanceKm() * 1000.0) / 1000.0);
				orderQueryService.recordEvent(order.getId(), "ORDER_OFFER_CREATED", detail, now);

				outboxPublisher.enqueueOfferTimer(offer.getId(), order.getId());
				log.info("Dispatched BATCHED offerId={} orderId={} with existingOrderId={} to riderId={} (dropDistKm={})",
						offer.getId(), order.getId(), candidate.existingOrderId(), riderId,
						Math.round(candidate.dropDistanceKm() * 1000.0) / 1000.0);
				return Optional.of(DispatchOutcome.OFFERED);
			}
		}
		return Optional.empty();
	}

	private record BatchCandidate(Long riderId, Long existingOrderId, double dropDistanceKm) {
	}

}
