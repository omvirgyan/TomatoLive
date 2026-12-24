package com.tomatolive.payment.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.tomatolive.common.exception.UnauthorizedException;
import org.springframework.stereotype.Component;

@Component
public class WebhookSignatureVerifier {

	private static final String HMAC_SHA256 = "HmacSHA256";

	private final PaymentWebhookProperties properties;
	private final Clock clock;

	public WebhookSignatureVerifier(PaymentWebhookProperties properties, Clock clock) {
		this.properties = properties;
		this.clock = clock;
	}

	/**
	 * Verifies X-Signature header format `t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>`
	 * against exact raw request bytes BEFORE JSON parsing, rejecting stale timestamps (> 5 minutes)
	 * and comparing digests in constant time using MessageDigest.isEqual.
	 */
	public void verify(String signatureHeader, byte[] rawBody) {
		if (signatureHeader == null || signatureHeader.isBlank()) {
			throw new UnauthorizedException("INVALID_WEBHOOK_SIGNATURE", "Missing X-Signature header");
		}
		if (rawBody == null || rawBody.length == 0) {
			throw new UnauthorizedException("INVALID_WEBHOOK_SIGNATURE", "Empty webhook request body");
		}

		ParsedSignature parsed = parseHeader(signatureHeader);

		long nowSeconds = clock.instant().getEpochSecond();
		long skew = Math.abs(nowSeconds - parsed.timestampSeconds());
		if (skew > properties.getMaxTimestampSkewSeconds()) {
			throw new UnauthorizedException("STALE_WEBHOOK_TIMESTAMP", "Webhook timestamp is outside allowed window");
		}

		byte[] expectedHexBytes = computeExpectedHexSignature(
				properties.getValidatedSecretBytes(),
				parsed.timestampRaw(),
				rawBody
		);
		byte[] providedHexBytes = parsed.v1HexLower().getBytes(StandardCharsets.UTF_8);

		if (!MessageDigest.isEqual(expectedHexBytes, providedHexBytes)) {
			throw new UnauthorizedException("INVALID_WEBHOOK_SIGNATURE", "Invalid webhook signature");
		}
	}

	public static String computeSignatureHex(String secret, long timestampSeconds, byte[] rawBody) {
		byte[] hexBytes = computeExpectedHexSignature(
				secret.getBytes(StandardCharsets.UTF_8),
				String.valueOf(timestampSeconds),
				rawBody
		);
		return new String(hexBytes, StandardCharsets.UTF_8);
	}

	private static byte[] computeExpectedHexSignature(byte[] secretBytes, String timestampRaw, byte[] rawBody) {
		try {
			Mac mac = Mac.getInstance(HMAC_SHA256);
			mac.init(new SecretKeySpec(secretBytes, HMAC_SHA256));
			mac.update((timestampRaw + ".").getBytes(StandardCharsets.UTF_8));
			mac.update(rawBody);
			byte[] digest = mac.doFinal();
			return HexFormat.of().formatHex(digest).getBytes(StandardCharsets.UTF_8);
		} catch (GeneralSecurityException ex) {
			throw new IllegalStateException("Failed to compute HMAC-SHA256 webhook signature", ex);
		}
	}

	private static ParsedSignature parseHeader(String header) {
		String timestampRaw = null;
		String v1Raw = null;
		for (String part : header.split(",")) {
			String trimmed = part.trim();
			int eq = trimmed.indexOf('=');
			if (eq <= 0 || eq == trimmed.length() - 1) {
				continue;
			}
			String key = trimmed.substring(0, eq).trim();
			String val = trimmed.substring(eq + 1).trim();
			if ("t".equals(key)) {
				timestampRaw = val;
			} else if ("v1".equals(key)) {
				v1Raw = val;
			}
		}

		if (timestampRaw == null || v1Raw == null) {
			throw new UnauthorizedException("INVALID_WEBHOOK_SIGNATURE", "Malformed X-Signature header");
		}

		long timestampSeconds;
		try {
			timestampSeconds = Long.parseLong(timestampRaw);
		} catch (NumberFormatException ex) {
			throw new UnauthorizedException("INVALID_WEBHOOK_SIGNATURE", "Invalid webhook timestamp");
		}

		String v1Lower = v1Raw.toLowerCase(Locale.ROOT);
		if (v1Lower.length() != 64 || !isHex(v1Lower)) {
			throw new UnauthorizedException("INVALID_WEBHOOK_SIGNATURE", "Malformed webhook signature digest");
		}

		return new ParsedSignature(timestampRaw, timestampSeconds, v1Lower);
	}

	private static boolean isHex(String s) {
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
			if (!hex) {
				return false;
			}
		}
		return true;
	}

	private record ParsedSignature(String timestampRaw, long timestampSeconds, String v1HexLower) {
	}

}
