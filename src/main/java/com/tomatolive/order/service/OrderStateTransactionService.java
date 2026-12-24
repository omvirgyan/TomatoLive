package com.tomatolive.order.service;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.order.dto.request.UpdateOrderStatusRequest;
import com.tomatolive.order.dto.response.OrderResponse;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderEvent;
import com.tomatolive.order.entity.OrderItem;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.enums.PaymentStatus;
import com.tomatolive.order.repository.OrderEventRepository;
import com.tomatolive.order.repository.OrderItemRepository;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.order.state.OrderCancellationOfferHook;
import com.tomatolive.order.state.OrderReadyOutboxHook;
import com.tomatolive.order.state.OrderStateMachine;
import com.tomatolive.order.state.OrderStatusChangedEvent;
import com.tomatolive.order.transformer.OrderTransformer;
import com.tomatolive.rider.service.RiderService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrderStateTransactionService {

	private static final long DEFAULT_PROMISED_ETA_SECONDS = 35L * 60L;

	private final OrderRepository orderRepository;
	private final OrderItemRepository orderItemRepository;
	private final OrderEventRepository orderEventRepository;
	private final OrderStateMachine stateMachine;
	private final RiderService riderService;
	private final OrderTransformer orderTransformer;
	private final ObjectProvider<OrderReadyOutboxHook> readyOutboxHookProvider;
	private final ObjectProvider<OrderCancellationOfferHook> cancellationOfferHookProvider;
	private final ApplicationEventPublisher eventPublisher;
	private final Clock clock;

	public OrderStateTransactionService(
			OrderRepository orderRepository,
			OrderItemRepository orderItemRepository,
			OrderEventRepository orderEventRepository,
			OrderStateMachine stateMachine,
			RiderService riderService,
			OrderTransformer orderTransformer,
			ObjectProvider<OrderReadyOutboxHook> readyOutboxHookProvider,
			ObjectProvider<OrderCancellationOfferHook> cancellationOfferHookProvider,
			ApplicationEventPublisher eventPublisher,
			Clock clock
	) {
		this.orderRepository = orderRepository;
		this.orderItemRepository = orderItemRepository;
		this.orderEventRepository = orderEventRepository;
		this.stateMachine = stateMachine;
		this.riderService = riderService;
		this.orderTransformer = orderTransformer;
		this.readyOutboxHookProvider = readyOutboxHookProvider;
		this.cancellationOfferHookProvider = cancellationOfferHookProvider;
		this.eventPublisher = eventPublisher;
		this.clock = clock;
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public OrderResponse transitionInNewTransaction(
			Long orderId,
			UpdateOrderStatusRequest request,
			AuthenticatedUser actor
	) {
		// Consistent lock order: lock order row FIRST, rider row SECOND (when needed)
		Order order = orderRepository.findByIdForUpdate(orderId)
				.orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found"));

		OrderStatus previousStatus = order.getStatus();
		OrderStatus targetStatus = request.status();
		stateMachine.validateTransition(order, targetStatus, actor);

		Instant now = clock.instant();
		order.setStatus(targetStatus);
		order.setUpdatedAt(now);

		Map<String, Object> detail = new LinkedHashMap<>();
		detail.put("from", previousStatus.name());
		detail.put("to", targetStatus.name());
		detail.put("actor_id", actor.userId());
		detail.put("actor_role", actor.role().name());
		if (request.reason() != null && !request.reason().isBlank()) {
			detail.put("reason", request.reason().trim());
		}

		switch (targetStatus) {
			case ACCEPTED -> {
				order.setAcceptedAt(now);
				order.setPromisedEta(now.plusSeconds(DEFAULT_PROMISED_ETA_SECONDS));
				orderRepository.save(order);
				orderEventRepository.save(new OrderEvent(order.getId(), "ORDER_ACCEPTED", detail, now));
			}
			case READY -> {
				order.setReadyAt(now);
				orderRepository.save(order);
				orderEventRepository.save(new OrderEvent(order.getId(), "ORDER_READY", detail, now));
				OrderReadyOutboxHook readyHook = readyOutboxHookProvider.getIfAvailable();
				if (readyHook != null) {
					readyHook.onOrderReady(order);
				}
			}
			case PICKED_UP -> {
				order.setPickedUpAt(now);
				orderRepository.save(order);
				orderEventRepository.save(new OrderEvent(order.getId(), "ORDER_PICKED_UP", detail, now));
			}
			case DELIVERED -> {
				order.setDeliveredAt(now);
				orderRepository.save(order);
				// Lock order -> rider: release active rider slot atomically in same transaction
				riderService.releaseActiveSlotForLockedOrder(order.getRiderId());
				orderEventRepository.save(new OrderEvent(order.getId(), "ORDER_DELIVERED", detail, now));
			}
			case CANCELLED -> {
				order.setCancelledAt(now);
				boolean refundTriggered = false;
				if (order.getPaymentStatus() == PaymentStatus.PAID) {
					order.setPaymentStatus(PaymentStatus.REFUND_PENDING);
					refundTriggered = true;
				}
				orderRepository.save(order);

				if (order.getRiderId() != null) {
					// Lock order -> rider: release active rider slot if a rider was already assigned
					riderService.releaseActiveSlotForLockedOrder(order.getRiderId());
				}
				OrderCancellationOfferHook cancelHook = cancellationOfferHookProvider.getIfAvailable();
				if (cancelHook != null && (previousStatus == OrderStatus.ACCEPTED || previousStatus == OrderStatus.READY)) {
					cancelHook.onOrderCancelled(order);
				}

				orderEventRepository.save(new OrderEvent(order.getId(), "ORDER_CANCELLED", detail, now));
				if (refundTriggered) {
					orderEventRepository.save(new OrderEvent(
							order.getId(),
							"PAYMENT_REFUND_PENDING",
							Map.of("amount", order.getTotal(), "reason", "order_cancelled"),
							now
					));
				}
			}
			default -> throw new IllegalStateException("Unexpected target status: " + targetStatus);
		}

		eventPublisher.publishEvent(new OrderStatusChangedEvent(
				order.getId(),
				order.getStatus(),
				order.getPaymentStatus(),
				order.getRiderId(),
				now
		));

		List<OrderItem> items = orderItemRepository.findByOrderIdOrderByIdAsc(order.getId());
		List<OrderEvent> events = orderEventRepository.findByOrderIdOrderByCreatedAtAscIdAsc(order.getId());
		return orderTransformer.toOrderResponse(order, items, events);
	}

}
