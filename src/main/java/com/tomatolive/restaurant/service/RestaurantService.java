package com.tomatolive.restaurant.service;

import java.math.BigDecimal;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.restaurant.entity.Restaurant;
import com.tomatolive.restaurant.repository.RestaurantRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RestaurantService {

	private final RestaurantRepository restaurantRepository;

	public RestaurantService(RestaurantRepository restaurantRepository) {
		this.restaurantRepository = restaurantRepository;
	}

	@Transactional
	public Restaurant create(Long userId, String name, BigDecimal lat, BigDecimal lng) {
		return restaurantRepository.save(new Restaurant(userId, name, lat, lng));
	}

	@Transactional(readOnly = true)
	public Restaurant getRequiredById(Long id) {
		return restaurantRepository.findById(id)
				.orElseThrow(() -> new ResourceNotFoundException("RESTAURANT_NOT_FOUND", "Restaurant not found"));
	}

}
