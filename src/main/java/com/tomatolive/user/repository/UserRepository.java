package com.tomatolive.user.repository;

import java.util.Optional;

import com.tomatolive.user.entity.User;
import com.tomatolive.user.entity.UserRole;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<User, Long> {

	Optional<User> findByEmailIgnoreCase(String email);

	boolean existsByEmailIgnoreCase(String email);

	boolean existsByRole(UserRole role);

}
