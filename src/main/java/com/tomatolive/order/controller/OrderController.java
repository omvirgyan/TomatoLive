package com.tomatolive.order.controller;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.auth.security.AuthorizationGuard;
import com.tomatolive.order.dto.request.CreateOrderRequest;
import com.tomatolive.order.dto.request.UpdateOrderStatusRequest;
import com.tomatolive.order.dto.response.OrderResponse;
import com.tomatolive.order.service.OrderCreationService;
import com.tomatolive.order.service.OrderCreationService.OrderCreationResult;
import com.tomatolive.order.service.OrderQueryService;
import com.tomatolive.order.service.OrderStateService;
import com.tomatolive.user.enums.UserRole;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

	private final OrderCreationService orderCreationService;
	private final OrderStateService orderStateService;
	private final OrderQueryService orderQueryService;
	private final AuthorizationGuard authorizationGuard;

	public OrderController(
			OrderCreationService orderCreationService,
			OrderStateService orderStateService,
			OrderQueryService orderQueryService,
			AuthorizationGuard authorizationGuard
	) {
		this.orderCreationService = orderCreationService;
		this.orderStateService = orderStateService;
		this.orderQueryService = orderQueryService;
		this.authorizationGuard = authorizationGuard;
	}

	@PostMapping
	public ResponseEntity<OrderResponse> createOrder(
			@RequestHeader(name = "Idempotency-Key") String idempotencyKey,
			@Valid @RequestBody CreateOrderRequest request
	) {
		AuthenticatedUser customer = authorizationGuard.requireRole(UserRole.CUSTOMER);
		OrderCreationResult result = orderCreationService.createOrder(customer, idempotencyKey, request);
		HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
		return ResponseEntity.status(status).body(result.order());
	}

	@PostMapping("/{id}/status")
	public ResponseEntity<OrderResponse> updateOrderStatus(
			@PathVariable Long id,
			@Valid @RequestBody UpdateOrderStatusRequest request
	) {
		AuthenticatedUser actor = authorizationGuard.requireAuthenticated();
		return ResponseEntity.ok(orderStateService.transitionStatus(id, request, actor));
	}

	@GetMapping("/{id}")
	public ResponseEntity<OrderResponse> getOrder(@PathVariable Long id) {
		return ResponseEntity.ok(orderQueryService.getOrderForCurrentUser(id));
	}

}
