package com.tomatolive.auth.dto;

import java.time.Instant;

import com.tomatolive.user.entity.User;
import com.tomatolive.user.entity.UserRole;

public record AuthUserResponse(
		Long id,
		String email,
		String fullName,
		UserRole role,
		Instant createdAt
) {

	public static AuthUserResponse from(User user) {
		return new AuthUserResponse(
				user.getId(),
				user.getEmail(),
				user.getFullName(),
				user.getRole(),
				user.getCreatedAt()
		);
	}

}
