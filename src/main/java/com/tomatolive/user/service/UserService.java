package com.tomatolive.user.service;

import java.util.Locale;
import java.util.Optional;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.user.entity.User;
import com.tomatolive.user.entity.UserRole;
import com.tomatolive.user.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {

	private final UserRepository userRepository;

	public UserService(UserRepository userRepository) {
		this.userRepository = userRepository;
	}

	@Transactional(readOnly = true)
	public Optional<User> findByEmail(String email) {
		return userRepository.findByEmailIgnoreCase(normalizeEmail(email));
	}

	@Transactional(readOnly = true)
	public boolean existsByEmail(String email) {
		return userRepository.existsByEmailIgnoreCase(normalizeEmail(email));
	}

	@Transactional(readOnly = true)
	public boolean existsByRole(UserRole role) {
		return userRepository.existsByRole(role);
	}

	@Transactional(readOnly = true)
	public User getRequiredById(Long id) {
		return userRepository.findById(id)
				.orElseThrow(() -> new ResourceNotFoundException("USER_NOT_FOUND", "User not found"));
	}

	@Transactional
	public User save(User user) {
		user.setEmail(normalizeEmail(user.getEmail()));
		return userRepository.save(user);
	}

	public static String normalizeEmail(String email) {
		return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
	}

}
