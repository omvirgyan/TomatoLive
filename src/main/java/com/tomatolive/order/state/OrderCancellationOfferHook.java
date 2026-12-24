package com.tomatolive.order.state;

import com.tomatolive.order.entity.Order;

/**
 * Extension seam invoked inside the same MySQL transaction when an ACCEPTED/READY order is cancelled.
 * M6 implements this hook to cancel any pending offer and release reserved rider capacity.
 */
@FunctionalInterface
public interface OrderCancellationOfferHook {

	void onOrderCancelled(Order order);

}
