package com.tomatolive.user.controller;

import com.tomatolive.auth.security.AuthorizationGuard;
import com.tomatolive.user.dto.UserProfileResponse;
import com.tomatolive.user.service.UserService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/users")
public class UserController {

	private final UserService userService;
	private final AuthorizationGuard authorizationGuard;

	public UserController(UserService userService, AuthorizationGuard authorizationGuard) {
		this.userService = userService;
		this.authorizationGuard = authorizationGuard;
	}

	@GetMapping("/{id}")
	public ResponseEntity<UserProfileResponse> getUserById(@PathVariable Long id) {
		authorizationGuard.requireSelfOrAdmin(id);
		return ResponseEntity.ok(UserProfileResponse.from(userService.getRequiredById(id)));
	}

}
