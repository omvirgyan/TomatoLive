package com.tomatolive.rider.service;

import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.rider.dto.response.RiderProfileResponse;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderLocationService.LiveRiderLocation;
import com.tomatolive.rider.transformer.RiderTransformer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class RiderService {

	private final RiderRepository riderRepository;
	private final RiderLocationService riderLocationService;
	private final RiderTransformer riderTransformer;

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
		Rider rider = lockRiderForUpdate(riderId);
		if (rider.getActiveCount() > 0) {
			rider.setActiveCount(rider.getActiveCount() - 1);
			riderRepository.save(rider);
		}
	}

	@Transactional
	public Rider lockRiderForUpdate(Long riderId) {
		return riderRepository.findByIdForUpdate(riderId)
				.orElseThrow(() -> new ResourceNotFoundException("RIDER_NOT_FOUND", "Rider not found"));
	}

	@Transactional(readOnly = true)
	public Set<Long> findAvailableRiderIds(Collection<Long> riderIds) {
		if (riderIds == null || riderIds.isEmpty()) {
			return Set.of();
		}
		return riderRepository.findAvailableRiderIds(riderIds);
	}

	@Transactional(readOnly = true)
	public long countRidersWithFreeCapacity() {
		return riderRepository.countRidersWithFreeCapacity();
	}

	/**
	 * Atomically reserves one capacity slot in MySQL using conditional SQL update.
	 * Guarantees active_count + reserved_count <= capacity under parallel dispatch consumers.
	 */
	@Transactional
	public boolean tryReserveCapacitySlot(Long riderId, Instant now) {
		return riderRepository.tryReserveSlot(riderId, now) == 1;
	}

	/**
	 * Converts one reserved slot to an active slot on an already-locked rider (order -> rider -> offer).
	 */
	@Transactional
	public void confirmReservedSlotToActive(Rider lockedRider, Instant now) {
		if (lockedRider.getReservedCount() <= 0) {
			throw new IllegalStateException("Rider has no reserved slot to confirm for riderId=" + lockedRider.getId());
		}
		lockedRider.setReservedCount(lockedRider.getReservedCount() - 1);
		lockedRider.setActiveCount(lockedRider.getActiveCount() + 1);
		lockedRider.setUpdatedAt(now);
		riderRepository.save(lockedRider);
	}

	/**
	 * Releases one reserved slot on an already-locked rider (expiry or cancellation).
	 */
	@Transactional
	public void releaseReservedSlot(Rider lockedRider, Instant now) {
		if (lockedRider.getReservedCount() > 0) {
			lockedRider.setReservedCount(lockedRider.getReservedCount() - 1);
			lockedRider.setUpdatedAt(now);
			riderRepository.save(lockedRider);
		}
	}

}
