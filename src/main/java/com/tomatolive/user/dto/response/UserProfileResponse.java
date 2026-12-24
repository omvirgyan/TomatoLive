package com.tomatolive.user.dto.response;

import java.time.Instant;

import com.tomatolive.user.enums.UserRole;

public record UserProfileResponse(
		Long id,
		String email,
		String fullName,
		UserRole role,
		Instant createdAt
) {
}
