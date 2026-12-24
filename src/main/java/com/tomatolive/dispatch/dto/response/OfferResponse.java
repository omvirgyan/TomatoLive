package com.tomatolive.dispatch.dto.response;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.dispatch.enums.OfferStatus;

public record OfferResponse(
		Long id,
		@JsonProperty("order_id") Long orderId,
		@JsonProperty("rider_id") Long riderId,
		OfferStatus status,
		@JsonProperty("expires_at") Instant expiresAt,
		@JsonProperty("created_at") Instant createdAt
) {
}
