package com.tomatolive.support.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.delay.enums.DelayReason;
import com.tomatolive.order.enums.OrderStatus;

/**
 * Exact Guide Section 13 response contract: {answer, order_id, status, delay_reason}.
 * Backend always fills order_id, status, and delay_reason directly from database/Redis state.
 */
public record SupportAnswerResponse(
		String answer,
		@JsonProperty("order_id") Long orderId,
		OrderStatus status,
		@JsonProperty("delay_reason") DelayReason delayReason
) {
}
