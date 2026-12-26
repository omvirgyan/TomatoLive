package com.tomatolive.delay.controller;

import com.tomatolive.delay.dto.response.AdminDelaysResponse;
import com.tomatolive.delay.service.DelayClassificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminDelayController {

	private final DelayClassificationService delayClassificationService;

	@GetMapping("/delays")
	public ResponseEntity<AdminDelaysResponse> getDelayedOrders(
			@RequestParam(name = "include_none", defaultValue = "false") boolean includeNone
	) {
		return ResponseEntity.ok(delayClassificationService.getAdminDelaysReport(includeNone));
	}

}
