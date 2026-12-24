package com.tomatolive.rider.dto.request;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

public record RiderLocationUpdateRequest(
		@NotNull(message = "lat is required")
		@DecimalMin(value = "-90.0", message = "must be between -90 and 90")
		@DecimalMax(value = "90.0", message = "must be between -90 and 90")
		Double lat,

		@NotNull(message = "lng is required")
		@DecimalMin(value = "-180.0", message = "must be between -180 and 180")
		@DecimalMax(value = "180.0", message = "must be between -180 and 180")
		Double lng
) {
}
