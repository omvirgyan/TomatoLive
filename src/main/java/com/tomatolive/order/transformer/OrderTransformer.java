package com.tomatolive.order.transformer;

import java.util.List;

import com.tomatolive.order.dto.request.CreateOrderRequest.OrderItemRequest;
import com.tomatolive.order.dto.response.OrderResponse;
import com.tomatolive.order.dto.response.OrderResponse.DropCoordinates;
import com.tomatolive.order.dto.response.OrderResponse.OrderEventResponse;
import com.tomatolive.order.dto.response.OrderResponse.OrderItemResponse;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderEvent;
import com.tomatolive.order.entity.OrderItem;
import org.springframework.stereotype.Component;

@Component
public class OrderTransformer {

	public List<OrderItem> toOrderItemEntities(Long orderId, List<OrderItemRequest> requests) {
		return requests.stream()
				.map(req -> new OrderItem(orderId, req.name().trim(), req.qty(), req.price()))
				.toList();
	}

	public OrderResponse toOrderResponse(Order order, List<OrderItem> items, List<OrderEvent> events) {
		List<OrderItemResponse> itemDtos = items.stream()
				.map(i -> new OrderItemResponse(i.getId(), i.getName(), i.getQty(), i.getPrice()))
				.toList();
		List<OrderEventResponse> eventDtos = events.stream()
				.map(e -> new OrderEventResponse(e.getId(), e.getType(), e.getDetail(), e.getCreatedAt()))
				.toList();
		return new OrderResponse(
				order.getId(),
				order.getStatus(),
				order.getTotal(),
				order.getPaymentStatus(),
				order.getCustomerId(),
				order.getRestaurantId(),
				order.getRiderId(),
				new DropCoordinates(order.getDropLat(), order.getDropLng()),
				itemDtos,
				eventDtos,
				order.getPromisedEta(),
				order.getCreatedAt(),
				order.getUpdatedAt()
		);
	}

}
