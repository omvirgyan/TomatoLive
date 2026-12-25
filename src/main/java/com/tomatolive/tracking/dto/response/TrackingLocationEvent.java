package com.tomatolive.tracking.dto.response;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonProperty;

public record TrackingLocationEvent(
		String type,
		@JsonProperty("order_id") String orderId,
		double lat,
		double lng,
		@JsonProperty("eta_seconds") Long etaSeconds,
		@JsonProperty("recorded_at") Instant recordedAt
) {
}
