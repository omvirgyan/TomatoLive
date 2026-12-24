package com.tomatolive.evaluation.dto.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record EvalActorsRequest(
		@NotNull(message = "riders count is required")
		@Min(value = 0, message = "riders must be >= 0")
		@Max(value = 1000, message = "riders must be <= 1000")
		Integer riders,

		@NotNull(message = "restaurants count is required")
		@Min(value = 0, message = "restaurants must be >= 0")
		@Max(value = 1000, message = "restaurants must be <= 1000")
		Integer restaurants,

		@NotNull(message = "customers count is required")
		@Min(value = 0, message = "customers must be >= 0")
		@Max(value = 1000, message = "customers must be <= 1000")
		Integer customers,

		@NotNull(message = "near coordinates are required")
		@Valid
		NearCoordinates near,

		@JsonProperty("rider_capacity")
		@Min(value = 1, message = "rider_capacity must be >= 1")
		@Max(value = 20, message = "rider_capacity must be <= 20")
		Integer riderCapacity
) {

	public int effectiveRiderCapacity() {
		return riderCapacity == null ? 2 : riderCapacity;
	}

	public record NearCoordinates(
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

}
