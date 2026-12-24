package com.tomatolive.order.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.tomatolive.common.exception.BadRequestException;
import com.tomatolive.common.exception.ConflictException;
import com.tomatolive.order.dto.CreateOrderRequest.OrderItemRequest;
import com.tomatolive.order.dto.OrderResponse;
import com.tomatolive.order.entity.IdempotencyKey;
import com.tomatolive.order.entity.IdempotencyKeyId;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderEvent;
import com.tomatolive.order.entity.OrderItem;
import com.tomatolive.order.repository.IdempotencyKeyRepository;
import com.tomatolive.order.repository.OrderEventRepository;
import com.tomatolive.order.repository.OrderItemRepository;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.restaurant.entity.Restaurant;
import com.tomatolive.restaurant.service.RestaurantService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrderCreationTransactionService {

	private final OrderRepository orderRepository;
	private final OrderItemRepository orderItemRepository;
	private final OrderEventRepository orderEventRepository;
	private final IdempotencyKeyRepository idempotencyKeyRepository;
	private final RestaurantService restaurantService;
	private final OrderResponseMapper responseMapper;
	private final Clock clock;

	public OrderCreationTransactionService(
			OrderRepository orderRepository,
			OrderItemRepository orderItemRepository,
			OrderEventRepository orderEventRepository,
			IdempotencyKeyRepository idempotencyKeyRepository,
			RestaurantService restaurantService,
			OrderResponseMapper responseMapper,
			Clock clock
	) {
		this.orderRepository = orderRepository;
		this.orderItemRepository = orderItemRepository;
		this.orderEventRepository = orderEventRepository;
		this.idempotencyKeyRepository = idempotencyKeyRepository;
		this.restaurantService = restaurantService;
		this.responseMapper = responseMapper;
		this.clock = clock;
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public OrderResponse createOrderInNewTransaction(
			Long customerId,
			String idemKey,
			String requestHash,
			Long restaurantId,
			BigDecimal dropLat,
			BigDecimal dropLng,
			long total,
			List<OrderItemRequest> items
	) {
		Restaurant restaurant = restaurantService.getRequiredById(restaurantId);
		if (!restaurant.isOpen()) {
			throw new ConflictException("RESTAURANT_CLOSED", "Restaurant is currently closed");
		}

		Instant now = clock.instant();

		// 1. Insert idempotency key FIRST and flush so DB primary key enforces atomic mutual exclusion
		IdempotencyKey keyRow = new IdempotencyKey(customerId, idemKey, requestHash, now);
		idempotencyKeyRepository.saveAndFlush(keyRow);

		// 2. Create order and order items in the same transaction
		Order order = orderRepository.saveAndFlush(new Order(
				customerId,
				restaurant.getId(),
				total,
				dropLat,
				dropLng,
				now
		));

		List<OrderItem> savedItems = new ArrayList<>(items.size());
		for (OrderItemRequest itemReq : items) {
			savedItems.add(new OrderItem(order.getId(), itemReq.name().trim(), itemReq.qty(), itemReq.price()));
		}
		savedItems = orderItemRepository.saveAll(savedItems);

		OrderEvent placedEvent = orderEventRepository.save(new OrderEvent(
				order.getId(),
				"ORDER_PLACED",
				Map.of("customer_id", customerId, "restaurant_id", restaurant.getId(), "total", total),
				now
		));

		// 3. Attach order_id to the idempotency key row in the same transaction
		keyRow.setOrderId(order.getId());
		idempotencyKeyRepository.saveAndFlush(keyRow);

		return responseMapper.toResponse(order, savedItems, List.of(placedEvent));
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
	public Optional<OrderResponse> findExistingByIdempotencyKey(Long customerId, String idemKey, String requestHash) {
		Optional<IdempotencyKey> existingOpt = idempotencyKeyRepository.findById(new IdempotencyKeyId(customerId, idemKey));
		if (existingOpt.isEmpty()) {
			return Optional.empty();
		}
		IdempotencyKey existing = existingOpt.get();
		if (!existing.getRequestHash().equals(requestHash)) {
			throw new ConflictException(
					"IDEMPOTENCY_KEY_CONFLICT",
					"Idempotency-Key was already used with a different request payload"
			);
		}
		if (existing.getOrderId() == null) {
			return Optional.empty();
		}
		Order order = orderRepository.findById(existing.getOrderId())
				.orElseThrow(() -> new BadRequestException("ORDER_NOT_FOUND", "Stored idempotent order not found"));
		List<OrderItem> items = orderItemRepository.findByOrderIdOrderByIdAsc(order.getId());
		List<OrderEvent> events = orderEventRepository.findByOrderIdOrderByCreatedAtAscIdAsc(order.getId());
		return Optional.of(responseMapper.toResponse(order, items, events));
	}

}
