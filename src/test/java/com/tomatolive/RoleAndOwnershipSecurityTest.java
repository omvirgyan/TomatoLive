package com.tomatolive;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.auth.security.AuthorizationGuard;
import com.tomatolive.auth.security.JwtProperties;
import com.tomatolive.auth.security.JwtService;
import com.tomatolive.common.exception.ForbiddenException;
import com.tomatolive.user.entity.User;
import com.tomatolive.user.entity.UserRole;
import com.tomatolive.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RoleAndOwnershipSecurityTest {

	@LocalServerPort
	private int port;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private JwtProperties jwtProperties;

	@Autowired
	private AuthorizationGuard authorizationGuard;

	private final List<Long> createdUserIds = new ArrayList<>();
	private final HttpClient httpClient = HttpClient.newHttpClient();

	@AfterEach
	void tearDown() {
		SecurityContextHolder.clearContext();
		if (!createdUserIds.isEmpty()) {
			userRepository.deleteAllById(createdUserIds);
			createdUserIds.clear();
		}
	}

	@Test
	void unauthenticatedAndInvalidTokensReturn401WithErrorShape() throws Exception {
		HttpResponse<String> noToken = send("GET", "/api/auth/me", null, null);
		assertThat(noToken.statusCode()).isEqualTo(401);
		assertThat(noToken.body()).contains("\"code\":\"UNAUTHORIZED\"");

		HttpResponse<String> badToken = send("GET", "/api/auth/me", "not.a.valid.jwt", null);
		assertThat(badToken.statusCode()).isEqualTo(401);
		assertThat(badToken.body()).contains("\"code\":\"INVALID_TOKEN\"");

		// Issue an already-expired token using a fixed clock 2 hours in the past
		JwtService pastJwtService = new JwtService(
				jwtProperties,
				Clock.fixed(Instant.now().minusSeconds(7200), ZoneOffset.UTC)
		);
		String expiredToken = pastJwtService.generateToken(999L, UserRole.CUSTOMER, "expired@test.local");
		HttpResponse<String> expiredRes = send("GET", "/api/auth/me", expiredToken, null);
		assertThat(expiredRes.statusCode()).isEqualTo(401);
		assertThat(expiredRes.body()).contains("\"code\":\"TOKEN_EXPIRED\"");
	}

	@Test
	void roleRestrictionsEnforce403OnUnauthorizedRoutes() throws Exception {
		User customer = createUser(UserRole.CUSTOMER);
		User rider = createUser(UserRole.RIDER);
		String customerToken = jwtService.generateToken(customer);
		String riderToken = jwtService.generateToken(rider);

		assertThat(send("GET", "/api/admin/delays", customerToken, null).statusCode()).isEqualTo(403);
		assertThat(send("POST", "/api/riders/" + rider.getId() + "/location", customerToken, "{}").statusCode()).isEqualTo(403);
		assertThat(send("POST", "/api/orders", riderToken, "{}").statusCode()).isEqualTo(403);
		assertThat(send("POST", "/api/support/ask", riderToken, "{}").statusCode()).isEqualTo(403);
	}

	@Test
	void resourceOwnershipBlocksForeignUserAndAllowsOwnerAndAdmin() throws Exception {
		User customerA = createUser(UserRole.CUSTOMER);
		User customerB = createUser(UserRole.CUSTOMER);
		User admin = createUser(UserRole.ADMIN);

		String tokenA = jwtService.generateToken(customerA);
		String adminToken = jwtService.generateToken(admin);

		HttpResponse<String> selfRes = send("GET", "/api/users/" + customerA.getId(), tokenA, null);
		assertThat(selfRes.statusCode()).isEqualTo(200);
		assertThat(selfRes.body()).contains(customerA.getEmail());

		HttpResponse<String> foreignRes = send("GET", "/api/users/" + customerB.getId(), tokenA, null);
		assertThat(foreignRes.statusCode()).isEqualTo(403);
		assertThat(foreignRes.body()).contains("\"code\":\"RESOURCE_OWNERSHIP_REQUIRED\"");

		HttpResponse<String> adminRes = send("GET", "/api/users/" + customerA.getId(), adminToken, null);
		assertThat(adminRes.statusCode()).isEqualTo(200);
	}

	@Test
	void authorizationGuardEnforcesRiderSelfAndOrderParticipantOwnership() {
		setPrincipal(101L, UserRole.RIDER, "rider1@test.local");
		assertThat(authorizationGuard.requireSelf(101L).userId()).isEqualTo(101L);
		assertThatThrownBy(() -> authorizationGuard.requireSelf(202L))
				.isInstanceOf(ForbiddenException.class);

		setPrincipal(301L, UserRole.CUSTOMER, "cust1@test.local");
		assertThat(authorizationGuard.requireOrderParticipantOrAdmin(301L, 401L, 101L).userId()).isEqualTo(301L);
		assertThatThrownBy(() -> authorizationGuard.requireOrderParticipantOrAdmin(302L, 401L, 101L))
				.isInstanceOf(ForbiddenException.class);

		setPrincipal(101L, UserRole.RIDER, "rider1@test.local");
		assertThat(authorizationGuard.requireOrderParticipantOrAdmin(301L, 401L, 101L).userId()).isEqualTo(101L);
		assertThatThrownBy(() -> authorizationGuard.requireOrderParticipantOrAdmin(301L, 401L, 999L))
				.isInstanceOf(ForbiddenException.class);
	}

	@Test
	void evalHookIsDisabledByDefault() throws Exception {
		HttpResponse<String> response = send(
				"POST",
				"/api/eval/actors",
				null,
				"{\"riders\":1,\"restaurants\":1,\"customers\":1,\"near\":{\"lat\":28.6139,\"lng\":77.2090},\"rider_capacity\":2}"
		);
		assertThat(response.statusCode()).isIn(401, 403, 404);
	}

	private User createUser(UserRole role) {
		String uniqueEmail = role.name().toLowerCase() + "-" + UUID.randomUUID() + "@tomatolive.test";
		User user = new User("Test " + role.name(), uniqueEmail, passwordEncoder.encode("StrongPass123!"), null, role);
		User saved = userRepository.save(user);
		createdUserIds.add(saved.getId());
		return saved;
	}

	private void setPrincipal(Long userId, UserRole role, String email) {
		var principal = new AuthenticatedUser(userId, role, email);
		var auth = new UsernamePasswordAuthenticationToken(
				principal,
				null,
				List.of(new SimpleGrantedAuthority("ROLE_" + role.name()))
		);
		SecurityContextHolder.getContext().setAuthentication(auth);
	}

	private HttpResponse<String> send(String method, String path, String bearerToken, String jsonBody) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + port + path));
		if (bearerToken != null) {
			builder.header("Authorization", "Bearer " + bearerToken);
		}
		if ("POST".equals(method)) {
			builder.header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(jsonBody == null ? "" : jsonBody));
		} else {
			builder.GET();
		}
		return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
	}

}
