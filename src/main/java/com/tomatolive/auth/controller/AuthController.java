package com.tomatolive.auth.controller;

import com.tomatolive.auth.dto.request.LoginRequest;
import com.tomatolive.auth.dto.request.RegisterRequest;
import com.tomatolive.auth.dto.response.AuthTokenResponse;
import com.tomatolive.auth.dto.response.AuthUserResponse;
import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.auth.security.CurrentUserProvider;
import com.tomatolive.auth.service.AuthService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

	private final AuthService authService;
	private final CurrentUserProvider currentUserProvider;

	public AuthController(AuthService authService, CurrentUserProvider currentUserProvider) {
		this.authService = authService;
		this.currentUserProvider = currentUserProvider;
	}

	@PostMapping("/register")
	public ResponseEntity<AuthUserResponse> register(@Valid @RequestBody RegisterRequest request) {
		AuthUserResponse response = authService.register(request);
		return ResponseEntity.status(HttpStatus.CREATED).body(response);
	}

	@PostMapping("/login")
	public ResponseEntity<AuthTokenResponse> login(@Valid @RequestBody LoginRequest request) {
		return ResponseEntity.ok(authService.login(request));
	}

	@GetMapping("/me")
	public ResponseEntity<AuthUserResponse> me() {
		AuthenticatedUser current = currentUserProvider.getCurrentUser();
		return ResponseEntity.ok(authService.getCurrentUser(current.userId()));
	}

}
