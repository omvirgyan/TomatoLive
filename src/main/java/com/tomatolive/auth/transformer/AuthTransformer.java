package com.tomatolive.auth.transformer;

import com.tomatolive.auth.dto.request.RegisterRequest;
import com.tomatolive.auth.dto.response.AuthTokenResponse;
import com.tomatolive.auth.dto.response.AuthUserResponse;
import com.tomatolive.user.entity.User;
import com.tomatolive.user.enums.UserRole;
import org.springframework.stereotype.Component;

@Component
public class AuthTransformer {

	public User toUserEntity(
			RegisterRequest request,
			String normalizedEmail,
			String passwordHash,
			UserRole role
	) {
		return new User(
				trimToNull(request.fullName()),
				normalizedEmail,
				passwordHash,
				trimToNull(request.phone()),
				role
		);
	}

	public AuthUserResponse toAuthUserResponse(User user) {
		return new AuthUserResponse(
				user.getId(),
				user.getEmail(),
				user.getFullName(),
				user.getRole(),
				user.getCreatedAt()
		);
	}

	public AuthTokenResponse toAuthTokenResponse(String token, long expiresIn, User user) {
		return new AuthTokenResponse(token, expiresIn, toAuthUserResponse(user));
	}

	private static String trimToNull(String value) {
		if (value == null) {
			return null;
		}
		String trimmed = value.trim();
		return trimmed.isEmpty() ? null : trimmed;
	}

}
