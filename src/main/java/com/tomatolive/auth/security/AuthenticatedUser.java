package com.tomatolive.auth.security;

import com.tomatolive.user.entity.UserRole;

public record AuthenticatedUser(
		Long userId,
		UserRole role,
		String email
) {
}
