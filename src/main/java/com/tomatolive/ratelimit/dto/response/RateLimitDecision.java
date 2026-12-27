package com.tomatolive.ratelimit.dto.response;

public record RateLimitDecision(
		boolean allowed,
		long limit,
		long remaining,
		long retryAfterSeconds
) {
}
