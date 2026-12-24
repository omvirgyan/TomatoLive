package com.tomatolive.auth.service;

import com.tomatolive.auth.dto.AuthTokenResponse;
import com.tomatolive.auth.dto.AuthUserResponse;
import com.tomatolive.auth.dto.LoginRequest;
import com.tomatolive.auth.dto.RegisterRequest;
import com.tomatolive.auth.security.JwtService;
import com.tomatolive.common.exception.ConflictException;
import com.tomatolive.common.exception.ForbiddenException;
import com.tomatolive.common.exception.UnauthorizedException;
import com.tomatolive.user.entity.User;
import com.tomatolive.user.entity.UserRole;
import com.tomatolive.user.service.UserService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

	private final UserService userService;
	private final PasswordEncoder passwordEncoder;
	private final JwtService jwtService;

	public AuthService(
			UserService userService,
			PasswordEncoder passwordEncoder,
			JwtService jwtService
	) {
		this.userService = userService;
		this.passwordEncoder = passwordEncoder;
		this.jwtService = jwtService;
	}

	@Transactional
	public AuthUserResponse register(RegisterRequest request) {
		UserRole requestedRole = request.role() == null ? UserRole.CUSTOMER : request.role();
		if (requestedRole == UserRole.ADMIN) {
			throw new ForbiddenException(
					"ADMIN_REGISTRATION_FORBIDDEN",
					"Public registration cannot assign ADMIN role"
			);
		}

		String normalizedEmail = UserService.normalizeEmail(request.email());
		if (userService.existsByEmail(normalizedEmail)) {
			throw new ConflictException(
					"EMAIL_ALREADY_EXISTS",
					"An account with this email already exists"
			);
		}

		String passwordHash = passwordEncoder.encode(request.password());
		User user = new User(
				trimToNull(request.fullName()),
				normalizedEmail,
				passwordHash,
				trimToNull(request.phone()),
				requestedRole
		);

		try {
			User saved = userService.save(user);
			return AuthUserResponse.from(saved);
		} catch (DataIntegrityViolationException ex) {
			throw new ConflictException(
					"EMAIL_ALREADY_EXISTS",
					"An account with this email already exists"
			);
		}
	}

	@Transactional(readOnly = true)
	public AuthTokenResponse login(LoginRequest request) {
		User user = authenticateUser(request);
		String token = jwtService.generateToken(user);
		return new AuthTokenResponse(token, jwtService.getExpirationSeconds(), AuthUserResponse.from(user));
	}

	public String issueTokenForUser(User user) {
		return jwtService.generateToken(user);
	}

	@Transactional(readOnly = true)
	public AuthUserResponse getCurrentUser(Long userId) {
		return AuthUserResponse.from(userService.getRequiredById(userId));
	}

	@Transactional(readOnly = true)
	public User authenticateUser(LoginRequest request) {
		String normalizedEmail = UserService.normalizeEmail(request.email());
		User user = userService.findByEmail(normalizedEmail)
				.orElseThrow(() -> new UnauthorizedException("INVALID_CREDENTIALS", "Invalid email or password"));

		if (!user.isActive() || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
			throw new UnauthorizedException("INVALID_CREDENTIALS", "Invalid email or password");
		}
		return user;
	}

	private static String trimToNull(String value) {
		if (value == null) {
			return null;
		}
		String trimmed = value.trim();
		return trimmed.isEmpty() ? null : trimmed;
	}

}
