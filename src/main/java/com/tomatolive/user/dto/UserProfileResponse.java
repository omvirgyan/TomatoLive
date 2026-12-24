package com.tomatolive.user.dto;

import java.time.Instant;

import com.tomatolive.user.entity.User;
import com.tomatolive.user.entity.UserRole;

public record UserProfileResponse(
		Long id,
		String email,
		String fullName,
		UserRole role,
		Instant createdAt
) {

	public static UserProfileResponse from(User user) {
		return new UserProfileResponse(
				user.getId(),
				user.getEmail(),
				user.getFullName(),
				user.getRole(),
				user.getCreatedAt()
		);
	}

}
