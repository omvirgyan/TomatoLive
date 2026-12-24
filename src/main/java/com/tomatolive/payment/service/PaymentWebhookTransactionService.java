package com.tomatolive.payment.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import com.tomatolive.common.exception.ConflictException;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.enums.PaymentStatus;
import com.tomatolive.order.service.OrderQueryService;
import com.tomatolive.payment.dto.response.PaymentWebhookResponse;
import com.tomatolive.payment.entity.PaymentEvent;
import com.tomatolive.payment.repository.PaymentEventRepository;
import com.tomatolive.payment.transformer.PaymentWebhookTransformer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentWebhookTransactionService {

	private final PaymentEventRepository paymentEventRepository;
	private final OrderQueryService orderQueryService;
	private final PaymentWebhookTransformer webhookTransformer;
	private final Clock clock;

	public PaymentWebhookTransactionService(
			PaymentEventRepository paymentEventRepository,
			OrderQueryService orderQueryService,
			PaymentWebhookTransformer webhookTransformer,
			Clock clock
	) {
		this.paymentEventRepository = paymentEventRepository;
		this.orderQueryService = orderQueryService;
		this.webhookTransformer = webhookTransformer;
		this.clock = clock;
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public PaymentWebhookResponse applyPaymentInNewTransaction(
			String eventId,
			String eventType,
			Long orderId,
			long amount
	) {
		// 1. Lock order row FIRST so parallel webhooks for the same order serialize cleanly
		Order order = orderQueryService.lockOrderForUpdate(orderId);

		// 2. Locking read on payment_events sees latest committed row even under InnoDB REPEATABLE_READ
		Optional<PaymentEvent> existing = paymentEventRepository.findByEventIdForUpdate(eventId);
		if (existing.isPresent()) {
			return webhookTransformer.toDuplicateResponse(eventId, order.getId(), order.getPaymentStatus());
		}

		// 3. Verify webhook amount equals order.total; mismatch throws and rolls back without recording event_id
		if (amount != order.getTotal()) {
			throw new ConflictException(
					"PAYMENT_AMOUNT_MISMATCH",
					"Webhook amount does not match order total"
			);
		}

		Instant now = clock.instant();

		// 4. Insert unique payment event and update order payment status in ONE transaction
		paymentEventRepository.saveAndFlush(new PaymentEvent(eventId, order.getId(), eventType, amount, now));
		PaymentStatus updatedPaymentStatus = orderQueryService.applySucceededPaymentToLockedOrder(
				order,
				eventId,
				amount,
				now
		);

		return webhookTransformer.toProcessedResponse(eventId, order.getId(), updatedPaymentStatus);
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
	public Optional<PaymentEvent> findExistingEvent(String eventId) {
		return paymentEventRepository.findById(eventId);
	}

}
