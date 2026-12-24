package com.tomatolive.payment.transformer;

import com.tomatolive.order.enums.PaymentStatus;
import com.tomatolive.payment.dto.response.PaymentWebhookResponse;
import org.springframework.stereotype.Component;

@Component
public class PaymentWebhookTransformer {

	public PaymentWebhookResponse toProcessedResponse(String eventId, Long orderId, PaymentStatus paymentStatus) {
		return new PaymentWebhookResponse("processed", eventId, orderId, paymentStatus);
	}

	public PaymentWebhookResponse toDuplicateResponse(String eventId, Long orderId, PaymentStatus paymentStatus) {
		return new PaymentWebhookResponse("duplicate", eventId, orderId, paymentStatus);
	}

}
