package com.tomatolive.user.service;

import com.tomatolive.user.entity.User;
import com.tomatolive.user.entity.UserRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class AdminSeeder implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(AdminSeeder.class);

	private final AdminSeedProperties properties;
	private final UserService userService;
	private final PasswordEncoder passwordEncoder;

	public AdminSeeder(
			AdminSeedProperties properties,
			UserService userService,
			PasswordEncoder passwordEncoder
	) {
		this.properties = properties;
		this.userService = userService;
		this.passwordEncoder = passwordEncoder;
	}

	@Override
	public void run(ApplicationArguments args) {
		seedIfConfigured();
	}

	public void seedIfConfigured() {
		String rawEmail = properties.getEmail();
		String rawPassword = properties.getPassword();
		if (rawEmail == null || rawEmail.isBlank() || rawPassword == null || rawPassword.isBlank()) {
			log.info("Admin seed skipped: ADMIN_EMAIL and/or ADMIN_PASSWORD not configured");
			return;
		}

		String normalizedEmail = UserService.normalizeEmail(rawEmail);
		if (userService.existsByEmail(normalizedEmail)) {
			log.info("Admin seed skipped: account already exists");
			return;
		}

		User admin = new User(
				"System Admin",
				normalizedEmail,
				passwordEncoder.encode(rawPassword),
				null,
				UserRole.ADMIN
		);

		try {
			userService.save(admin);
			log.info("Seeded initial ADMIN account id={}", admin.getId());
		} catch (DataIntegrityViolationException ex) {
			log.info("Admin seed already completed concurrently");
		}
	}

}
