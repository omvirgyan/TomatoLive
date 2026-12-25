package com.tomatolive.tracking.dto.response;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.enums.PaymentStatus;

public record TrackingStatusEvent(
		String type,
		@JsonProperty("order_id") String orderId,
		OrderStatus status,
		@JsonProperty("payment_status") PaymentStatus paymentStatus,
		@JsonProperty("rider_id") Long riderId,
		@JsonProperty("eta_seconds") Long etaSeconds,
		@JsonProperty("promised_eta") Instant promisedEta,
		@JsonProperty("occurred_at") Instant occurredAt
) {
}
