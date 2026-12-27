package com.tomatolive.tracking.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.tomatolive.common.exception.ServiceUnavailableException;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.service.OrderQueryService;
import com.tomatolive.restaurant.entity.Restaurant;
import com.tomatolive.restaurant.service.RestaurantService;
import com.tomatolive.rider.service.RiderLocationService;
import com.tomatolive.rider.service.RiderLocationService.LiveRiderLocation;
import com.tomatolive.tracking.dto.response.EtaEstimate;
import com.tomatolive.tracking.enums.EtaStage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class EtaCalculationService {

	private static final double EARTH_RADIUS_KM = 6_371.0;

	private final OrderQueryService orderQueryService;
	private final RestaurantService restaurantService;
	private final RiderLocationService riderLocationService;
	private final TrackingProperties properties;
	private final Clock clock;

	/**
	 * Calculates grounded ETA using current order state, restaurant location,
	 * customer drop coordinates, live Redis rider location, and multi-stop
	 * route order when the assigned rider is carrying batched orders.
	 */
	public EtaEstimate calculateEta(Order order) {
		Optional<LiveRiderLocation> liveLocation = Optional.empty();
		if (order.getRiderId() != null) {
			try {
				liveLocation = riderLocationService.getFreshLocation(order.getRiderId());
			} catch (ServiceUnavailableException ex) {
				log.warn("Redis unavailable during ETA lookup for orderId={} riderId={}",
						order.getId(), order.getRiderId());
			}
		}
		return calculateEtaWithRiderCoords(
				order,
				liveLocation.map(LiveRiderLocation::lat).orElse(null),
				liveLocation.map(LiveRiderLocation::lng).orElse(null)
		);
	}

	/**
	 * Calculates ETA using explicitly supplied rider coordinates (avoids extra Redis round-trip
	 * when triggered directly by a rider location ping).
	 */
	public EtaEstimate calculateEtaWithRiderCoords(Order order, Double riderLat, Double riderLng) {
		Instant now = clock.instant();
		String orderIdStr = String.valueOf(order.getId());

		if (order.getStatus() == OrderStatus.DELIVERED) {
			return new EtaEstimate(
					orderIdStr, 0L, EtaStage.COMPLETED,
					0L, null, null, 0L,
					properties.getRoadFactor(), properties.getAverageSpeedKmh(), 1, 1, now
			);
		}
		if (order.getStatus() == OrderStatus.CANCELLED) {
			return new EtaEstimate(
					orderIdStr, null, EtaStage.CANCELLED,
					0L, null, null, null,
					properties.getRoadFactor(), properties.getAverageSpeedKmh(), 1, 0, now
			);
		}

		// Bonus: Multi-stop route ETA when the assigned rider carries 2+ active batched orders
		if (order.getRiderId() != null) {
			List<Order> activeOrders = resolveActiveOrdersForRider(order);
			if (activeOrders.size() >= 2) {
				return calculateBatchedRouteEta(order, activeOrders, riderLat, riderLng, now);
			}
		}

		Restaurant restaurant = restaurantService.getRequiredById(order.getRestaurantId());
		double restLat = restaurant.getLat().doubleValue();
		double restLng = restaurant.getLng().doubleValue();
		double dropLat = order.getDropLat().doubleValue();
		double dropLng = order.getDropLng().doubleValue();

		// After pickup: rider-to-customer travel time
		if (order.getStatus() == OrderStatus.PICKED_UP) {
			long travelSeconds;
			if (riderLat != null && riderLng != null) {
				travelSeconds = estimateTravelSeconds(riderLat, riderLng, dropLat, dropLng);
			} else {
				travelSeconds = estimateTravelSeconds(restLat, restLng, dropLat, dropLng);
			}
			return new EtaEstimate(
					orderIdStr, travelSeconds, EtaStage.AFTER_PICKUP,
					0L, null, null, travelSeconds,
					properties.getRoadFactor(), properties.getAverageSpeedKmh(), 1, 1, now
			);
		}

		// Before pickup (PLACED, ACCEPTED, READY):
		// max(remaining prep time, rider-to-restaurant travel time) + restaurant-to-customer travel time
		long remainingPrepSeconds = computeRemainingPrepSeconds(order, now);
		long restaurantToCustomerSeconds = estimateTravelSeconds(restLat, restLng, dropLat, dropLng);
		Long riderToRestaurantSeconds = (riderLat != null && riderLng != null)
				? estimateTravelSeconds(riderLat, riderLng, restLat, restLng)
				: null;

		long pickupReadySeconds = Math.max(
				remainingPrepSeconds,
				riderToRestaurantSeconds == null ? 0L : riderToRestaurantSeconds
		);
		long totalEtaSeconds = pickupReadySeconds + restaurantToCustomerSeconds;

		return new EtaEstimate(
				orderIdStr, totalEtaSeconds, EtaStage.BEFORE_PICKUP,
				remainingPrepSeconds, riderToRestaurantSeconds, restaurantToCustomerSeconds, null,
				properties.getRoadFactor(), properties.getAverageSpeedKmh(), 1, 1, now
		);
	}

	/**
	 * Computes cumulative multi-stop route ETA for batched orders carried by the same rider:
	 * 1. Visits all remaining unpicked restaurants (deduplicated by restaurantId, nearest-next),
	 *    waiting for max(remainingPrep) across orders at each restaurant.
	 * 2. Visits all active drop-off stops in nearest-next route order from the last pickup
	 *    (or live rider location if all orders are already PICKED_UP).
	 */
	private EtaEstimate calculateBatchedRouteEta(
			Order targetOrder,
			List<Order> activeOrders,
			Double riderLat,
			Double riderLng,
			Instant now
	) {
		Map<Long, Restaurant> restaurantCache = new HashMap<>();
		for (Order o : activeOrders) {
			restaurantCache.computeIfAbsent(o.getRestaurantId(), restaurantService::getRequiredById);
		}

		// Group unpicked orders by restaurantId
		Map<Long, Long> maxPrepByRestaurant = new LinkedHashMap<>();
		for (Order o : activeOrders) {
			if (o.getStatus() != OrderStatus.PICKED_UP) {
				long prep = computeRemainingPrepSeconds(o, now);
				maxPrepByRestaurant.merge(o.getRestaurantId(), prep, Math::max);
			}
		}

		Restaurant targetRest = restaurantCache.get(targetOrder.getRestaurantId());
		double curLat = riderLat != null ? riderLat : targetRest.getLat().doubleValue();
		double curLng = riderLng != null ? riderLng : targetRest.getLng().doubleValue();
		long elapsedSeconds = 0L;

		// 1. Pickup stops (nearest restaurant first)
		List<Long> remainingRestaurants = new ArrayList<>(maxPrepByRestaurant.keySet());
		Long targetRiderToRestSeconds = null;
		while (!remainingRestaurants.isEmpty()) {
			Long nearestRestId = null;
			long bestTravel = Long.MAX_VALUE;
			for (Long restId : remainingRestaurants) {
				Restaurant r = restaurantCache.get(restId);
				long travel = estimateTravelSeconds(curLat, curLng, r.getLat().doubleValue(), r.getLng().doubleValue());
				if (travel < bestTravel || (travel == bestTravel && (nearestRestId == null || restId < nearestRestId))) {
					bestTravel = travel;
					nearestRestId = restId;
				}
			}
			remainingRestaurants.remove(nearestRestId);
			Restaurant chosen = restaurantCache.get(nearestRestId);
			elapsedSeconds = Math.max(elapsedSeconds + bestTravel, maxPrepByRestaurant.get(nearestRestId));
			if (nearestRestId.equals(targetOrder.getRestaurantId())) {
				targetRiderToRestSeconds = bestTravel;
			}
			curLat = chosen.getLat().doubleValue();
			curLng = chosen.getLng().doubleValue();
		}

		// 2. Drop-off stops (nearest-next greedy route order)
		List<Order> remainingDrops = new ArrayList<>(activeOrders);
		int stopNumber = 0;
		int targetStopOrder = 1;
		long targetEtaSeconds = elapsedSeconds;
		while (!remainingDrops.isEmpty()) {
			Order nearestDrop = null;
			long bestLeg = Long.MAX_VALUE;
			for (Order candidate : remainingDrops) {
				long leg = estimateTravelSeconds(
						curLat, curLng,
						candidate.getDropLat().doubleValue(),
						candidate.getDropLng().doubleValue()
				);
				if (leg < bestLeg || (leg == bestLeg && (nearestDrop == null || candidate.getId() < nearestDrop.getId()))) {
					bestLeg = leg;
					nearestDrop = candidate;
				}
			}
			remainingDrops.remove(nearestDrop);
			elapsedSeconds += bestLeg;
			stopNumber++;
			curLat = nearestDrop.getDropLat().doubleValue();
			curLng = nearestDrop.getDropLng().doubleValue();

			if (nearestDrop.getId().equals(targetOrder.getId())) {
				targetEtaSeconds = elapsedSeconds;
				targetStopOrder = stopNumber;
				break;
			}
		}

		EtaStage stage = targetOrder.getStatus() == OrderStatus.PICKED_UP
				? EtaStage.AFTER_PICKUP
				: EtaStage.BEFORE_PICKUP;
		long targetRestToCust = estimateTravelSeconds(
				targetRest.getLat().doubleValue(), targetRest.getLng().doubleValue(),
				targetOrder.getDropLat().doubleValue(), targetOrder.getDropLng().doubleValue()
		);

		return new EtaEstimate(
				String.valueOf(targetOrder.getId()),
				targetEtaSeconds,
				stage,
				computeRemainingPrepSeconds(targetOrder, now),
				targetRiderToRestSeconds,
				stage == EtaStage.BEFORE_PICKUP ? targetRestToCust : null,
				stage == EtaStage.AFTER_PICKUP ? targetEtaSeconds : null,
				properties.getRoadFactor(),
				properties.getAverageSpeedKmh(),
				activeOrders.size(),
				targetStopOrder,
				now
		);
	}

	private List<Order> resolveActiveOrdersForRider(Order targetOrder) {
		List<Order> dbActive = orderQueryService.findActiveOrdersByRiderId(targetOrder.getRiderId());
		List<Order> merged = new ArrayList<>();
		boolean foundTarget = false;
		for (Order existing : dbActive) {
			if (existing.getId().equals(targetOrder.getId())) {
				merged.add(targetOrder);
				foundTarget = true;
			} else {
				merged.add(existing);
			}
		}
		if (!foundTarget) {
			merged.add(targetOrder);
		}
		return merged;
	}

	public long estimateTravelSeconds(double fromLat, double fromLng, double toLat, double toLng) {
		double straightLineKm = haversineKm(fromLat, fromLng, toLat, toLng);
		double roadDistanceKm = straightLineKm * properties.getRoadFactor();
		double speedKmh = Math.max(1.0, properties.getAverageSpeedKmh());
		return Math.round((roadDistanceKm / speedKmh) * 3600.0);
	}

	public static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
		double dLat = Math.toRadians(lat2 - lat1);
		double dLng = Math.toRadians(lng2 - lng1);
		double rLat1 = Math.toRadians(lat1);
		double rLat2 = Math.toRadians(lat2);

		double sinLat = Math.sin(dLat / 2.0);
		double sinLng = Math.sin(dLng / 2.0);
		double a = sinLat * sinLat + Math.cos(rLat1) * Math.cos(rLat2) * sinLng * sinLng;
		double c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0.0, 1.0 - a)));
		return EARTH_RADIUS_KM * c;
	}

	private long computeRemainingPrepSeconds(Order order, Instant now) {
		if (order.getStatus() == OrderStatus.READY) {
			return 0L;
		}
		long defaultPrep = Math.max(0L, properties.getDefaultPrepTimeSeconds());
		if (order.getStatus() == OrderStatus.ACCEPTED && order.getAcceptedAt() != null) {
			long elapsed = Math.max(0L, Duration.between(order.getAcceptedAt(), now).getSeconds());
			return Math.max(0L, defaultPrep - elapsed);
		}
		return defaultPrep;
	}

}
