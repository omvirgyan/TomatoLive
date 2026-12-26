package com.tomatolive.support.dto.response;

import java.util.List;
import java.util.Optional;

import com.tomatolive.delay.service.DelayClassificationService.DelayAssessment;
import com.tomatolive.order.dto.response.OrderResponse.OrderEventResponse;
import com.tomatolive.order.entity.Order;
import com.tomatolive.rider.service.RiderLocationService.LiveRiderLocation;
import com.tomatolive.tracking.dto.response.EtaEstimate;

/**
 * Aggregated read-only ground-truth snapshot produced exclusively by authenticated
 * backend support tools (getOrder, getTimeline, getRiderLocation, getEta) + delay rules.
 */
public record SupportOrderContext(
		Order order,
		List<OrderEventResponse> timeline,
		Optional<LiveRiderLocation> riderLocation,
		EtaEstimate eta,
		DelayAssessment delayAssessment
) {
}
