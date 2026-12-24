package com.tomatolive.rider.scheduler;

import com.tomatolive.rider.service.RiderLocationService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class RiderOfflineCleanupScheduler {

	private final RiderLocationService riderLocationService;

	public RiderOfflineCleanupScheduler(RiderLocationService riderLocationService) {
		this.riderLocationService = riderLocationService;
	}

	@Scheduled(fixedDelayString = "${app.rider.location.cleanup-interval-ms:5000}")
	public void cleanupOfflineRiders() {
		riderLocationService.evictStaleRiders();
	}

}
