package com.tomatolive.rider.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;

public record RiderLocationResponse(
		@JsonProperty("rider_id") Long riderId,
		double lat,
		double lng,
		@JsonProperty("last_seen_epoch_ms") long lastSeenEpochMs
) {
}
