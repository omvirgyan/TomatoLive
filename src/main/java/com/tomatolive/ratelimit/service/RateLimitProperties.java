package com.tomatolive.ratelimit.service;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "app.rate-limit")
public class RateLimitProperties {

	private boolean enabled = true;
	private long windowSeconds = 60L;

	/**
	 * Generous default limit per user/IP so high-throughput tests and clients succeed cleanly.
	 */
	private long defaultLimit = 1_000L;

	/**
	 * Dedicated limit for 5-second rider GPS pings + bursts per rider.
	 */
	private long locationLimit = 300L;

	/**
	 * Tighter anti-brute-force limit for login/register per IP.
	 */
	private long authLimit = 60L;

	/**
	 * Guard for AI customer support endpoint per customer.
	 */
	private long supportLimit = 60L;

}
