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
	private long cooldownSeconds = 120L;
	private long offerTtlMs = 30_000L;
	private long retryDelayMs = 5_000L;
	private int maxRetryAttempts = 5;
	private long sweeperIntervalMs = 10_000L;
	private long sweeperReadyGraceSeconds = 10L;

}
