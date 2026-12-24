package com.tomatolive.rider.service;

import java.util.Optional;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.rider.dto.response.RiderProfileResponse;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderLocationService.LiveRiderLocation;
import com.tomatolive.rider.transformer.RiderTransformer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RiderService {

	private final RiderRepository riderRepository;
	private final RiderLocationService riderLocationService;
	private final RiderTransformer riderTransformer;

	public RiderService(
			RiderRepository riderRepository,
			RiderLocationService riderLocationService,
			RiderTransformer riderTransformer
	) {
		this.riderRepository = riderRepository;
		this.riderLocationService = riderLocationService;
		this.riderTransformer = riderTransformer;
	}

	@Transactional
	public Rider create(Long userId, int capacity) {
		return riderRepository.save(new Rider(userId, capacity));
	}

	@Transactional(readOnly = true)
	public Rider getRequiredById(Long id) {
		return riderRepository.findById(id)
				.orElseThrow(() -> new ResourceNotFoundException("RIDER_NOT_FOUND", "Rider not found"));
	}

	@Transactional(readOnly = true)
	public RiderProfileResponse getProfile(Long id) {
		Rider rider = getRequiredById(id);
		Optional<LiveRiderLocation> live = riderLocationService.getFreshLocation(id);
		if (live.isPresent()) {
			LiveRiderLocation loc = live.get();
			return riderTransformer.toProfileResponse(rider, true, loc.lat(), loc.lng(), loc.lastSeenEpochMs());
		}
		return riderTransformer.toProfileResponse(rider, false, null, null, null);
	}

	/**
	 * Locks rider row (caller MUST already hold the order row lock to preserve order -> rider lock ordering)
	 * and decrements active_count safely.
	 */
	@Transactional
	public void releaseActiveSlotForLockedOrder(Long riderId) {
		if (riderId == null) {
			return;
		}
		Rider rider = riderRepository.findByIdForUpdate(riderId)
				.orElseThrow(() -> new ResourceNotFoundException("RIDER_NOT_FOUND", "Rider not found"));
		if (rider.getActiveCount() > 0) {
			rider.setActiveCount(rider.getActiveCount() - 1);
			riderRepository.save(rider);
		}
	}

}
