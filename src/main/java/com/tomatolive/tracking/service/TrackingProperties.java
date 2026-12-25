package com.tomatolive.tracking.service;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "app.tracking")
public class TrackingProperties {

	/**
	 * Starting assumption: road distance = straight-line Haversine distance * roadFactor.
	 */
	private double roadFactor = 1.3;

	/**
	 * Starting assumption: average delivery travel speed in km/h.
	 */
	private double averageSpeedKmh = 20.0;

	/**
	 * Starting assumption: default kitchen preparation duration (seconds) after ACCEPTED.
	 */
	private long defaultPrepTimeSeconds = 900L;

	/**
	 * SSE heartbeat interval in milliseconds (15 seconds default per Guide Section 12).
	 */
	private long heartbeatIntervalMs = 15_000L;

	/**
	 * Default SseEmitter timeout in milliseconds (clients reconnect and receive a fresh snapshot).
	 */
	private long sseTimeoutMs = 300_000L;

}
