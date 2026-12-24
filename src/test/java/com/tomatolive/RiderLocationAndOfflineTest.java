package com.tomatolive;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.tomatolive.auth.security.JwtService;
import com.tomatolive.common.exception.ServiceUnavailableException;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderLocationProperties;
import com.tomatolive.rider.service.RiderLocationService;
import com.tomatolive.rider.service.RiderLocationService.NearbyRiderCandidate;
import com.tomatolive.rider.transformer.RiderTransformer;
import com.tomatolive.user.entity.User;
import com.tomatolive.user.enums.UserRole;
import com.tomatolive.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.GeoOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RiderLocationAndOfflineTest {

	@LocalServerPort
	private int port;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private RiderRepository riderRepository;

	@Autowired
	private RiderLocationService riderLocationService;

	@Autowired
	private RiderLocationProperties locationProperties;

	@Autowired
	private StringRedisTemplate redisTemplate;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private JwtService jwtService;

	private final HttpClient httpClient = HttpClient.newHttpClient();
	private final List<Long> createdUserIds = new ArrayList<>();

	@AfterEach
	void tearDown() {
		for (Long riderId : createdUserIds) {
			riderLocationService.removeRider(riderId);
		}
		if (!createdUserIds.isEmpty()) {
			userRepository.deleteAllById(createdUserIds);
			createdUserIds.clear();
		}
	}

	@Test
	void schemaConstraintsRejectRiderCapacityOverflowAndNegativeCounts() {
		User riderUser = createRider(2);

		Rider overflow = riderRepository.findById(riderUser.getId()).orElseThrow();
		overflow.setActiveCount(1);
		overflow.setReservedCount(2); // 1 + 2 > capacity 2
		assertThatThrownBy(() -> riderRepository.saveAndFlush(overflow))
				.isInstanceOf(DataIntegrityViolationException.class);

		Rider negative = riderRepository.findById(riderUser.getId()).orElseThrow();
		negative.setActiveCount(-1);
		negative.setReservedCount(0);
		assertThatThrownBy(() -> riderRepository.saveAndFlush(negative))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void validLocationPingUpdatesRedisGeoLongitudeFirstAndLastSeenAndRejectsInvalidOrWrongRider() throws Exception {
		User riderA = createRider(2);
		User riderB = createRider(2);
		String tokenA = jwtService.generateToken(riderA);
		String tokenB = jwtService.generateToken(riderB);

		Instant beforePingUpdatedAt = riderRepository.findById(riderA.getId()).orElseThrow().getUpdatedAt();

		// Valid ping
		double lat = 28.6139;
		double lng = 77.2090;
		HttpResponse<String> okRes = sendLocationPing(riderA.getId(), tokenA, "{\"lat\":28.6139,\"lng\":77.2090}");
		assertThat(okRes.statusCode()).isEqualTo(200);
		assertThat(okRes.body()).contains("\"rider_id\":" + riderA.getId());

		// Verify Redis GEO stores longitude first (x), latitude second (y)
		List<Point> positions = redisTemplate.opsForGeo()
				.position(locationProperties.getGeoKey(), String.valueOf(riderA.getId()));
		assertThat(positions).isNotNull().hasSize(1);
		assertThat(positions.get(0)).isNotNull();
		assertThat(positions.get(0).getX()).isCloseTo(lng, within(0.001));
		assertThat(positions.get(0).getY()).isCloseTo(lat, within(0.001));

		// Verify riders:last_seen sorted set has recent epoch ms score
		Double lastSeen = redisTemplate.opsForZSet()
				.score(locationProperties.getLastSeenKey(), String.valueOf(riderA.getId()));
		assertThat(lastSeen).isNotNull();
		assertThat(Math.abs(System.currentTimeMillis() - lastSeen.longValue())).isLessThan(15_000L);

		// Verify MySQL rider row was NOT written on ping
		Instant afterPingUpdatedAt = riderRepository.findById(riderA.getId()).orElseThrow().getUpdatedAt();
		assertThat(afterPingUpdatedAt).isEqualTo(beforePingUpdatedAt);

		// Profile endpoint reflects online status + live coordinates
		HttpRequest profileReq = HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + port + "/api/riders/" + riderA.getId()))
				.header("Authorization", "Bearer " + tokenA)
				.GET()
				.build();
		HttpResponse<String> profileRes = httpClient.send(profileReq, HttpResponse.BodyHandlers.ofString());
		assertThat(profileRes.statusCode()).isEqualTo(200);
		assertThat(profileRes.body()).contains("\"online\":true");
		assertThat(profileRes.body()).contains("\"available_slots\":2");

		// Invalid coordinates -> 400 VALIDATION_ERROR
		HttpResponse<String> badLat = sendLocationPing(riderA.getId(), tokenA, "{\"lat\":95.0,\"lng\":77.2090}");
		assertThat(badLat.statusCode()).isEqualTo(400);
		assertThat(badLat.body()).contains("\"code\":\"VALIDATION_ERROR\"");

		HttpResponse<String> badLng = sendLocationPing(riderA.getId(), tokenA, "{\"lat\":28.6139,\"lng\":-190.0}");
		assertThat(badLng.statusCode()).isEqualTo(400);
		assertThat(badLng.body()).contains("\"code\":\"VALIDATION_ERROR\"");

		// Wrong rider -> 403 FORBIDDEN
		HttpResponse<String> wrongRider = sendLocationPing(riderA.getId(), tokenB, "{\"lat\":28.6139,\"lng\":77.2090}");
		assertThat(wrongRider.statusCode()).isEqualTo(403);
	}

	@Test
	void silentRiderOver60SecondsExcludedBeforeCleanupAndEvictedByCleanup() throws Exception {
		User freshRider = createRider(2);
		User staleRider = createRider(2);

		// Fresh rider pings via HTTP
		HttpResponse<String> freshPing = sendLocationPing(
				freshRider.getId(),
				jwtService.generateToken(freshRider),
				"{\"lat\":28.6140,\"lng\":77.2091}"
		);
		assertThat(freshPing.statusCode()).isEqualTo(200);

		// Place stale rider closer to restaurant in Redis GEO, but with last_seen 65 seconds ago
		String staleMember = String.valueOf(staleRider.getId());
		redisTemplate.opsForGeo().add(locationProperties.getGeoKey(), new Point(77.2090, 28.6139), staleMember);
		long staleEpochMs = System.currentTimeMillis() - 65_000L;
		redisTemplate.opsForZSet().add(locationProperties.getLastSeenKey(), staleMember, (double) staleEpochMs);

		// BEFORE cleanup runs: dispatch freshness check MUST already exclude stale rider
		assertThat(riderLocationService.isRiderFresh(freshRider.getId())).isTrue();
		assertThat(riderLocationService.isRiderFresh(staleRider.getId())).isFalse();

		List<NearbyRiderCandidate> nearby = riderLocationService.findNearestFreshRiders(28.6139, 77.2090, 5.0, 20);
		List<Long> candidateIds = nearby.stream().map(NearbyRiderCandidate::riderId).toList();
		assertThat(candidateIds).contains(freshRider.getId());
		assertThat(candidateIds).doesNotContain(staleRider.getId());

		// Trigger offline cleanup -> stale rider evicted from BOTH riders:geo and riders:last_seen
		int evicted = riderLocationService.evictStaleRiders();
		assertThat(evicted).isGreaterThanOrEqualTo(1);

		assertThat(redisTemplate.opsForZSet().score(locationProperties.getLastSeenKey(), staleMember)).isNull();
		List<Point> staleGeo = redisTemplate.opsForGeo().position(locationProperties.getGeoKey(), staleMember);
		assertThat(staleGeo == null || staleGeo.isEmpty() || staleGeo.get(0) == null).isTrue();

		// Fresh rider remains present
		assertThat(redisTemplate.opsForZSet().score(locationProperties.getLastSeenKey(), String.valueOf(freshRider.getId())))
				.isNotNull();
	}

	@Test
	@SuppressWarnings("unchecked")
	void redisOutageReturns503AndCleanupHandlesSafely() {
		StringRedisTemplate brokenRedis = Mockito.mock(StringRedisTemplate.class);
		GeoOperations<String, String> brokenGeo = Mockito.mock(GeoOperations.class);
		when(brokenRedis.opsForGeo()).thenReturn(brokenGeo);
		when(brokenGeo.add(anyString(), any(Point.class), anyString()))
				.thenThrow(new RedisConnectionFailureException("Simulated Redis outage"));
		when(brokenRedis.opsForZSet())
				.thenThrow(new RedisConnectionFailureException("Simulated Redis outage"));

		RiderLocationService outageService = new RiderLocationService(
				brokenRedis,
				locationProperties,
				new RiderTransformer(),
				Mockito.mock(ApplicationEventPublisher.class),
				Clock.systemUTC()
		);

		assertThatThrownBy(() -> outageService.updateLocation(42L, 28.6139, 77.2090))
				.isInstanceOf(ServiceUnavailableException.class)
				.satisfies(ex -> assertThat(((ServiceUnavailableException) ex).getStatus())
						.isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));

		// Cleanup scheduler catches Redis outage safely without crashing
		assertThat(outageService.evictStaleRiders()).isZero();
	}

	private User createRider(int capacity) {
		User user = userRepository.save(new User(
				"Test Rider",
				"rider-" + UUID.randomUUID() + "@tomatolive.test",
				passwordEncoder.encode("StrongPass123!"),
				null,
				UserRole.RIDER
		));
		createdUserIds.add(user.getId());
		riderRepository.save(new Rider(user.getId(), capacity));
		return user;
	}

	private HttpResponse<String> sendLocationPing(Long riderId, String bearerToken, String jsonBody) throws Exception {
		HttpRequest req = HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + port + "/api/riders/" + riderId + "/location"))
				.header("Authorization", "Bearer " + bearerToken)
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(jsonBody))
				.build();
		return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
	}

}
