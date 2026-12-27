package com.tomatolive.order.service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.tomatolive.auth.security.AuthorizationGuard;
import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.order.dto.response.OrderResponse;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderEvent;
import com.tomatolive.order.entity.OrderItem;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.enums.PaymentStatus;
import com.tomatolive.order.repository.OrderEventRepository;
import com.tomatolive.order.repository.OrderItemRepository;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.order.state.OrderStatusChangedEvent;
import com.tomatolive.order.transformer.OrderTransformer;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OrderQueryService {

	private final OrderRepository orderRepository;
	private final OrderItemRepository orderItemRepository;
	private final OrderEventRepository orderEventRepository;
	private final AuthorizationGuard authorizationGuard;
	private final OrderTransformer orderTransformer;
	private final ApplicationEventPublisher eventPublisher;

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
		return orderTransformer.toOrderResponse(order, items, events);
	}

	/**
	 * Service boundary method for M4/M6 modules (so other features never access OrderRepository directly).
	 * Must be called within an active transaction.
	 */
	@Transactional
	public Order lockOrderForUpdate(Long orderId) {
		return orderRepository.findByIdForUpdate(orderId)
				.orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found"));
	}

	@Transactional
	public Optional<Order> findOrderForUpdateOptional(Long orderId) {
		return orderRepository.findByIdForUpdate(orderId);
	}

	@Transactional
	public void recordEvent(Long orderId, String type, Map<String, Object> detail, Instant occurredAt) {
		orderEventRepository.save(new OrderEvent(orderId, type, detail, occurredAt));
	}

	@Transactional
	public void assignRiderToLockedOrder(Order lockedOrder, Long riderId, Instant occurredAt) {
		lockedOrder.setRiderId(riderId);
		lockedOrder.setUpdatedAt(occurredAt);
		orderRepository.save(lockedOrder);
		eventPublisher.publishEvent(new OrderStatusChangedEvent(
				lockedOrder.getId(),
				lockedOrder.getStatus(),
				lockedOrder.getPaymentStatus(),
				lockedOrder.getRiderId(),
				occurredAt
		));
	}

	@Transactional(readOnly = true)
	public List<Long> findReadyUnassignedOrderIdsBefore(Instant cutoff) {
		return orderRepository.findReadyUnassignedOrderIdsBefore(cutoff);
	}

	@Transactional(readOnly = true)
	public long countReadyUnassignedOrders() {
		return orderRepository.countReadyUnassignedOrders();
	}

	@Transactional(readOnly = true)
	public List<Long> findOlderReadyUnassignedOrderIds(Instant beforeReadyAt) {
		if (beforeReadyAt == null) {
			return List.of();
		}
		return orderRepository.findOlderReadyUnassignedOrderIds(beforeReadyAt);
	}

	@Transactional(readOnly = true)
	public Optional<Order> findOrderByIdOptional(Long orderId) {
		return orderRepository.findById(orderId);
	}

	@Transactional(readOnly = true)
	public List<Order> findHeadingToSameRestaurantAssignedOrders(Long restaurantId, Long excludeOrderId) {
		return orderRepository.findHeadingToSameRestaurantAssignedOrders(restaurantId, excludeOrderId);
	}

	@Transactional(readOnly = true)
	public Order getRequiredOrderById(Long orderId) {
		return orderRepository.findById(orderId)
				.orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found"));
	}

	@Transactional(readOnly = true)
	public Order getAuthorizedOrderEntityForCurrentUser(Long orderId) {
		Order order = getRequiredOrderById(orderId);
		authorizationGuard.requireOrderParticipantOrAdmin(
				order.getCustomerId(),
				order.getRestaurantId(),
				order.getRiderId()
		);
		return order;
	}

	@Transactional(readOnly = true)
	public List<Order> findActiveOrdersByRiderId(Long riderId) {
		return orderRepository.findByRiderIdAndStatusIn(
				riderId,
				List.of(OrderStatus.ACCEPTED, OrderStatus.READY, OrderStatus.PICKED_UP)
		);
	}

	@Transactional(readOnly = true)
	public List<Order> findAllActiveOrders() {
		return orderRepository.findByStatusInOrderByCreatedAtAsc(
				List.of(OrderStatus.PLACED, OrderStatus.ACCEPTED, OrderStatus.READY, OrderStatus.PICKED_UP)
		);
	}

	@Transactional(readOnly = true)
	public List<OrderEvent> getOrderEvents(Long orderId) {
		return orderEventRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId);
	}

	@Transactional(readOnly = true)
	public List<OrderItem> getOrderItems(Long orderId) {
		return orderItemRepository.findByOrderIdOrderByIdAsc(orderId);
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
