package com.tomatolive.tracking.service;

import java.util.List;

import com.tomatolive.order.entity.Order;
import com.tomatolive.order.service.OrderQueryService;
import com.tomatolive.order.state.OrderStatusChangedEvent;
import com.tomatolive.rider.service.RiderLocationUpdatedEvent;
import com.tomatolive.tracking.dto.response.EtaEstimate;
import com.tomatolive.tracking.dto.response.TrackingEtaEvent;
import com.tomatolive.tracking.dto.response.TrackingLocationEvent;
import com.tomatolive.tracking.dto.response.TrackingStatusEvent;
import com.tomatolive.tracking.transformer.TrackingEventTransformer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.ObjectMapper;

@Slf4j
@Service
@RequiredArgsConstructor
public class TrackingPublisherService {

	public static final String CHANNEL_PREFIX = "order:";

	private final StringRedisTemplate redisTemplate;
	private final OrderQueryService orderQueryService;
	private final EtaCalculationService etaCalculationService;
	private final TrackingEventTransformer eventTransformer;
	private final ObjectMapper objectMapper;

	public static String channelForOrder(Long orderId) {
		return CHANNEL_PREFIX + orderId;
	}

	/**
	 * Broadcasts committed order status & ETA changes to Redis channel `order:{id}`.
	 * Using AFTER_COMMIT guarantees rolled-back transactions never broadcast phantom events.
	 */
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	public void onOrderStatusChanged(OrderStatusChangedEvent event) {
		try {
			Order order = orderQueryService.getRequiredOrderById(event.orderId());
			EtaEstimate eta = etaCalculationService.calculateEta(order);
			TrackingStatusEvent statusEvent = eventTransformer.toStatusEvent(order, eta.etaSeconds(), event.occurredAt());
			TrackingEtaEvent etaEvent = eventTransformer.toEtaEvent(eta);

			publish(order.getId(), statusEvent);
			publish(order.getId(), etaEvent);
		} catch (Exception ex) {
			log.warn("Failed to publish post-commit tracking status for orderId={}: {}",
					event.orderId(), ex.getMessage());
		}
	}

	/**
	 * Broadcasts live rider location & recalculated ETA to Redis channel `order:{id}`
	 * for every active order currently assigned to the pinging rider.
	 */
	@EventListener
	public void onRiderLocationUpdated(RiderLocationUpdatedEvent event) {
		try {
			List<Order> activeOrders = orderQueryService.findActiveOrdersByRiderId(event.riderId());
			if (activeOrders.isEmpty()) {
				return;
			}
			for (Order order : activeOrders) {
				EtaEstimate eta = etaCalculationService.calculateEtaWithRiderCoords(
						order, event.lat(), event.lng());
				TrackingLocationEvent locEvent = eventTransformer.toLocationEvent(
						order.getId(), event.lat(), event.lng(), eta.etaSeconds(), event.recordedAt());
				TrackingEtaEvent etaEvent = eventTransformer.toEtaEvent(eta);

				publish(order.getId(), locEvent);
				publish(order.getId(), etaEvent);
			}
		} catch (Exception ex) {
			log.warn("Failed to publish live location tracking for riderId={}: {}",
					event.riderId(), ex.getMessage());
		}
	}

	public void publish(Long orderId, Object payload) {
		String json = objectMapper.writeValueAsString(payload);
		redisTemplate.convertAndSend(channelForOrder(orderId), json);
	}

}
