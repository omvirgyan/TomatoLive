package com.tomatolive.dispatch.service;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.dispatch")
public class DispatchProperties {

	private double searchRadiusKm = 5.0;
	private int searchLimit = 20;
	private long cooldownSeconds = 120L;
	private long offerTtlMs = 30_000L;
	private long retryDelayMs = 5_000L;
	private int maxRetryAttempts = 5;
	private long sweeperIntervalMs = 10_000L;
	private long sweeperReadyGraceSeconds = 10L;

	public double getSearchRadiusKm() {
		return searchRadiusKm;
	}

	public void setSearchRadiusKm(double searchRadiusKm) {
		this.searchRadiusKm = searchRadiusKm;
	}

	public int getSearchLimit() {
		return searchLimit;
	}

	public void setSearchLimit(int searchLimit) {
		this.searchLimit = searchLimit;
	}

	public long getCooldownSeconds() {
		return cooldownSeconds;
	}

	public void setCooldownSeconds(long cooldownSeconds) {
		this.cooldownSeconds = cooldownSeconds;
	}

	public long getOfferTtlMs() {
		return offerTtlMs;
	}

	public void setOfferTtlMs(long offerTtlMs) {
		this.offerTtlMs = offerTtlMs;
	}

	public long getRetryDelayMs() {
		return retryDelayMs;
	}

	public void setRetryDelayMs(long retryDelayMs) {
		this.retryDelayMs = retryDelayMs;
	}

	public int getMaxRetryAttempts() {
		return maxRetryAttempts;
	}

	public void setMaxRetryAttempts(int maxRetryAttempts) {
		this.maxRetryAttempts = maxRetryAttempts;
	}

	public long getSweeperIntervalMs() {
		return sweeperIntervalMs;
	}

	public void setSweeperIntervalMs(long sweeperIntervalMs) {
		this.sweeperIntervalMs = sweeperIntervalMs;
	}

	public long getSweeperReadyGraceSeconds() {
		return sweeperReadyGraceSeconds;
	}

	public void setSweeperReadyGraceSeconds(long sweeperReadyGraceSeconds) {
		this.sweeperReadyGraceSeconds = sweeperReadyGraceSeconds;
	}

}
