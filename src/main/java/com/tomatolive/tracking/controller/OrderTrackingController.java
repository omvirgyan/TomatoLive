package com.tomatolive.tracking.controller;

import com.tomatolive.order.entity.Order;
import com.tomatolive.order.service.OrderQueryService;
import com.tomatolive.tracking.service.TrackingSseRegistry;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderTrackingController {

	private final OrderQueryService orderQueryService;
	private final TrackingSseRegistry trackingSseRegistry;

	/**
	 * Live SSE tracking stream for an order.
	 * Verifies owner/participant or admin authorization, sends the current snapshot immediately,
	 * then streams status, location, ETA, and 15-second heartbeat events from Redis Pub/Sub `order:{id}`.
	 * Sets proxy anti-buffering headers so Cloudflare Tunnel/CDN flushes SSE events immediately.
	 */
	@GetMapping(path = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	public SseEmitter trackOrder(@PathVariable Long id, HttpServletResponse response) {
		Order order = orderQueryService.getAuthorizedOrderEntityForCurrentUser(id);
		response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform");
		response.setHeader("X-Accel-Buffering", "no");
		return trackingSseRegistry.subscribe(order);
	}

}
