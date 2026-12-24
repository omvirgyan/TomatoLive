package com.tomatolive.auth.dto.response;

public record AuthTokenResponse(
		String token,
		long expiresIn,
		AuthUserResponse user
) {
}
