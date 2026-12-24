package com.tomatolive.payment.service;

import java.nio.charset.StandardCharsets;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.payment")
public class PaymentWebhookProperties {

	private String webhookSecret;
	private long maxTimestampSkewSeconds = 300L;

	public String getWebhookSecret() {
		return webhookSecret;
	}

	public void setWebhookSecret(String webhookSecret) {
		this.webhookSecret = webhookSecret;
	}

	public long getMaxTimestampSkewSeconds() {
		return maxTimestampSkewSeconds;
	}

	public void setMaxTimestampSkewSeconds(long maxTimestampSkewSeconds) {
		this.maxTimestampSkewSeconds = maxTimestampSkewSeconds;
	}

	public byte[] getValidatedSecretBytes() {
		if (webhookSecret == null || webhookSecret.isBlank()) {
			throw new IllegalStateException("PAYMENT_WEBHOOK_SECRET environment variable is required");
		}
		return webhookSecret.getBytes(StandardCharsets.UTF_8);
	}

}
