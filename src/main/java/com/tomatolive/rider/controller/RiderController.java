package com.tomatolive.rider.controller;

import com.tomatolive.auth.security.AuthorizationGuard;
import com.tomatolive.rider.dto.request.RiderLocationUpdateRequest;
import com.tomatolive.rider.dto.response.RiderLocationResponse;
import com.tomatolive.rider.dto.response.RiderProfileResponse;
import com.tomatolive.rider.service.RiderLocationService;
import com.tomatolive.rider.service.RiderService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders")
public class RiderController {

	private final RiderService riderService;
	private final RiderLocationService riderLocationService;
	private final AuthorizationGuard authorizationGuard;

	public RiderController(
			RiderService riderService,
			RiderLocationService riderLocationService,
			AuthorizationGuard authorizationGuard
	) {
		this.riderService = riderService;
		this.riderLocationService = riderLocationService;
		this.authorizationGuard = authorizationGuard;
	}

	@GetMapping("/{id}")
	public ResponseEntity<RiderProfileResponse> getProfile(@PathVariable Long id) {
		authorizationGuard.requireSelf(id);
		return ResponseEntity.ok(riderService.getProfile(id));
	}

	@PostMapping("/{id}/location")
	public ResponseEntity<RiderLocationResponse> updateLocation(
			@PathVariable Long id,
			@Valid @RequestBody RiderLocationUpdateRequest request
	) {
		authorizationGuard.requireSelf(id);
		return ResponseEntity.ok(riderLocationService.updateLocation(id, request.lat(), request.lng()));
	}

}
