package com.tomatolive.support.dto.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record AskSupportRequest(
		@JsonProperty("order_id")
		@NotNull(message = "order_id is required")
		@Positive(message = "order_id must be positive")
		Long orderId,

		@NotBlank(message = "question must not be blank")
		@Size(max = 500, message = "question must be at most 500 characters")
		String question
) {
}
