package com.tomatolive.support.service;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.common.exception.ForbiddenException;
import com.tomatolive.common.exception.ServiceUnavailableException;
import com.tomatolive.order.dto.response.OrderResponse.OrderEventResponse;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.service.OrderQueryService;
import com.tomatolive.rider.service.RiderLocationService;
import com.tomatolive.rider.service.RiderLocationService.LiveRiderLocation;
import com.tomatolive.support.transformer.SupportTransformer;
import com.tomatolive.tracking.dto.response.EtaEstimate;
import com.tomatolive.tracking.service.EtaCalculationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Deterministic, strictly READ-ONLY backend tools for AI customer support:
 * getOrder, getTimeline, getRiderLocation, getEta.
 * Every tool enforces authenticated customer order ownership before reading data.
 * No tool can choose arbitrary IDs, mutate order state, accept offers, or assign riders.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SupportToolsService {

	private final OrderQueryService orderQueryService;
	private final RiderLocationService riderLocationService;
	private final EtaCalculationService etaCalculationService;
	private final SupportTransformer supportTransformer;

	@Transactional(readOnly = true)
	public Order getOrder(AuthenticatedUser customer, Long orderId) {
		Order order = orderQueryService.getRequiredOrderById(orderId);
		if (!Objects.equals(order.getCustomerId(), customer.userId())) {
			throw new ForbiddenException("ORDER_OWNERSHIP_REQUIRED", "You can only ask support about your own orders");
		}
		return order;
	}

	@Transactional(readOnly = true)
	public List<OrderEventResponse> getTimeline(AuthenticatedUser customer, Long orderId) {
		Order order = getOrder(customer, orderId);
		return supportTransformer.toTimelineResponses(orderQueryService.getOrderEvents(order.getId()));
	}

	@Transactional(readOnly = true)
	public Optional<LiveRiderLocation> getRiderLocation(AuthenticatedUser customer, Long orderId) {
		Order order = getOrder(customer, orderId);
		if (order.getRiderId() == null) {
			return Optional.empty();
		}
		try {
			return riderLocationService.getFreshLocation(order.getRiderId());
		} catch (ServiceUnavailableException ex) {
			log.warn("Redis unavailable during support getRiderLocation for orderId={}", orderId);
			return Optional.empty();
		}
	}

	@Transactional(readOnly = true)
	public EtaEstimate getEta(AuthenticatedUser customer, Long orderId) {
		Order order = getOrder(customer, orderId);
		return etaCalculationService.calculateEta(order);
	}

}
