package com.tomatolive.tracking.dto.response;

import java.time.Instant;

public record TrackingHeartbeatEvent(
		String type,
		Instant timestamp
) {
}
