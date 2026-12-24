package com.tomatolive.auth.dto;

public record AuthTokenResponse(
		String token,
		long expiresIn,
		AuthUserResponse user
) {
}
