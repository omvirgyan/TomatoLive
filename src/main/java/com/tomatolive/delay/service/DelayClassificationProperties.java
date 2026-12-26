package com.tomatolive.delay.service;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "app.delay")
public class DelayClassificationProperties {

	private long paymentPendingThresholdSeconds = 300L; // 5 minutes
	private long restaurantAcceptThresholdSeconds = 300L; // 5 minutes
	private long prepSlowThresholdSeconds = 1_200L; // 20 minutes
	private long offersExpiredMinCount = 2L;
	private long riderSignalLostThresholdMs = 60_000L; // 60 seconds

}
