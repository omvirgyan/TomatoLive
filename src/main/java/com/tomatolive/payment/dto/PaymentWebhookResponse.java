package com.tomatolive.payment.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.order.entity.PaymentStatus;

public record PaymentWebhookResponse(
		String status,
		@JsonProperty("event_id") String eventId,
		@JsonProperty("order_id") Long orderId,
		@JsonProperty("payment_status") PaymentStatus paymentStatus
) {
}
