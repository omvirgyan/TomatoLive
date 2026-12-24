package com.tomatolive.dispatch.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.dispatch.enums.OfferStatus;
import com.tomatolive.order.enums.OrderStatus;

public record OfferAcceptResponse(
		@JsonProperty("offer_id") Long offerId,
		@JsonProperty("order_id") Long orderId,
		@JsonProperty("rider_id") Long riderId,
		OfferStatus status,
		@JsonProperty("order_status") OrderStatus orderStatus
) {
}
