package com.tomatolive.delay.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;

public record AdminDelaysResponse(
		@JsonProperty("generated_at") Instant generatedAt,
		@JsonProperty("total_delayed") int totalDelayed,
		Map<String, Long> summary,
		List<DelayedOrderResponse> delays
) {
}
