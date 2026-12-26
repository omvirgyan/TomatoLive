package com.tomatolive.delay.dto.response;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.delay.enums.DelayReason;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.enums.PaymentStatus;

public record DelayedOrderResponse(
		@JsonProperty("order_id") Long orderId,
		@JsonProperty("customer_id") Long customerId,
		@JsonProperty("restaurant_id") Long restaurantId,
		@JsonProperty("rider_id") Long riderId,
		OrderStatus status,
		@JsonProperty("payment_status") PaymentStatus paymentStatus,
		@JsonProperty("delay_reason") DelayReason delayReason,
		String detail,
		@JsonProperty("promised_eta") Instant promisedEta,
		@JsonProperty("created_at") Instant createdAt
) {
}
