package com.tomatolive.tracking.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import com.tomatolive.common.exception.ServiceUnavailableException;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.enums.OrderStatus;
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

	private final RestaurantService restaurantService;
	private final RiderLocationService riderLocationService;
	private final TrackingProperties properties;
	private final Clock clock;

	/**
	 * Calculates grounded ETA using current order state, restaurant location,
	 * customer drop coordinates, and live Redis rider location (when available).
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
					properties.getRoadFactor(), properties.getAverageSpeedKmh(), now
			);
		}
		if (order.getStatus() == OrderStatus.CANCELLED) {
			return new EtaEstimate(
					orderIdStr, null, EtaStage.CANCELLED,
					0L, null, null, null,
					properties.getRoadFactor(), properties.getAverageSpeedKmh(), now
			);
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
					properties.getRoadFactor(), properties.getAverageSpeedKmh(), now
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
				properties.getRoadFactor(), properties.getAverageSpeedKmh(), now
		);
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
