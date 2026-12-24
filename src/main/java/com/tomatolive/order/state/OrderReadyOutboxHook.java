package com.tomatolive.order.state;

import com.tomatolive.order.entity.Order;

/**
 * Extension seam invoked inside the same MySQL transaction when an order transitions ACCEPTED -> READY.
 * M6 implements this hook to write the dispatch outbox event atomically.
 */
@FunctionalInterface
public interface OrderReadyOutboxHook {

	void onOrderReady(Order order);

}
