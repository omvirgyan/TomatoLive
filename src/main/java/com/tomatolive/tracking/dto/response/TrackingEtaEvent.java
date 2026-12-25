package com.tomatolive.tracking.dto.response;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.tracking.enums.EtaStage;

public record TrackingEtaEvent(
		String type,
		@JsonProperty("order_id") String orderId,
		@JsonProperty("eta_seconds") Long etaSeconds,
		EtaStage stage,
		@JsonProperty("calculated_at") Instant calculatedAt
) {
}
