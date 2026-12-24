package com.tomatolive.order.service;

import java.util.List;

import com.tomatolive.order.dto.OrderResponse;
import com.tomatolive.order.dto.OrderResponse.DropCoordinates;
import com.tomatolive.order.dto.OrderResponse.OrderEventResponse;
import com.tomatolive.order.dto.OrderResponse.OrderItemResponse;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderEvent;
import com.tomatolive.order.entity.OrderItem;
import org.springframework.stereotype.Component;

@Component
public class OrderResponseMapper {

	public OrderResponse toResponse(Order order, List<OrderItem> items, List<OrderEvent> events) {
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
