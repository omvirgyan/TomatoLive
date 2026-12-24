package com.tomatolive.auth.security;

import com.tomatolive.user.enums.UserRole;

public record AuthenticatedUser(
		Long userId,
		UserRole role,
		String email
) {
}
