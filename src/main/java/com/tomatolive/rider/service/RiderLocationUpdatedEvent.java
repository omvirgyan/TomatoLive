package com.tomatolive.rider.service;

import java.time.Instant;

/**
 * Domain event published when a rider updates location in Redis so M8 live tracking
 * can publish location/ETA updates for any active orders assigned to this rider.
 */
public record RiderLocationUpdatedEvent(
		Long riderId,
		double lat,
		double lng,
		Instant recordedAt
) {
}
