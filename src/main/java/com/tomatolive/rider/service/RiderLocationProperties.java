package com.tomatolive.rider.service;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.rider.location")
public class RiderLocationProperties {

	private String geoKey = "riders:geo";
	private String lastSeenKey = "riders:last_seen";
	private long staleThresholdMs = 60_000L;
	private long cleanupIntervalMs = 5_000L;

	public String getGeoKey() {
		return geoKey;
	}

	public void setGeoKey(String geoKey) {
		this.geoKey = geoKey;
	}

	public String getLastSeenKey() {
		return lastSeenKey;
	}

	public void setLastSeenKey(String lastSeenKey) {
		this.lastSeenKey = lastSeenKey;
	}

	public long getStaleThresholdMs() {
		return staleThresholdMs;
	}

	public void setStaleThresholdMs(long staleThresholdMs) {
		this.staleThresholdMs = staleThresholdMs;
	}

	public long getCleanupIntervalMs() {
		return cleanupIntervalMs;
	}

	public void setCleanupIntervalMs(long cleanupIntervalMs) {
		this.cleanupIntervalMs = cleanupIntervalMs;
	}

}
