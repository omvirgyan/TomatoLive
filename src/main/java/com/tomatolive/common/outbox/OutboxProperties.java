package com.tomatolive.common.outbox;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "app.outbox")
public class OutboxProperties {

	private boolean relayEnabled = true;
	private long pollIntervalMs = 500L;
	private int batchSize = 20;
	private long confirmTimeoutMs = 5_000L;

}
