package com.tomatolive.order.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.enums.PaymentStatus;

public record OrderResponse(
		Long id,
		OrderStatus status,
		long total,
		@JsonProperty("payment_status") PaymentStatus paymentStatus,
		@JsonProperty("customer_id") Long customerId,
		@JsonProperty("restaurant_id") Long restaurantId,
		@JsonProperty("rider_id") Long riderId,
		DropCoordinates drop,
		List<OrderItemResponse> items,
		List<OrderEventResponse> events,
		@JsonProperty("promised_eta") Instant promisedEta,
		@JsonProperty("created_at") Instant createdAt,
		@JsonProperty("updated_at") Instant updatedAt
) {

	public record DropCoordinates(BigDecimal lat, BigDecimal lng) {
	}

	public record OrderItemResponse(Long id, String name, int qty, long price) {
	}

	public record OrderEventResponse(
			Long id,
			String type,
			Map<String, Object> detail,
			@JsonProperty("created_at") Instant createdAt
	) {
	}

}
