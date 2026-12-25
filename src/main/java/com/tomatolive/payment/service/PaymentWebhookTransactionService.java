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
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PaymentWebhookTransactionService {

	private final PaymentEventRepository paymentEventRepository;
	private final OrderQueryService orderQueryService;
	private final PaymentWebhookTransformer webhookTransformer;
	private final Clock clock;

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public PaymentWebhookResponse applyPaymentInNewTransaction(
			String eventId,
			String eventType,
			Long orderId,
			long amount
	) {
		// 1. Lock order row FIRST so parallel webhooks for the same order serialize cleanly
		Order order = orderQueryService.lockOrderForUpdate(orderId);

		// 2. Non-locking duplicate check avoids InnoDB gap locks on missing event_id keys
		if (paymentEventRepository.existsById(eventId)) {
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

		// 4. Atomic PK-guarded insert without gap locks; returns 0 if concurrent transaction already committed event_id
		int inserted = paymentEventRepository.insertIgnore(eventId, order.getId(), eventType, amount, now);
		if (inserted == 0) {
			return webhookTransformer.toDuplicateResponse(eventId, order.getId(), order.getPaymentStatus());
		}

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
