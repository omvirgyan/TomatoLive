package com.tomatolive.rider.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;

public record RiderProfileResponse(
		Long id,
		int capacity,
		@JsonProperty("active_count") int activeCount,
		@JsonProperty("reserved_count") int reservedCount,
		@JsonProperty("available_slots") int availableSlots,
		boolean online,
		Double lat,
		Double lng,
		@JsonProperty("last_seen_epoch_ms") Long lastSeenEpochMs
) {
}
