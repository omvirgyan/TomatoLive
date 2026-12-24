package com.tomatolive.order.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.common.exception.BadRequestException;
import com.tomatolive.common.exception.ConflictException;
import com.tomatolive.common.response.ApiErrorResponse.FieldErrorDetail;
import com.tomatolive.order.dto.request.CreateOrderRequest;
import com.tomatolive.order.dto.request.CreateOrderRequest.OrderItemRequest;
import com.tomatolive.order.dto.response.OrderResponse;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

@Service
public class OrderCreationService {

	private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;
	private static final int MAX_REPLAY_LOOKUP_ATTEMPTS = 10;

	private final OrderCreationTransactionService transactionService;
	private final CanonicalRequestHasher requestHasher;

	public OrderCreationService(
			OrderCreationTransactionService transactionService,
			CanonicalRequestHasher requestHasher
	) {
		this.transactionService = transactionService;
		this.requestHasher = requestHasher;
	}

	public OrderCreationResult createOrder(
			AuthenticatedUser customer,
			String rawIdempotencyKey,
			CreateOrderRequest request
	) {
		String idemKey = validateIdempotencyKey(rawIdempotencyKey);
		BigDecimal dropLat = validateCoordinate(request.resolvedDropLat(), "lat", -90.0, 90.0);
		BigDecimal dropLng = validateCoordinate(request.resolvedDropLng(), "lng", -180.0, 180.0);
		long total = computeTotal(request.items());

		String requestHash = requestHasher.hashCreateOrder(
				request.restaurantId(),
				dropLat,
				dropLng,
				request.items()
		);

		try {
			OrderResponse created = transactionService.createOrderInNewTransaction(
					customer.userId(),
					idemKey,
					requestHash,
					request.restaurantId(),
					dropLat,
					dropLng,
					total,
					request.items()
			);
			return new OrderCreationResult(created, true);
		} catch (DataIntegrityViolationException ex) {
			OrderResponse replayed = resolveAfterDuplicate(customer.userId(), idemKey, requestHash, ex);
			return new OrderCreationResult(replayed, false);
		}
	}

	private OrderResponse resolveAfterDuplicate(
			Long customerId,
			String idemKey,
			String requestHash,
			DataIntegrityViolationException originalEx
	) {
		for (int attempt = 0; attempt < MAX_REPLAY_LOOKUP_ATTEMPTS; attempt++) {
			Optional<OrderResponse> existing = transactionService.findExistingByIdempotencyKey(
					customerId,
					idemKey,
					requestHash
			);
			if (existing.isPresent()) {
				return existing.get();
			}
			try {
				Thread.sleep(30L);
			} catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
				break;
			}
		}
		throw new ConflictException("IDEMPOTENCY_CONFLICT", "Duplicate order submission could not be resolved");
	}

	private static String validateIdempotencyKey(String rawKey) {
		if (rawKey == null || rawKey.isBlank()) {
			throw new BadRequestException(
					"VALIDATION_ERROR",
					"Idempotency-Key header is required",
					List.of(new FieldErrorDetail("Idempotency-Key", "must not be blank"))
			);
		}
		String trimmed = rawKey.trim();
		if (trimmed.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
			throw new BadRequestException(
					"VALIDATION_ERROR",
					"Idempotency-Key header is too long",
					List.of(new FieldErrorDetail("Idempotency-Key", "must be at most 128 characters"))
			);
		}
		return trimmed;
	}

	private static BigDecimal validateCoordinate(Double value, String field, double min, double max) {
		List<FieldErrorDetail> errors = new ArrayList<>();
		if (value == null || value.isNaN() || value.isInfinite()) {
			errors.add(new FieldErrorDetail(field, "is required"));
			throw new BadRequestException("VALIDATION_ERROR", "Request validation failed", errors);
		}
		if (value < min || value > max) {
			errors.add(new FieldErrorDetail(field, "must be between " + (int) min + " and " + (int) max));
			throw new BadRequestException("VALIDATION_ERROR", "Request validation failed", errors);
		}
		return BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP);
	}

	private static long computeTotal(List<OrderItemRequest> items) {
		long total = 0L;
		for (OrderItemRequest item : items) {
			try {
				long lineTotal = Math.multiplyExact((long) item.qty(), item.price());
				total = Math.addExact(total, lineTotal);
			} catch (ArithmeticException ex) {
				throw new BadRequestException("VALIDATION_ERROR", "Order total exceeds maximum allowed amount");
			}
		}
		return total;
	}

	public record OrderCreationResult(OrderResponse order, boolean created) {
	}

}
