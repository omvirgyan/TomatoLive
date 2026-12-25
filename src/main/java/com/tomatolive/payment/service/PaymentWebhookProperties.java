package com.tomatolive.payment.service;

import java.nio.charset.StandardCharsets;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "app.payment")
public class PaymentWebhookProperties {

	private String webhookSecret;
	private long maxTimestampSkewSeconds = 300L;

	public byte[] getValidatedSecretBytes() {
		if (webhookSecret == null || webhookSecret.isBlank()) {
			throw new IllegalStateException("PAYMENT_WEBHOOK_SECRET environment variable is required");
		}
		return webhookSecret.getBytes(StandardCharsets.UTF_8);
	}

}
