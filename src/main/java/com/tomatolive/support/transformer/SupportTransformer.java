package com.tomatolive.support.transformer;

import java.util.List;

import com.tomatolive.delay.enums.DelayReason;
import com.tomatolive.order.dto.response.OrderResponse.OrderEventResponse;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderEvent;
import com.tomatolive.support.dto.response.SupportAnswerResponse;
import org.springframework.stereotype.Component;

@Component
public class SupportTransformer {

	public SupportAnswerResponse toSupportAnswerResponse(String answer, Order order, DelayReason delayReason) {
		return new SupportAnswerResponse(
				answer,
				order.getId(),
				order.getStatus(),
				delayReason
		);
	}

	public List<OrderEventResponse> toTimelineResponses(List<OrderEvent> events) {
		return events.stream()
				.map(e -> new OrderEventResponse(e.getId(), e.getType(), e.getDetail(), e.getCreatedAt()))
				.toList();
	}

}
