package com.tomatolive.order.state;

import java.time.Instant;

import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;

/**
 * Domain event published inside order state/payment transactions so M8 tracking
 * listeners (@TransactionalEventListener(AFTER_COMMIT)) only broadcast committed state.
 */
public record OrderStatusChangedEvent(
		Long orderId,
		OrderStatus status,
		PaymentStatus paymentStatus,
		Long riderId,
		Instant occurredAt
) {
}
