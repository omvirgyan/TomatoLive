package com.tomatolive.rider.transformer;

import com.tomatolive.rider.dto.response.RiderLocationResponse;
import com.tomatolive.rider.dto.response.RiderProfileResponse;
import com.tomatolive.rider.entity.Rider;
import org.springframework.stereotype.Component;

@Component
public class RiderTransformer {

	public RiderLocationResponse toLocationResponse(Long riderId, double lat, double lng, long lastSeenEpochMs) {
		return new RiderLocationResponse(riderId, lat, lng, lastSeenEpochMs);
	}

	public RiderProfileResponse toProfileResponse(
			Rider rider,
			boolean online,
			Double lat,
			Double lng,
			Long lastSeenEpochMs
	) {
		int available = Math.max(0, rider.getCapacity() - rider.getActiveCount() - rider.getReservedCount());
		return new RiderProfileResponse(
				rider.getId(),
				rider.getCapacity(),
				rider.getActiveCount(),
				rider.getReservedCount(),
				available,
				online,
				lat,
				lng,
				lastSeenEpochMs
		);
	}

}
