package com.tomatolive.user.controller;

import com.tomatolive.auth.security.AuthorizationGuard;
import com.tomatolive.user.dto.response.UserProfileResponse;
import com.tomatolive.user.service.UserService;
import com.tomatolive.user.transformer.UserTransformer;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

	private final UserService userService;
	private final AuthorizationGuard authorizationGuard;
	private final UserTransformer userTransformer;

	@GetMapping("/{id}")
	public ResponseEntity<UserProfileResponse> getUserById(@PathVariable Long id) {
		authorizationGuard.requireSelfOrAdmin(id);
		return ResponseEntity.ok(userTransformer.toProfileResponse(userService.getRequiredById(id)));
	}

}
