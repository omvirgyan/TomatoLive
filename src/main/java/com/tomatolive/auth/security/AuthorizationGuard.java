package com.tomatolive.auth.security;

import java.util.Arrays;
import java.util.Objects;

import com.tomatolive.common.exception.ForbiddenException;
import com.tomatolive.user.entity.UserRole;
import org.springframework.stereotype.Component;

@Component
public class AuthorizationGuard {

	private final CurrentUserProvider currentUserProvider;

	public AuthorizationGuard(CurrentUserProvider currentUserProvider) {
		this.currentUserProvider = currentUserProvider;
	}

	public AuthenticatedUser requireAuthenticated() {
		return currentUserProvider.getCurrentUser();
	}

	public AuthenticatedUser requireRole(UserRole... allowedRoles) {
		AuthenticatedUser user = currentUserProvider.getCurrentUser();
		boolean allowed = Arrays.stream(allowedRoles).anyMatch(r -> r == user.role());
		if (!allowed) {
			throw new ForbiddenException("ROLE_FORBIDDEN", "You do not have permission to perform this action");
		}
		return user;
	}

	public AuthenticatedUser requireSelf(Long targetUserId) {
		AuthenticatedUser user = currentUserProvider.getCurrentUser();
		if (!Objects.equals(user.userId(), targetUserId)) {
			throw new ForbiddenException("RESOURCE_OWNERSHIP_REQUIRED", "You can only act on your own resource");
		}
		return user;
	}

	public AuthenticatedUser requireSelfOrAdmin(Long ownerUserId) {
		AuthenticatedUser user = currentUserProvider.getCurrentUser();
		if (user.role() == UserRole.ADMIN || Objects.equals(user.userId(), ownerUserId)) {
			return user;
		}
		throw new ForbiddenException("RESOURCE_OWNERSHIP_REQUIRED", "You do not have access to this resource");
	}

	public AuthenticatedUser requireOrderParticipantOrAdmin(Long customerId, Long restaurantId, Long riderId) {
		AuthenticatedUser user = currentUserProvider.getCurrentUser();
		boolean authorized = switch (user.role()) {
			case ADMIN -> true;
			case CUSTOMER -> Objects.equals(user.userId(), customerId);
			case RESTAURANT -> Objects.equals(user.userId(), restaurantId);
			case RIDER -> riderId != null && Objects.equals(user.userId(), riderId);
		};
		if (!authorized) {
			throw new ForbiddenException("ORDER_ACCESS_FORBIDDEN", "You do not have access to this order");
		}
		return user;
	}

}
