package com.tomatolive.order.dto.request;

import com.tomatolive.order.enums.OrderStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record UpdateOrderStatusRequest(
		@NotNull(message = "status is required")
		OrderStatus status,

		@Size(max = 250, message = "reason must be at most 250 characters")
		String reason
) {
}
