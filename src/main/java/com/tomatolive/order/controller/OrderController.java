package com.tomatolive.order.controller;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.auth.security.AuthorizationGuard;
import com.tomatolive.order.dto.CreateOrderRequest;
import com.tomatolive.order.dto.OrderResponse;
import com.tomatolive.order.service.OrderCreationService;
import com.tomatolive.order.service.OrderCreationService.OrderCreationResult;
import com.tomatolive.user.entity.UserRole;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

	private final OrderCreationService orderCreationService;
	private final AuthorizationGuard authorizationGuard;

	public OrderController(
			OrderCreationService orderCreationService,
			AuthorizationGuard authorizationGuard
	) {
		this.orderCreationService = orderCreationService;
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

}
