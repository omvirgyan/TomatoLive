package com.tomatolive.support.controller;

import com.tomatolive.support.dto.request.AskSupportRequest;
import com.tomatolive.support.dto.response.SupportAnswerResponse;
import com.tomatolive.support.service.SupportService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/support")
@RequiredArgsConstructor
public class SupportController {

	private final SupportService supportService;

	@PostMapping("/ask")
	public ResponseEntity<SupportAnswerResponse> askSupport(@Valid @RequestBody AskSupportRequest request) {
		return ResponseEntity.ok(supportService.askSupport(request));
	}

}
