package com.tomatolive.payment.controller;

import com.tomatolive.payment.dto.response.PaymentWebhookResponse;
import com.tomatolive.payment.service.PaymentWebhookService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
public class PaymentWebhookController {

	private final PaymentWebhookService paymentWebhookService;

	public PaymentWebhookController(PaymentWebhookService paymentWebhookService) {
		this.paymentWebhookService = paymentWebhookService;
	}

	@PostMapping("/webhook")
	public ResponseEntity<PaymentWebhookResponse> handleWebhook(
			@RequestHeader(name = "X-Signature", required = false) String signatureHeader,
			@RequestBody(required = false) byte[] rawBody
	) {
		return ResponseEntity.ok(paymentWebhookService.handleWebhook(signatureHeader, rawBody));
	}

}
