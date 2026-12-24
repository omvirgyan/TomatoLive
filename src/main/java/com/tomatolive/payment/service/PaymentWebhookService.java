package com.tomatolive.payment.service;

import java.util.List;
import java.util.Optional;

import com.tomatolive.common.exception.BadRequestException;
import com.tomatolive.common.exception.ConflictException;
import com.tomatolive.common.response.ApiErrorResponse.FieldErrorDetail;
import com.tomatolive.payment.dto.request.PaymentWebhookPayload;
import com.tomatolive.payment.dto.response.PaymentWebhookResponse;
import com.tomatolive.payment.entity.PaymentEvent;
import com.tomatolive.payment.transformer.PaymentWebhookTransformer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Service
public class PaymentWebhookService {

	private static final Logger log = LoggerFactory.getLogger(PaymentWebhookService.class);
	private static final String SUPPORTED_EVENT_TYPE = "payment.succeeded";
	private static final int MAX_LOCK_RETRIES = 3;

	private final WebhookSignatureVerifier signatureVerifier;
	private final PaymentWebhookTransactionService transactionService;
	private final PaymentWebhookTransformer webhookTransformer;
	private final ObjectMapper objectMapper;

	public PaymentWebhookService(
			WebhookSignatureVerifier signatureVerifier,
			PaymentWebhookTransactionService transactionService,
			PaymentWebhookTransformer webhookTransformer,
			ObjectMapper objectMapper
	) {
		this.signatureVerifier = signatureVerifier;
		this.transactionService = transactionService;
		this.webhookTransformer = webhookTransformer;
		this.objectMapper = objectMapper;
	}

	public PaymentWebhookResponse handleWebhook(String signatureHeader, byte[] rawBody) {
		// 1. Verify HMAC-SHA256 over exact raw bytes BEFORE parsing JSON
		signatureVerifier.verify(signatureHeader, rawBody);

		// 2. Parse and validate JSON payload
		PaymentWebhookPayload payload = parseAndValidate(rawBody);
		String eventId = payload.id().trim();
		String eventType = payload.type().trim();
		Long orderId = payload.data().orderId();
		long amount = payload.data().amount();

		if (!SUPPORTED_EVENT_TYPE.equals(eventType)) {
			throw new BadRequestException(
					"UNSUPPORTED_EVENT_TYPE",
					"Unsupported payment webhook event type: " + eventType
			);
		}

		// 3. Apply idempotently in a single DB transaction with bounded deadlock retry
		for (int attempt = 1; attempt <= MAX_LOCK_RETRIES; attempt++) {
			try {
				return transactionService.applyPaymentInNewTransaction(eventId, eventType, orderId, amount);
			} catch (DataIntegrityViolationException ex) {
				Optional<PaymentEvent> existing = transactionService.findExistingEvent(eventId);
				if (existing.isPresent()) {
					return webhookTransformer.toDuplicateResponse(eventId, existing.get().getOrderId(), null);
				}
				throw ex;
			} catch (PessimisticLockingFailureException ex) {
				if (attempt == MAX_LOCK_RETRIES) {
					throw new ConflictException("LOCK_CONFLICT", "Concurrent payment processing conflict, please retry");
				}
				log.warn("Payment webhook lock retry attempt={} eventId={} orderId={}", attempt, eventId, orderId);
				sleepBackoff(attempt);
			}
		}

		throw new ConflictException("LOCK_CONFLICT", "Concurrent payment processing conflict, please retry");
	}

	private PaymentWebhookPayload parseAndValidate(byte[] rawBody) {
		PaymentWebhookPayload payload;
		try {
			payload = objectMapper.readValue(rawBody, PaymentWebhookPayload.class);
		} catch (JacksonException ex) {
			throw new BadRequestException("BAD_REQUEST", "Malformed payment webhook JSON");
		}

		if (payload == null || payload.id() == null || payload.id().isBlank() || payload.id().trim().length() > 128) {
			throw new BadRequestException(
					"VALIDATION_ERROR",
					"Invalid payment webhook payload",
					List.of(new FieldErrorDetail("id", "must be a non-blank string of at most 128 characters"))
			);
		}
		if (payload.type() == null || payload.type().isBlank()) {
			throw new BadRequestException(
					"VALIDATION_ERROR",
					"Invalid payment webhook payload",
					List.of(new FieldErrorDetail("type", "is required"))
			);
		}
		if (payload.data() == null || payload.data().orderId() == null) {
			throw new BadRequestException(
					"VALIDATION_ERROR",
					"Invalid payment webhook payload",
					List.of(new FieldErrorDetail("data.order_id", "is required"))
			);
		}
		if (payload.data().amount() == null || payload.data().amount() < 0) {
			throw new BadRequestException(
					"VALIDATION_ERROR",
					"Invalid payment webhook payload",
					List.of(new FieldErrorDetail("data.amount", "must be >= 0"))
			);
		}
		return payload;
	}

	private static void sleepBackoff(int attempt) {
		try {
			Thread.sleep(30L * attempt);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
		}
	}

}
