package com.tomatolive.common.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.outbox")
public class OutboxProperties {

	private long pollIntervalMs = 500L;
	private int batchSize = 20;
	private long confirmTimeoutMs = 5_000L;

	public long getPollIntervalMs() {
		return pollIntervalMs;
	}

	public void setPollIntervalMs(long pollIntervalMs) {
		this.pollIntervalMs = pollIntervalMs;
	}

	public int getBatchSize() {
		return batchSize;
	}

	public void setBatchSize(int batchSize) {
		this.batchSize = batchSize;
	}

	public long getConfirmTimeoutMs() {
		return confirmTimeoutMs;
	}

	public void setConfirmTimeoutMs(long confirmTimeoutMs) {
		this.confirmTimeoutMs = confirmTimeoutMs;
	}

}
