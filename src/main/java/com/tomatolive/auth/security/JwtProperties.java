package com.tomatolive.auth.security;

import java.nio.charset.StandardCharsets;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "app.jwt")
public class JwtProperties {

	private String secret;
	private long expirationSeconds = 3600L;

	public byte[] getValidatedSecretBytes() {
		if (secret == null || secret.isBlank()) {
			throw new IllegalStateException("JWT_SECRET environment variable is required and must not be blank");
		}
		byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
		if (bytes.length < 32) {
			throw new IllegalStateException("JWT_SECRET must be at least 32 bytes for HS256 signing");
		}
		return bytes;
	}

}
