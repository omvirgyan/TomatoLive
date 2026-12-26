package com.tomatolive.delay.transformer;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.tomatolive.delay.dto.response.AdminDelaysResponse;
import com.tomatolive.delay.dto.response.DelayedOrderResponse;
import com.tomatolive.delay.enums.DelayReason;
import com.tomatolive.order.entity.Order;
import org.springframework.stereotype.Component;

@Component
public class DelayTransformer {

	public DelayedOrderResponse toDelayedOrderResponse(Order order, DelayReason reason, String detail) {
		return new DelayedOrderResponse(
				order.getId(),
				order.getCustomerId(),
				order.getRestaurantId(),
				order.getRiderId(),
				order.getStatus(),
				order.getPaymentStatus(),
				reason,
				detail,
				order.getPromisedEta(),
				order.getCreatedAt()
		);
	}

	public AdminDelaysResponse toAdminDelaysResponse(Instant generatedAt, List<DelayedOrderResponse> items) {
		Map<String, Long> summary = new LinkedHashMap<>();
		for (DelayedOrderResponse item : items) {
			if (item.delayReason() != DelayReason.NONE) {
				summary.merge(item.delayReason().name(), 1L, Long::sum);
			}
		}
		int totalDelayed = (int) items.stream()
				.filter(item -> item.delayReason() != DelayReason.NONE)
				.count();
		return new AdminDelaysResponse(generatedAt, totalDelayed, summary, items);
	}

}
