package com.tomatolive.auth.security;

import com.tomatolive.common.exception.UnauthorizedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class CurrentUserProvider {

	public AuthenticatedUser getCurrentUser() {
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication == null || !authentication.isAuthenticated()) {
			throw new UnauthorizedException("UNAUTHORIZED", "Authentication required");
		}
		Object principal = authentication.getPrincipal();
		if (principal instanceof AuthenticatedUser authenticatedUser) {
			return authenticatedUser;
		}
		throw new UnauthorizedException("UNAUTHORIZED", "Authentication required");
	}

}
