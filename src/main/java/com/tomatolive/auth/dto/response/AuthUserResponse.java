package com.tomatolive.auth.dto.response;

import java.time.Instant;

import com.tomatolive.user.enums.UserRole;

public record AuthUserResponse(
		Long id,
		String email,
		String fullName,
		UserRole role,
		Instant createdAt
) {
}
