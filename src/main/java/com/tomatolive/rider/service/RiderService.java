package com.tomatolive.rider.service;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RiderService {

	private final RiderRepository riderRepository;

	public RiderService(RiderRepository riderRepository) {
		this.riderRepository = riderRepository;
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

}
