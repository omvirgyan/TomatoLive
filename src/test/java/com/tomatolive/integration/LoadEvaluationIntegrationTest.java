package com.tomatolive.integration;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.tomatolive.config.RabbitMqConfig;
import com.tomatolive.payment.service.WebhookSignatureVerifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * M7 Step 34 — Evaluation-scale load test against real MySQL 8.4, Redis 7.4,
 * and RabbitMQ 4 Testcontainers:
 * 100 riders (capacity 2) and 300 orders within 2 minutes, exercising live pings,
 * signed payment webhooks, async dispatch, offer acceptance, intentional offer expiry,
 * pickup/delivery, and continuous invariant verification.
 */
class LoadEvaluationIntegrationTest extends AbstractContainerIntegrationTest {

	private static final double BASE_LAT = 28.6139;
	private static final double BASE_LNG = 77.2090;
	private static final int TOTAL_RIDERS = 100;
	private static final int TOTAL_RESTAURANTS = 10;
	private static final int TOTAL_CUSTOMERS = 50;
	private static final int RIDER_CAPACITY = 2;
	private static final int TOTAL_ORDERS = 300;
	private static final int INTENTIONALLY_IGNORED_OFFERS = 5;
	private static final long MAX_DURATION_MS = 120_000L;

	@Autowired
	private ObjectMapper objectMapper;

	private final HttpClient httpClient = HttpClient.newBuilder()
			.executor(Executors.newVirtualThreadPerTaskExecutor())
			.build();

	@BeforeEach
	void setUp() {
		resetContainerState();
	}

	@AfterEach
	void tearDown() {
		resetContainerState();
	}

	@Test
	@SuppressWarnings("unchecked")
	void hundredRidersAndThreeHundredOrdersCompleteWithinTwoMinutesWithZeroViolations() throws Exception {
		long runStartMs = System.currentTimeMillis();

		// 1. Seed 100 riders, 10 restaurants, 50 customers via /api/eval/actors
		SeededActors actors = seedActors(TOTAL_RIDERS, TOTAL_RESTAURANTS, TOTAL_CUSTOMERS, RIDER_CAPACITY);
		assertThat(actors.riders()).hasSize(TOTAL_RIDERS);

		// 2. Initial location pings for all 100 riders around the restaurant cluster
		pingAllRiders(actors.riders(), 0);

		AtomicBoolean running = new AtomicBoolean(true);
		AtomicInteger httpFailures = new AtomicInteger();
		AtomicInteger liveCapacityViolations = new AtomicInteger();
		AtomicInteger ignoredOffersCount = new AtomicInteger();
		Set<Long> ignoredOfferIds = ConcurrentHashMap.newKeySet();
		Map<Long, Long> readyAtByOrderId = new ConcurrentHashMap<>();
		List<Long> assignmentLatenciesMs = Collections.synchronizedList(new ArrayList<>());

		// Keep riders fresh every 15s and continuously sample MySQL for any capacity breach
		ScheduledExecutorService monitorScheduler = Executors.newScheduledThreadPool(2);
		monitorScheduler.scheduleAtFixedRate(() -> {
			if (!running.get()) {
				return;
			}
			try {
				pingAllRiders(actors.riders(), 1);
			} catch (Exception ignored) {
				// Best-effort heartbeat during load test
			}
		}, 15, 15, TimeUnit.SECONDS);

		monitorScheduler.scheduleAtFixedRate(() -> {
			if (!running.get()) {
				return;
			}
			try {
				Integer violations = jdbcTemplate.queryForObject("""
						SELECT COUNT(*) FROM riders
						WHERE active_count < 0
						   OR reserved_count < 0
						   OR (active_count + reserved_count) > capacity
						""", Integer.class);
				if (violations != null && violations > 0) {
					liveCapacityViolations.addAndGet(violations);
				}
			} catch (Exception ignored) {
				// Ignore transient teardown reads
			}
		}, 1, 1, TimeUnit.SECONDS);

		// 3. Start concurrent rider offer pollers (accept most offers, ignore first 5 to exercise 30s expiry + requeue)
		ExecutorService riderPool = Executors.newFixedThreadPool(20);
		List<Future<?>> riderWorkers = new ArrayList<>();
		int chunkSize = TOTAL_RIDERS / 20;
		for (int w = 0; w < 20; w++) {
			int from = w * chunkSize;
			int to = (w == 19) ? TOTAL_RIDERS : (w + 1) * chunkSize;
			List<Actor> assignedRiders = actors.riders().subList(from, to);
			riderWorkers.add(riderPool.submit(() -> {
				while (running.get()) {
					for (Actor rider : assignedRiders) {
						if (!running.get()) {
							break;
						}
						try {
							HttpResponse<String> offersRes = get("/api/riders/" + rider.id() + "/offers", rider.token());
							if (offersRes.statusCode() != 200) {
								httpFailures.incrementAndGet();
								continue;
							}
							List<Map<String, Object>> offers = objectMapper.readValue(offersRes.body(), List.class);
							if (offers == null || offers.isEmpty()) {
								continue;
							}
							for (Map<String, Object> offer : offers) {
								long offerId = ((Number) offer.get("id")).longValue();
								long orderId = ((Number) offer.get("order_id")).longValue();

								if (ignoredOfferIds.contains(offerId)) {
									continue;
								}
								// Intentionally ignore first 5 offers to exercise real 30s expiry & requeue
								if (ignoredOffersCount.get() < INTENTIONALLY_IGNORED_OFFERS
										&& ignoredOffersCount.incrementAndGet() <= INTENTIONALLY_IGNORED_OFFERS) {
									ignoredOfferIds.add(offerId);
									continue;
								}

								HttpResponse<String> acceptRes = post(
										"/api/riders/" + rider.id() + "/offers/" + offerId + "/accept",
										rider.token(),
										"{}"
								);
								if (acceptRes.statusCode() == 200) {
									long acceptedMs = System.currentTimeMillis();
									Long readyMs = readyAtByOrderId.get(orderId);
									if (readyMs != null) {
										assignmentLatenciesMs.add(Math.max(0L, acceptedMs - readyMs));
									}
									// Complete delivery promptly so rider slots recycle cleanly across all 300 orders
									HttpResponse<String> pickupRes = post(
											"/api/orders/" + orderId + "/status",
											rider.token(),
											"{\"status\":\"PICKED_UP\"}"
									);
									if (pickupRes.statusCode() == 200) {
										HttpResponse<String> deliveredRes = post(
												"/api/orders/" + orderId + "/status",
												rider.token(),
												"{\"status\":\"DELIVERED\"}"
										);
										if (deliveredRes.statusCode() != 200) {
											httpFailures.incrementAndGet();
										}
									} else {
										httpFailures.incrementAndGet();
									}
								} else if (acceptRes.statusCode() != 409) {
									httpFailures.incrementAndGet();
								}
							}
						} catch (Exception ex) {
							if (running.get()) {
								httpFailures.incrementAndGet();
							}
						}
					}
					try {
						Thread.sleep(150L);
					} catch (InterruptedException ie) {
						Thread.currentThread().interrupt();
						break;
					}
				}
			}));
		}

		// 4. Create, pay, accept, and mark READY all 300 orders concurrently
		ExecutorService orderPool = Executors.newFixedThreadPool(20);
		try {
			List<Future<Long>> orderFutures = new ArrayList<>();
			for (int i = 0; i < TOTAL_ORDERS; i++) {
				final int idx = i;
				orderFutures.add(orderPool.submit(() -> {
					Actor customer = actors.customers().get(idx % actors.customers().size());
					Actor restaurant = actors.restaurants().get(idx % actors.restaurants().size());
					long orderId = createPaidAcceptedReadyOrder(customer, restaurant, "load-300-" + idx);
					readyAtByOrderId.put(orderId, System.currentTimeMillis());
					return orderId;
				}));
			}
			for (Future<Long> future : orderFutures) {
				future.get(90, TimeUnit.SECONDS);
			}

			// 5. Wait until all 300 orders are DELIVERED (must finish within 2 minutes total!)
			long deadline = runStartMs + MAX_DURATION_MS;
			int deliveredCount = 0;
			while (System.currentTimeMillis() < deadline) {
				Integer count = jdbcTemplate.queryForObject(
						"SELECT COUNT(*) FROM orders WHERE status = 'DELIVERED'", Integer.class);
				deliveredCount = count == null ? 0 : count;
				if (deliveredCount == TOTAL_ORDERS) {
					break;
				}
				Thread.sleep(300L);
			}

			long elapsedMs = System.currentTimeMillis() - runStartMs;
			running.set(false);
			for (Future<?> w : riderWorkers) {
				w.get(15, TimeUnit.SECONDS);
			}

			// 6. Collect final invariants and operational metrics
			Integer finalCapacityViolations = jdbcTemplate.queryForObject("""
					SELECT COUNT(*) FROM riders
					WHERE active_count < 0
					   OR reserved_count < 0
					   OR (active_count + reserved_count) > capacity
					""", Integer.class);
			Integer doubleAssignments = jdbcTemplate.queryForObject("""
					SELECT COUNT(*) FROM (
					    SELECT order_id FROM offers WHERE status = 'ACCEPTED' GROUP BY order_id HAVING COUNT(*) > 1
					) t
					""", Integer.class);
			Integer expiredOffers = jdbcTemplate.queryForObject(
					"SELECT COUNT(*) FROM offers WHERE status = 'EXPIRED'", Integer.class);
			Integer unpublishedOutbox = jdbcTemplate.queryForObject(
					"SELECT COUNT(*) FROM outbox_events WHERE published_at IS NULL", Integer.class);
			Integer remainingActive = jdbcTemplate.queryForObject(
					"SELECT COALESCE(SUM(active_count), 0) FROM riders", Integer.class);
			Integer remainingReserved = jdbcTemplate.queryForObject(
					"SELECT COALESCE(SUM(reserved_count), 0) FROM riders", Integer.class);

			int dispatchDepth = getQueueMessageCount(RabbitMqConfig.QUEUE_DISPATCH);
			int retryDepth = getQueueMessageCount(RabbitMqConfig.QUEUE_DISPATCH_RETRY);
			int dlqDepth = getQueueMessageCount(RabbitMqConfig.QUEUE_DLQ);

			List<Long> sortedLatencies = new ArrayList<>(assignmentLatenciesMs);
			Collections.sort(sortedLatencies);
			long minLatency = sortedLatencies.isEmpty() ? 0 : sortedLatencies.get(0);
			long p50Latency = percentile(sortedLatencies, 0.50);
			long p95Latency = percentile(sortedLatencies, 0.95);
			long maxLatency = sortedLatencies.isEmpty() ? 0 : sortedLatencies.get(sortedLatencies.size() - 1);
			double avgLatency = sortedLatencies.stream().mapToLong(Long::longValue).average().orElse(0.0);

			System.out.printf(
					"LOAD_EVAL_REPORT riders=%d orders=%d delivered=%d elapsed_ms=%d "
							+ "latency_ms(min=%d,avg=%.1f,p50=%d,p95=%d,max=%d) "
							+ "expired_offers=%d http_failures=%d double_assignments=%d "
							+ "capacity_violations(live=%d,final=%d) queue_depth(dispatch=%d,retry=%d,dlq=%d) "
							+ "unpublished_outbox=%d%n",
					TOTAL_RIDERS, TOTAL_ORDERS, deliveredCount, elapsedMs,
					minLatency, avgLatency, p50Latency, p95Latency, maxLatency,
					expiredOffers, httpFailures.get(), doubleAssignments,
					liveCapacityViolations.get(), finalCapacityViolations,
					dispatchDepth, retryDepth, dlqDepth, unpublishedOutbox
			);

			assertThat(deliveredCount).isEqualTo(TOTAL_ORDERS);
			assertThat(elapsedMs).isLessThanOrEqualTo(MAX_DURATION_MS);
			assertThat(httpFailures.get()).isZero();
			assertThat(doubleAssignments).isZero();
			assertThat(liveCapacityViolations.get()).isZero();
			assertThat(finalCapacityViolations).isZero();
			assertThat(expiredOffers).isGreaterThanOrEqualTo(INTENTIONALLY_IGNORED_OFFERS);
			assertThat(dlqDepth).isZero();
			assertThat(remainingActive).isZero();
			assertThat(remainingReserved).isZero();
		} finally {
			running.set(false);
			orderPool.shutdownNow();
			riderPool.shutdownNow();
			monitorScheduler.shutdownNow();
			orderPool.awaitTermination(10, TimeUnit.SECONDS);
			riderPool.awaitTermination(10, TimeUnit.SECONDS);
			monitorScheduler.awaitTermination(10, TimeUnit.SECONDS);
		}
	}

	private int getQueueMessageCount(String queueName) {
		Properties props = rabbitAdmin.getQueueProperties(queueName);
		if (props == null) {
			return 0;
		}
		Object count = props.get(RabbitAdmin.QUEUE_MESSAGE_COUNT);
		return count instanceof Number n ? n.intValue() : 0;
	}

	private static long percentile(List<Long> sorted, double p) {
		if (sorted.isEmpty()) {
			return 0L;
		}
		int idx = Math.min(sorted.size() - 1, Math.max(0, (int) Math.ceil(p * sorted.size()) - 1));
		return sorted.get(idx);
	}

	@SuppressWarnings("unchecked")
	private SeededActors seedActors(int riders, int restaurants, int customers, int riderCapacity) throws Exception {
		String body = """
				{
				  "riders": %d,
				  "restaurants": %d,
				  "customers": %d,
				  "near": {"lat": %s, "lng": %s},
				  "rider_capacity": %d
				}
				""".formatted(riders, restaurants, customers, BASE_LAT, BASE_LNG, riderCapacity);

		HttpResponse<String> response = post("/api/eval/actors", null, body);
		assertThat(response.statusCode()).isEqualTo(200);

		Map<String, Object> parsed = objectMapper.readValue(response.body(), Map.class);
		return new SeededActors(
				extractActors((List<Map<String, Object>>) parsed.get("riders")),
				extractActors((List<Map<String, Object>>) parsed.get("restaurants")),
				extractActors((List<Map<String, Object>>) parsed.get("customers"))
		);
	}

	private static List<Actor> extractActors(List<Map<String, Object>> raw) {
		return raw.stream()
				.map(m -> new Actor(Long.parseLong(String.valueOf(m.get("id"))), String.valueOf(m.get("token"))))
				.toList();
	}

	private void pingAllRiders(List<Actor> riders, int tick) throws Exception {
		ExecutorService pingPool = Executors.newFixedThreadPool(20);
		try {
			List<Future<?>> futures = new ArrayList<>();
			for (int i = 0; i < riders.size(); i++) {
				final int idx = i;
				final Actor rider = riders.get(i);
				futures.add(pingPool.submit(() -> {
					double lat = BASE_LAT + ((idx % 10) - 5) * 0.001 + (tick * 0.0001);
					double lng = BASE_LNG + ((idx / 10) - 5) * 0.001 + (tick * 0.0001);
					HttpResponse<String> res = post(
							"/api/riders/" + rider.id() + "/location",
							rider.token(),
							"{\"lat\":" + lat + ",\"lng\":" + lng + "}"
					);
					assertThat(res.statusCode()).isEqualTo(200);
					return null;
				}));
			}
			for (Future<?> f : futures) {
				f.get(30, TimeUnit.SECONDS);
			}
		} finally {
			pingPool.shutdownNow();
			pingPool.awaitTermination(10, TimeUnit.SECONDS);
		}
	}

	private long createPaidAcceptedReadyOrder(Actor customer, Actor restaurant, String idemKey) throws Exception {
		String createBody = """
				{
				  "restaurant_id": %d,
				  "drop": {"lat": 28.6200, "lng": 77.2100},
				  "items": [{"name": "Thali", "qty": 1, "price": 300}]
				}
				""".formatted(restaurant.id());

		HttpRequest createReq = HttpRequest.newBuilder()
				.uri(URI.create(baseUrl() + "/api/orders"))
				.header("Content-Type", "application/json")
				.header("Authorization", "Bearer " + customer.token())
				.header("Idempotency-Key", idemKey)
				.POST(HttpRequest.BodyPublishers.ofString(createBody, StandardCharsets.UTF_8))
				.build();
		HttpResponse<String> createRes = httpClient.send(createReq, HttpResponse.BodyHandlers.ofString());
		assertThat(createRes.statusCode()).isEqualTo(201);
		Map<?, ?> parsed = objectMapper.readValue(createRes.body(), Map.class);
		long orderId = ((Number) parsed.get("id")).longValue();

		String eventId = "evt_load_" + orderId + "_" + UUID.randomUUID();
		String webhookBody = """
				{
				  "id": "%s",
				  "type": "payment.succeeded",
				  "data": {
				    "order_id": %d,
				    "amount": 300
				  }
				}
				""".formatted(eventId, orderId);
		long ts = Instant.now().getEpochSecond();
		String sig = "t=" + ts + ",v1=" + WebhookSignatureVerifier.computeSignatureHex(
				TEST_WEBHOOK_SECRET, ts, webhookBody.getBytes(StandardCharsets.UTF_8));
		HttpRequest webhookReq = HttpRequest.newBuilder()
				.uri(URI.create(baseUrl() + "/api/payments/webhook"))
				.header("Content-Type", "application/json")
				.header("X-Signature", sig)
				.POST(HttpRequest.BodyPublishers.ofString(webhookBody, StandardCharsets.UTF_8))
				.build();
		HttpResponse<String> webhookRes = httpClient.send(webhookReq, HttpResponse.BodyHandlers.ofString());
		assertThat(webhookRes.statusCode()).isEqualTo(200);

		HttpResponse<String> acceptRes = post(
				"/api/orders/" + orderId + "/status", restaurant.token(), "{\"status\":\"ACCEPTED\"}");
		assertThat(acceptRes.statusCode()).isEqualTo(200);

		HttpResponse<String> readyRes = post(
				"/api/orders/" + orderId + "/status", restaurant.token(), "{\"status\":\"READY\"}");
		assertThat(readyRes.statusCode()).isEqualTo(200);

		return orderId;
	}

	private HttpResponse<String> get(String path, String bearerToken) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder()
				.uri(URI.create(baseUrl() + path))
				.GET();
		if (bearerToken != null) {
			builder.header("Authorization", "Bearer " + bearerToken);
		}
		return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
	}

	private HttpResponse<String> post(String path, String bearerToken, String jsonBody) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder()
				.uri(URI.create(baseUrl() + path))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
		if (bearerToken != null) {
			builder.header("Authorization", "Bearer " + bearerToken);
		}
		return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
	}

	private record Actor(Long id, String token) {
	}

	private record SeededActors(List<Actor> riders, List<Actor> restaurants, List<Actor> customers) {
	}

}
