package com.tomatolive.dispatch.service;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "app.dispatch")
public class DispatchProperties {

	private double searchRadiusKm = 5.0;
	private int searchLimit = 20;

	/**
	 * Bonus: Surge-aware dispatch widens radius/limit when READY unassigned orders outnumber free riders.
	 */
	private boolean surgeEnabled = true;
	private double surgeSearchRadiusKm = 10.0;
	private int surgeSearchLimit = 40;

	/**
	 * Bonus: Batching offers a second order to a rider heading to the same restaurant when drops are close.
	 */
	private boolean batchingEnabled = true;
	private double batchMaxDropDistanceKm = 2.0;

	private long cooldownSeconds = 120L;
	private long offerTtlMs = 30_000L;
	private long retryDelayMs = 5_000L;
	private int maxRetryAttempts = 5;
	private long sweeperIntervalMs = 10_000L;
	private long sweeperReadyGraceSeconds = 10L;

}
