package com.tomatolive.auth.dto.request;

import com.tomatolive.user.enums.UserRole;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
		@NotBlank(message = "email is required")
		@Email(message = "must be a valid email address")
		@Size(max = 255, message = "email must be at most 255 characters")
		String email,

		@NotBlank(message = "password is required")
		@Size(min = 8, max = 72, message = "password must be between 8 and 72 characters")
		String password,

		@Size(max = 120, message = "fullName must be at most 120 characters")
		String fullName,

		@Size(max = 20, message = "phone must be at most 20 characters")
		String phone,

		UserRole role
) {
}
