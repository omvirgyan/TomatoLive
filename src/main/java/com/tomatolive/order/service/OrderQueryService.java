package com.tomatolive.order.service;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.tomatolive.auth.security.AuthorizationGuard;
import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.order.dto.OrderResponse;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderEvent;
import com.tomatolive.order.entity.OrderItem;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;
import com.tomatolive.order.repository.OrderEventRepository;
import com.tomatolive.order.repository.OrderItemRepository;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.order.state.OrderStatusChangedEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrderQueryService {

	private final OrderRepository orderRepository;
	private final OrderItemRepository orderItemRepository;
	private final OrderEventRepository orderEventRepository;
	private final AuthorizationGuard authorizationGuard;
	private final OrderResponseMapper responseMapper;
	private final ApplicationEventPublisher eventPublisher;

	public OrderQueryService(
			OrderRepository orderRepository,
			OrderItemRepository orderItemRepository,
			OrderEventRepository orderEventRepository,
			AuthorizationGuard authorizationGuard,
			OrderResponseMapper responseMapper,
			ApplicationEventPublisher eventPublisher
	) {
		this.orderRepository = orderRepository;
		this.orderItemRepository = orderItemRepository;
		this.orderEventRepository = orderEventRepository;
		this.authorizationGuard = authorizationGuard;
		this.responseMapper = responseMapper;
		this.eventPublisher = eventPublisher;
	}

	@Transactional(readOnly = true)
	public OrderResponse getOrderForCurrentUser(Long orderId) {
		Order order = orderRepository.findById(orderId)
				.orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found"));

		authorizationGuard.requireOrderParticipantOrAdmin(
				order.getCustomerId(),
				order.getRestaurantId(),
				order.getRiderId()
		);

		List<OrderItem> items = orderItemRepository.findByOrderIdOrderByIdAsc(order.getId());
		List<OrderEvent> events = orderEventRepository.findByOrderIdOrderByCreatedAtAscIdAsc(order.getId());
		return responseMapper.toResponse(order, items, events);
	}

	/**
	 * Service boundary method for M4 payment module (so payment never accesses OrderRepository directly).
	 * Must be called within an active transaction.
	 */
	@Transactional
	public Order lockOrderForUpdate(Long orderId) {
		return orderRepository.findByIdForUpdate(orderId)
				.orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found"));
	}

	/**
	 * Service boundary method to mark a locked order PAID (or REFUND_PENDING if already CANCELLED)
	 * and record the corresponding order_events entry in the caller's transaction.
	 */
	@Transactional
	public PaymentStatus applySucceededPaymentToLockedOrder(Order order, String eventId, long amount, Instant occurredAt) {
		PaymentStatus nextPaymentStatus;
		String eventType;
		if (order.getStatus() == OrderStatus.CANCELLED) {
			nextPaymentStatus = PaymentStatus.REFUND_PENDING;
			eventType = "PAYMENT_REFUND_PENDING";
		} else {
			nextPaymentStatus = PaymentStatus.PAID;
			eventType = "PAYMENT_SUCCEEDED";
		}

		order.setPaymentStatus(nextPaymentStatus);
		order.setUpdatedAt(occurredAt);
		orderRepository.save(order);

		orderEventRepository.save(new OrderEvent(
				order.getId(),
				eventType,
				Map.of("event_id", eventId, "amount", amount, "payment_status", nextPaymentStatus.name()),
				occurredAt
		));

		eventPublisher.publishEvent(new OrderStatusChangedEvent(
				order.getId(),
				order.getStatus(),
				order.getPaymentStatus(),
				order.getRiderId(),
				occurredAt
		));
		return nextPaymentStatus;
	}

}
