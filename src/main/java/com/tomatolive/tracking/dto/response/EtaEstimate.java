package com.tomatolive.tracking.dto.response;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.tracking.enums.EtaStage;

public record EtaEstimate(
		@JsonProperty("order_id") String orderId,
		@JsonProperty("eta_seconds") Long etaSeconds,
		EtaStage stage,
		@JsonProperty("remaining_prep_seconds") long remainingPrepSeconds,
		@JsonProperty("rider_to_restaurant_seconds") Long riderToRestaurantSeconds,
		@JsonProperty("restaurant_to_customer_seconds") Long restaurantToCustomerSeconds,
		@JsonProperty("rider_to_customer_seconds") Long riderToCustomerSeconds,
		@JsonProperty("road_factor") double roadFactor,
		@JsonProperty("average_speed_kmh") double averageSpeedKmh,
		@JsonProperty("batched_order_count") int batchedOrderCount,
		@JsonProperty("route_stop_order") int routeStopOrder,
		@JsonProperty("calculated_at") Instant calculatedAt
) {
}
