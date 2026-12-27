package com.tomatolive.ratelimit.enums;

public enum RateLimitBucket {
	API("api"),
	LOCATION("location"),
	AUTH("auth"),
	SUPPORT("support");

	private final String keyPrefix;

	RateLimitBucket(String keyPrefix) {
		this.keyPrefix = keyPrefix;
	}

	public String keyPrefix() {
		return keyPrefix;
	}
}
