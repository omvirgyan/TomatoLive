package com.tomatolive.order.dto.request;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateOrderRequest(
		@JsonProperty("restaurant_id")
		@JsonAlias("restaurantId")
		@NotNull(message = "restaurant_id is required")
		Long restaurantId,

		@NotEmpty(message = "items must not be empty")
		@Size(max = 100, message = "items must contain at most 100 entries")
		List<@Valid OrderItemRequest> items,

		@Valid
		DropLocation drop,

		@JsonProperty("drop_lat")
		@JsonAlias({"dropLat", "lat"})
		Double dropLat,

		@JsonProperty("drop_lng")
		@JsonAlias({"dropLng", "lng"})
		Double dropLng
) {

	public Double resolvedDropLat() {
		return drop != null && drop.lat() != null ? drop.lat() : dropLat;
	}

	public Double resolvedDropLng() {
		return drop != null && drop.lng() != null ? drop.lng() : dropLng;
	}

	public record DropLocation(Double lat, Double lng) {
	}

	public record OrderItemRequest(
			@NotBlank(message = "item name is required")
			@Size(max = 200, message = "item name must be at most 200 characters")
			String name,

			@JsonProperty("qty")
			@JsonAlias("quantity")
			@NotNull(message = "qty is required")
			@Min(value = 1, message = "qty must be greater than 0")
			@Max(value = 100, message = "qty must be at most 100")
			Integer qty,

			@JsonProperty("price")
			@JsonAlias({"unit_price", "unitPrice"})
			@NotNull(message = "price is required")
			@Min(value = 0, message = "price must be >= 0")
			Long price
	) {
	}

}
