package com.tomatolive.rider.service;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "app.rider.location")
public class RiderLocationProperties {

	private String geoKey = "riders:geo";
	private String lastSeenKey = "riders:last_seen";
	private long staleThresholdMs = 60_000L;
	private long cleanupIntervalMs = 5_000L;

}
