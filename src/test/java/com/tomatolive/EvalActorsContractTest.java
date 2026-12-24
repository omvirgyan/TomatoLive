package com.tomatolive;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.tomatolive.restaurant.entity.Restaurant;
import com.tomatolive.restaurant.repository.RestaurantRepository;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = "app.eval-hooks-enabled=true"
)
class EvalActorsContractTest {

	@LocalServerPort
	private int port;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private RestaurantRepository restaurantRepository;

	@Autowired
	private RiderRepository riderRepository;

	@Autowired
	private StringRedisTemplate redisTemplate;

	private final List<Long> createdUserIds = new ArrayList<>();

	@AfterEach
	void tearDown() {
		if (!createdUserIds.isEmpty()) {
			userRepository.deleteAllById(createdUserIds);
			createdUserIds.clear();
		}
	}

	@Test
	@SuppressWarnings("unchecked")
	void postEvalActorsMatchesExactJsonContractAndPersistsActorsWithoutRedisGeo() {
		RestClient client = RestClient.create("http://localhost:" + port);
		String requestJson = """
				{
				  "riders": 3,
				  "restaurants": 2,
				  "customers": 2,
				  "near": {"lat": 28.6139, "lng": 77.2090},
				  "rider_capacity": 2
				}
				""";

		ResponseEntity<Map<String, Object>> response = client.post()
				.uri("/api/eval/actors")
				.contentType(MediaType.APPLICATION_JSON)
				.body(requestJson)
				.retrieve()
				.toEntity(new ParameterizedTypeReference<>() {
				});

		assertThat(response.getStatusCode().value()).isEqualTo(200);
		Map<String, Object> body = response.getBody();
		assertThat(body).isNotNull();
		assertThat(body.keySet()).containsExactlyInAnyOrder("riders", "restaurants", "customers");

		List<Map<String, Object>> riders = (List<Map<String, Object>>) body.get("riders");
		List<Map<String, Object>> restaurants = (List<Map<String, Object>>) body.get("restaurants");
		List<Map<String, Object>> customers = (List<Map<String, Object>>) body.get("customers");

		assertThat(riders).hasSize(3);
		assertThat(restaurants).hasSize(2);
		assertThat(customers).hasSize(2);

		for (Map<String, Object> riderObj : riders) {
			assertThat(riderObj.keySet()).containsExactlyInAnyOrder("id", "token", "capacity");
			assertThat(riderObj.get("id")).isInstanceOf(String.class);
			assertThat(riderObj.get("token")).isInstanceOf(String.class);
			assertThat(riderObj.get("capacity")).isEqualTo(2);

			Long riderId = Long.parseLong((String) riderObj.get("id"));
			createdUserIds.add(riderId);

			Rider persisted = riderRepository.findById(riderId).orElseThrow();
			assertThat(persisted.getCapacity()).isEqualTo(2);
			assertThat(persisted.getActiveCount()).isZero();
			assertThat(persisted.getReservedCount()).isZero();

			// Generated riders must NOT be available in Redis GEO before their first location ping
			assertThat(redisTemplate.opsForGeo().position("riders:geo", String.valueOf(riderId)))
					.satisfies(positions -> assertThat(positions == null || positions.isEmpty() || positions.get(0) == null).isTrue());
		}

		for (Map<String, Object> restaurantObj : restaurants) {
			assertThat(restaurantObj.keySet()).containsExactlyInAnyOrder("id", "token");
			Long restaurantId = Long.parseLong((String) restaurantObj.get("id"));
			createdUserIds.add(restaurantId);

			Restaurant persisted = restaurantRepository.findById(restaurantId).orElseThrow();
			assertThat(persisted.getLat().doubleValue()).isBetween(28.59, 28.64);
			assertThat(persisted.getLng().doubleValue()).isBetween(77.18, 77.24);
		}

		for (Map<String, Object> customerObj : customers) {
			assertThat(customerObj.keySet()).containsExactlyInAnyOrder("id", "token");
			Long customerId = Long.parseLong((String) customerObj.get("id"));
			createdUserIds.add(customerId);
		}

		// Verify issued JWT tokens work on authenticated /api/auth/me endpoint
		String sampleRiderToken = (String) riders.get(0).get("token");
		Map<String, Object> me = client.get()
				.uri("/api/auth/me")
				.header("Authorization", "Bearer " + sampleRiderToken)
				.retrieve()
				.body(new ParameterizedTypeReference<>() {
				});
		assertThat(me).isNotNull();
		assertThat(me.get("role")).isEqualTo("RIDER");
		assertThat(String.valueOf(me.get("id"))).isEqualTo(riders.get(0).get("id"));
	}

}
