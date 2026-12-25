package com.tomatolive.integration;

import java.util.List;
import java.util.Map;

import com.tomatolive.config.RabbitMqConfig;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

class TestcontainersSetupTest extends AbstractContainerIntegrationTest {

	@Test
	@SuppressWarnings("unchecked")
	void realMysqlRedisAndRabbitMqContainersStartMigrateAndPassHealthCheck() {
		// 1. Verify actual Testcontainers instances are running on isolated mapped ports
		assertThat(MYSQL.isRunning()).isTrue();
		assertThat(REDIS.isRunning()).isTrue();
		assertThat(RABBITMQ.isRunning()).isTrue();
		assertThat(MYSQL.getMappedPort(3306)).isNotEqualTo(3307);
		assertThat(REDIS.getMappedPort(6379)).isNotEqualTo(6380);
		assertThat(RABBITMQ.getAmqpPort()).isNotEqualTo(5673);

		// 2. Verify Flyway migrations V1-V6 succeeded on fresh container DB
		List<String> appliedVersions = jdbcTemplate.queryForList(
				"SELECT version FROM flyway_schema_history WHERE success = 1 ORDER BY installed_rank",
				String.class
		);
		assertThat(appliedVersions).contains("1", "2", "3", "4", "5", "6");

		// 3. Verify seeded admin exists in isolated container DB
		Integer adminCount = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM users WHERE email = ? AND role = 'ADMIN'",
				Integer.class,
				TEST_ADMIN_EMAIL
		);
		assertThat(adminCount).isEqualTo(1);

		// 4. Verify durable RabbitMQ queues exist on container broker
		for (String queue : List.of(
				RabbitMqConfig.QUEUE_DISPATCH,
				RabbitMqConfig.QUEUE_DISPATCH_RETRY,
				RabbitMqConfig.QUEUE_OFFER_TIMER,
				RabbitMqConfig.QUEUE_OFFER_EXPIRED,
				RabbitMqConfig.QUEUE_DLQ
		)) {
			assertThat(rabbitAdmin.getQueueProperties(queue))
					.as("Queue %s should exist on RabbitMQ container", queue)
					.isNotNull();
		}

		// 5. Verify Spring Boot /actuator/health reports db, redis, rabbit all UP
		RestClient restClient = RestClient.create(baseUrl());
		ResponseEntity<Map<String, Object>> response = restClient.get()
				.uri("/actuator/health")
				.retrieve()
				.toEntity(new ParameterizedTypeReference<>() {
				});

		assertThat(response.getStatusCode().value()).isEqualTo(200);
		Map<String, Object> body = response.getBody();
		assertThat(body).isNotNull();
		assertThat(body.get("status")).isEqualTo("UP");

		Map<String, Object> components = (Map<String, Object>) body.get("components");
		assertThat(components).containsKeys("db", "redis", "rabbit");
		assertThat(((Map<String, Object>) components.get("db")).get("status")).isEqualTo("UP");
		assertThat(((Map<String, Object>) components.get("redis")).get("status")).isEqualTo("UP");
		assertThat(((Map<String, Object>) components.get("rabbit")).get("status")).isEqualTo("UP");
	}
}
