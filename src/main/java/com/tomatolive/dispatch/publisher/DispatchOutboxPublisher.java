package com.tomatolive.dispatch.publisher;

import java.util.LinkedHashMap;
import java.util.Map;

import com.tomatolive.common.outbox.OutboxService;
import com.tomatolive.config.RabbitMqConfig;
import com.tomatolive.dispatch.service.DispatchProperties;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.state.OrderReadyOutboxHook;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class DispatchOutboxPublisher implements OrderReadyOutboxHook {

	private final OutboxService outboxService;
	private final DispatchProperties dispatchProperties;

	@Override
	public void onOrderReady(Order order) {
		enqueueDispatch(order.getId());
	}

	public void enqueueDispatch(Long orderId) {
		outboxService.enqueue(RabbitMqConfig.ROUTING_DISPATCH, Map.of("order_id", orderId));
	}

	public void enqueueDispatchRetry(Long orderId) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("order_id", orderId);
		if (dispatchProperties.getRetryDelayMs() < RabbitMqConfig.DISPATCH_RETRY_TTL_MS) {
			payload.put("ttl_ms", dispatchProperties.getRetryDelayMs());
		}
		outboxService.enqueue(RabbitMqConfig.ROUTING_DISPATCH_RETRY, payload);
	}

	public void enqueueOfferTimer(Long offerId, Long orderId) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("offer_id", offerId);
		payload.put("order_id", orderId);
		if (dispatchProperties.getOfferTtlMs() < RabbitMqConfig.OFFER_TIMER_TTL_MS) {
			payload.put("ttl_ms", dispatchProperties.getOfferTtlMs());
		}
		outboxService.enqueue(RabbitMqConfig.ROUTING_OFFER_TIMER, payload);
	}

}
