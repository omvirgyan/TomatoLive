package com.tomatolive.payment.dto.request;

import com.fasterxml.jackson.annotation.JsonProperty;

public record PaymentWebhookPayload(
		String id,
		String type,
		PaymentWebhookData data
) {

	public record PaymentWebhookData(
			@JsonProperty("order_id") Long orderId,
			Long amount
	) {
	}

}
