package com.tomatolive.integration;

import java.time.Duration;
import java.util.List;

import com.tomatolive.config.RabbitMqConfig;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Shared Testcontainers base class for M7+ integration, concurrency, and load tests.
 * Starts real MySQL 8.4 (InnoDB), Redis 7.4, and RabbitMQ 4 containers once per test JVM
 * and wires Spring Boot dynamically to those isolated containers.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class AbstractContainerIntegrationTest {

	protected static final String TEST_JWT_SECRET =
			"tomato_live_testcontainers_jwt_secret_key_must_be_32_plus_bytes_1234";
	protected static final String TEST_WEBHOOK_SECRET =
			"tomato_live_testcontainers_webhook_secret_key";
	protected static final String TEST_ADMIN_EMAIL =
			"admin@testcontainers.local";
	protected static final String TEST_ADMIN_PASSWORD =
			"AdminTestPass123!";

	protected static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.4"))
			.withDatabaseName("tomato_live")
			.withUsername("tomato_user")
			.withPassword("tomato_test_password")
			.withCommand("--max_connections=250")
			.withStartupTimeout(Duration.ofMinutes(3));

	protected static final GenericContainer<?> REDIS = new GenericContainer<>(
			DockerImageName.parse("redis:7.4-alpine"))
			.withExposedPorts(6379);

	protected static final RabbitMQContainer RABBITMQ = new RabbitMQContainer(
			DockerImageName.parse("rabbitmq:4-management"))
			.withStartupTimeout(Duration.ofMinutes(3));

	static {
		Startables.deepStart(MYSQL, REDIS, RABBITMQ).join();
	}

	@DynamicPropertySource
	static void registerContainerProperties(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
		registry.add("spring.datasource.username", MYSQL::getUsername);
		registry.add("spring.datasource.password", MYSQL::getPassword);
		registry.add("spring.datasource.hikari.maximum-pool-size", () -> "40");

		registry.add("spring.data.redis.url",
				() -> "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));

		registry.add("spring.rabbitmq.host", RABBITMQ::getHost);
		registry.add("spring.rabbitmq.port", RABBITMQ::getAmqpPort);
		registry.add("spring.rabbitmq.username", RABBITMQ::getAdminUsername);
		registry.add("spring.rabbitmq.password", RABBITMQ::getAdminPassword);
		registry.add("spring.rabbitmq.listener.simple.auto-startup", () -> "true");
		registry.add("app.outbox.relay-enabled", () -> "true");

		registry.add("app.jwt.secret", () -> TEST_JWT_SECRET);
		registry.add("app.payment.webhook-secret", () -> TEST_WEBHOOK_SECRET);
		registry.add("app.admin.email", () -> TEST_ADMIN_EMAIL);
		registry.add("app.admin.password", () -> TEST_ADMIN_PASSWORD);
		registry.add("app.eval-hooks-enabled", () -> "true");
	}

	@LocalServerPort
	protected int port;

	@Autowired
	protected JdbcTemplate jdbcTemplate;

	@Autowired
	protected StringRedisTemplate redisTemplate;

	@Autowired
	protected RabbitAdmin rabbitAdmin;

	/**
	 * Clears transient test data across RabbitMQ, Redis, and MySQL while preserving
	 * Flyway schema history and the seeded admin account.
	 */
	protected void resetContainerState() {
		purgeDispatchQueues();
		jdbcTemplate.update("DELETE FROM outbox_events");
		try {
			Thread.sleep(150L);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
		}
		purgeDispatchQueues();
		flushRedis();
		jdbcTemplate.update("DELETE FROM offers");
		jdbcTemplate.update("DELETE FROM outbox_events");
		jdbcTemplate.update("DELETE FROM payment_events");
		jdbcTemplate.update("DELETE FROM idempotency_keys");
		jdbcTemplate.update("DELETE FROM order_events");
		jdbcTemplate.update("DELETE FROM order_items");
		jdbcTemplate.update("DELETE FROM orders");
		jdbcTemplate.update("DELETE FROM riders");
		jdbcTemplate.update("DELETE FROM restaurants");
		jdbcTemplate.update("DELETE FROM users WHERE email <> ?", TEST_ADMIN_EMAIL);
	}

	protected void purgeDispatchQueues() {
		for (String queue : List.of(
				RabbitMqConfig.QUEUE_DISPATCH,
				RabbitMqConfig.QUEUE_DISPATCH_RETRY,
				RabbitMqConfig.QUEUE_OFFER_TIMER,
				RabbitMqConfig.QUEUE_OFFER_EXPIRED,
				RabbitMqConfig.QUEUE_DLQ
		)) {
			rabbitAdmin.purgeQueue(queue, false);
		}
	}

	protected void flushRedis() {
		redisTemplate.execute((RedisConnection connection) -> {
			connection.serverCommands().flushDb();
			return null;
		});
	}

	protected String baseUrl() {
		return "http://localhost:" + port;
	}
}
