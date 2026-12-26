package com.tomatolive.integration;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpServer;
import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.common.exception.ForbiddenException;
import com.tomatolive.delay.enums.DelayReason;
import com.tomatolive.dispatch.entity.Offer;
import com.tomatolive.dispatch.enums.OfferStatus;
import com.tomatolive.dispatch.repository.OfferRepository;
import com.tomatolive.payment.service.WebhookSignatureVerifier;
import com.tomatolive.rider.service.RiderLocationProperties;
import com.tomatolive.support.service.SupportProperties;
import com.tomatolive.support.service.SupportToolsService;
import com.tomatolive.user.enums.UserRole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiSupportAndDelaysIntegrationTest extends AbstractContainerIntegrationTest {

	private static final double BASE_LAT = 28.6139;
	private static final double BASE_LNG = 77.2090;

	@Autowired
	private OfferRepository offerRepository;

	@Autowired
	private RiderLocationProperties riderLocationProperties;

	@Autowired
	private SupportToolsService supportToolsService;

	@Autowired
	private SupportProperties supportProperties;

	@Autowired
	private ObjectMapper objectMapper;

	private final HttpClient httpClient = HttpClient.newHttpClient();

	@BeforeEach
	void setUp() {
		resetContainerState();
		supportProperties.setLlmApiKey("");
		supportProperties.setLlmApiUrl("https://api.openai.com/v1/chat/completions");
		supportProperties.setLlmTimeoutMs(4_000L);
	}

	@AfterEach
	void tearDown() {
		supportProperties.setLlmApiKey("");
		supportProperties.setLlmApiUrl("https://api.openai.com/v1/chat/completions");
		supportProperties.setLlmTimeoutMs(4_000L);
		resetContainerState();
	}

	@Test
	@SuppressWarnings("unchecked")
	void adminDelaysEndpointEnforcesAdminOnlyAndClassifiesAllEightDelayRules() throws Exception {
		SeededActors actors = seedActors(3, 1, 2, 2);
		Actor riderSignalLost = actors.riders().get(0);
		Actor riderTransitSlow = actors.riders().get(1);
		Actor riderHealthy = actors.riders().get(2);
		Actor restaurant = actors.restaurants().get(0);
		Actor customer = actors.customers().get(0);

		String adminToken = loginAsAdmin();

		// Authorization checks on /api/admin/delays
		assertThat(get("/api/admin/delays", null).statusCode()).isEqualTo(401);
		assertThat(get("/api/admin/delays", customer.token()).statusCode()).isEqualTo(403);
		assertThat(get("/api/admin/delays", riderHealthy.token()).statusCode()).isEqualTo(403);
		assertThat(get("/api/admin/delays", restaurant.token()).statusCode()).isEqualTo(403);

		Instant now = Instant.now();

		// 1. PAYMENT_PENDING: PLACED, unpaid, created > 5 min ago
		long orderPaymentPending = createOrder(customer, restaurant, "delay-1");
		jdbcTemplate.update("UPDATE orders SET created_at = DATE_SUB(created_at, INTERVAL 360 SECOND) WHERE id = ?",
				orderPaymentPending);

		// 2. RESTAURANT_NOT_ACCEPTED: PLACED, PAID > 5 min ago, not accepted
		long orderNotAccepted = createOrder(customer, restaurant, "delay-2");
		payOrder(orderNotAccepted, 500L);
		jdbcTemplate.update("UPDATE orders SET created_at = DATE_SUB(created_at, INTERVAL 400 SECOND) WHERE id = ?",
				orderNotAccepted);
		jdbcTemplate.update(
				"UPDATE order_events SET created_at = DATE_SUB(created_at, INTERVAL 360 SECOND) WHERE order_id = ? AND type = 'PAYMENT_SUCCEEDED'",
				orderNotAccepted);

		// 3. PREP_SLOW: ACCEPTED, accepted_at > 20 min ago
		long orderPrepSlow = createOrder(customer, restaurant, "delay-3");
		payOrder(orderPrepSlow, 500L);
		assertThat(post("/api/orders/" + orderPrepSlow + "/status", restaurant.token(), "{\"status\":\"ACCEPTED\"}")
				.statusCode()).isEqualTo(200);
		jdbcTemplate.update("UPDATE orders SET accepted_at = DATE_SUB(accepted_at, INTERVAL 1300 SECOND) WHERE id = ?",
				orderPrepSlow);

		// 4. NO_RIDER: READY, unassigned, order_events contains NO_RIDER
		long orderNoRider = createOrder(customer, restaurant, "delay-4");
		payOrder(orderNoRider, 500L);
		assertThat(post("/api/orders/" + orderNoRider + "/status", restaurant.token(), "{\"status\":\"ACCEPTED\"}")
				.statusCode()).isEqualTo(200);
		jdbcTemplate.update("UPDATE orders SET status = 'READY', ready_at = created_at WHERE id = ?",
				orderNoRider);
		jdbcTemplate.update("INSERT INTO order_events (order_id, type, detail, created_at) VALUES (?, 'NO_RIDER', '{}', NOW())",
				orderNoRider);

		// 5. OFFERS_EXPIRED: READY, unassigned, >= 2 expired offers
		long orderOffersExpired = createOrder(customer, restaurant, "delay-5");
		payOrder(orderOffersExpired, 500L);
		assertThat(post("/api/orders/" + orderOffersExpired + "/status", restaurant.token(), "{\"status\":\"ACCEPTED\"}")
				.statusCode()).isEqualTo(200);
		jdbcTemplate.update("UPDATE orders SET status = 'READY', ready_at = created_at WHERE id = ?",
				orderOffersExpired);
		Offer exp1 = new Offer(orderOffersExpired, riderSignalLost.id(), now.minusSeconds(60), now.minusSeconds(90));
		exp1.setStatus(OfferStatus.EXPIRED);
		Offer exp2 = new Offer(orderOffersExpired, riderTransitSlow.id(), now.minusSeconds(20), now.minusSeconds(50));
		exp2.setStatus(OfferStatus.EXPIRED);
		offerRepository.saveAllAndFlush(List.of(exp1, exp2));

		// 6. RIDER_SIGNAL_LOST: assigned rider silent > 60 seconds
		pingRider(riderSignalLost, BASE_LAT, BASE_LNG);
		redisTemplate.opsForZSet().add(
				riderLocationProperties.getLastSeenKey(),
				String.valueOf(riderSignalLost.id()),
				(double) (now.toEpochMilli() - 65_000L)
		);
		long orderSignalLost = createOrder(customer, restaurant, "delay-6");
		payOrder(orderSignalLost, 500L);
		jdbcTemplate.update(
				"UPDATE orders SET status = 'PICKED_UP', rider_id = ?, promised_eta = DATE_ADD(created_at, INTERVAL 600 SECOND) WHERE id = ?",
				riderSignalLost.id(), orderSignalLost);

		// 7. TRANSIT_SLOW: PICKED_UP, fresh rider, past promised_eta
		pingRider(riderTransitSlow, BASE_LAT, BASE_LNG);
		long orderTransitSlow = createOrder(customer, restaurant, "delay-7");
		payOrder(orderTransitSlow, 500L);
		jdbcTemplate.update(
				"UPDATE orders SET status = 'PICKED_UP', rider_id = ?, promised_eta = DATE_SUB(created_at, INTERVAL 120 SECOND) WHERE id = ?",
				riderTransitSlow.id(), orderTransitSlow);

		// 8. NONE: fresh active order with no delay
		pingRider(riderHealthy, BASE_LAT, BASE_LNG);
		long orderHealthy = createOrder(customer, restaurant, "delay-8");
		payOrder(orderHealthy, 500L);
		jdbcTemplate.update(
				"UPDATE orders SET status = 'PICKED_UP', rider_id = ?, promised_eta = DATE_ADD(created_at, INTERVAL 900 SECOND) WHERE id = ?",
				riderHealthy.id(), orderHealthy);

		// Fetch /api/admin/delays (default excludes NONE)
		HttpResponse<String> response = get("/api/admin/delays", adminToken);
		assertThat(response.statusCode()).isEqualTo(200);
		Map<String, Object> body = objectMapper.readValue(response.body(), Map.class);
		assertThat(((Number) body.get("total_delayed")).intValue()).isEqualTo(7);

		List<Map<String, Object>> delays = (List<Map<String, Object>>) body.get("delays");
		Map<Long, String> reasonByOrderId = new HashMap<>();
		for (Map<String, Object> item : delays) {
			reasonByOrderId.put(((Number) item.get("order_id")).longValue(), String.valueOf(item.get("delay_reason")));
		}

		assertThat(reasonByOrderId.get(orderPaymentPending)).isEqualTo(DelayReason.PAYMENT_PENDING.name());
		assertThat(reasonByOrderId.get(orderNotAccepted)).isEqualTo(DelayReason.RESTAURANT_NOT_ACCEPTED.name());
		assertThat(reasonByOrderId.get(orderPrepSlow)).isEqualTo(DelayReason.PREP_SLOW.name());
		assertThat(reasonByOrderId.get(orderNoRider)).isEqualTo(DelayReason.NO_RIDER.name());
		assertThat(reasonByOrderId.get(orderOffersExpired)).isEqualTo(DelayReason.OFFERS_EXPIRED.name());
		assertThat(reasonByOrderId.get(orderSignalLost)).isEqualTo(DelayReason.RIDER_SIGNAL_LOST.name());
		assertThat(reasonByOrderId.get(orderTransitSlow)).isEqualTo(DelayReason.TRANSIT_SLOW.name());
		assertThat(reasonByOrderId).doesNotContainKey(orderHealthy);

		// With include_none=true, healthy order appears with NONE
		HttpResponse<String> allRes = get("/api/admin/delays?include_none=true", adminToken);
		assertThat(allRes.statusCode()).isEqualTo(200);
		Map<String, Object> allBody = objectMapper.readValue(allRes.body(), Map.class);
		List<Map<String, Object>> allItems = (List<Map<String, Object>>) allBody.get("delays");
		assertThat(allItems).anySatisfy(item -> {
			assertThat(((Number) item.get("order_id")).longValue()).isEqualTo(orderHealthy);
			assertThat(item.get("delay_reason")).isEqualTo(DelayReason.NONE.name());
		});
	}

	@Test
	@SuppressWarnings("unchecked")
	void supportAskEnforcesOwnershipUsesReadOnlyToolsAndFallsBackSafelyWhenLlmFailsOrTimesOut() throws Exception {
		SeededActors actors = seedActors(1, 1, 2, 2);
		Actor rider = actors.riders().get(0);
		Actor restaurant = actors.restaurants().get(0);
		Actor owner = actors.customers().get(0);
		Actor foreignCustomer = actors.customers().get(1);

		long orderId = createOrder(owner, restaurant, "support-1");
		payOrder(orderId, 500L);
		assertThat(post("/api/orders/" + orderId + "/status", restaurant.token(), "{\"status\":\"ACCEPTED\"}")
				.statusCode()).isEqualTo(200);
		// Make order PREP_SLOW (>20 min)
		jdbcTemplate.update("UPDATE orders SET accepted_at = DATE_SUB(accepted_at, INTERVAL 1400 SECOND) WHERE id = ?",
				orderId);

		// 1. Authorization & ownership enforcement on POST /api/support/ask
		String reqJson = """
				{"order_id": %d, "question": "Why is my order delayed?"}
				""".formatted(orderId);
		assertThat(post("/api/support/ask", null, reqJson).statusCode()).isEqualTo(401);
		assertThat(post("/api/support/ask", rider.token(), reqJson).statusCode()).isEqualTo(403);
		assertThat(post("/api/support/ask", foreignCustomer.token(), reqJson).statusCode()).isEqualTo(403);

		// 2. Deterministic read-only backend tools enforce ownership & return grounded data
		AuthenticatedUser ownerAuth = new AuthenticatedUser(owner.id(), UserRole.CUSTOMER, "owner@test");
		AuthenticatedUser foreignAuth = new AuthenticatedUser(foreignCustomer.id(), UserRole.CUSTOMER, "foreign@test");
		assertThatThrownBy(() -> supportToolsService.getOrder(foreignAuth, orderId))
				.isInstanceOf(ForbiddenException.class);
		assertThat(supportToolsService.getOrder(ownerAuth, orderId).getId()).isEqualTo(orderId);
		assertThat(supportToolsService.getTimeline(ownerAuth, orderId)).isNotEmpty();
		assertThat(supportToolsService.getRiderLocation(ownerAuth, orderId)).isEmpty();
		assertThat(supportToolsService.getEta(ownerAuth, orderId).etaSeconds()).isNotNull();

		// 3. No LLM_API_KEY -> grounded safe template response with exact JSON contract
		HttpResponse<String> templateRes = post("/api/support/ask", owner.token(), reqJson);
		assertThat(templateRes.statusCode()).isEqualTo(200);
		Map<String, Object> templateBody = objectMapper.readValue(templateRes.body(), Map.class);
		assertThat(templateBody.keySet()).containsExactlyInAnyOrder("answer", "order_id", "status", "delay_reason");
		assertThat(((Number) templateBody.get("order_id")).longValue()).isEqualTo(orderId);
		assertThat(templateBody.get("status")).isEqualTo("ACCEPTED");
		assertThat(templateBody.get("delay_reason")).isEqualTo("PREP_SLOW");
		assertThat(String.valueOf(templateBody.get("answer"))).contains("Order #" + orderId);

		// 4. Local mock LLM server simulating 500 error, timeout, and valid response
		HttpServer mockLlm = HttpServer.create(new InetSocketAddress(0), 0);
		mockLlm.setExecutor(Executors.newCachedThreadPool());
		mockLlm.createContext("/error", exchange -> {
			byte[] out = "upstream error".getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(500, out.length);
			exchange.getResponseBody().write(out);
			exchange.close();
		});
		mockLlm.createContext("/slow", exchange -> {
			try {
				Thread.sleep(2_000L);
			} catch (InterruptedException ignored) {
				Thread.currentThread().interrupt();
			}
			byte[] out = "{}".getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, out.length);
			exchange.getResponseBody().write(out);
			exchange.close();
		});
		mockLlm.createContext("/ok", exchange -> {
			byte[] out = """
					{"choices":[{"message":{"content":"Your food is currently being prepared by the restaurant and is slightly delayed."}}]}
					""".getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, out.length);
			exchange.getResponseBody().write(out);
			exchange.close();
		});
		mockLlm.start();

		try {
			int llmPort = mockLlm.getAddress().getPort();
			supportProperties.setLlmApiKey("test_dummy_llm_key");
			supportProperties.setLlmTimeoutMs(600L);

			// 4a. LLM HTTP 500 -> safe template fallback, DB-authoritative status & delay_reason
			supportProperties.setLlmApiUrl("http://localhost:" + llmPort + "/error");
			HttpResponse<String> errFallback = post("/api/support/ask", owner.token(), reqJson);
			assertThat(errFallback.statusCode()).isEqualTo(200);
			Map<String, Object> errBody = objectMapper.readValue(errFallback.body(), Map.class);
			assertThat(errBody.get("status")).isEqualTo("ACCEPTED");
			assertThat(errBody.get("delay_reason")).isEqualTo("PREP_SLOW");
			assertThat(String.valueOf(errBody.get("answer"))).contains("Order #" + orderId);

			// 4b. LLM timeout -> safe template fallback
			supportProperties.setLlmApiUrl("http://localhost:" + llmPort + "/slow");
			HttpResponse<String> timeoutFallback = post("/api/support/ask", owner.token(), reqJson);
			assertThat(timeoutFallback.statusCode()).isEqualTo(200);
			Map<String, Object> timeoutBody = objectMapper.readValue(timeoutFallback.body(), Map.class);
			assertThat(timeoutBody.get("status")).isEqualTo("ACCEPTED");
			assertThat(timeoutBody.get("delay_reason")).isEqualTo("PREP_SLOW");
			assertThat(String.valueOf(timeoutBody.get("answer"))).contains("Order #" + orderId);

			// 4c. LLM HTTP 200 -> returns LLM text while backend STILL supplies authoritative status & delay_reason
			supportProperties.setLlmApiUrl("http://localhost:" + llmPort + "/ok");
			HttpResponse<String> okLlm = post("/api/support/ask", owner.token(), reqJson);
			assertThat(okLlm.statusCode()).isEqualTo(200);
			Map<String, Object> okBody = objectMapper.readValue(okLlm.body(), Map.class);
			assertThat(okBody.get("answer")).isEqualTo(
					"Your food is currently being prepared by the restaurant and is slightly delayed.");
			assertThat(okBody.get("status")).isEqualTo("ACCEPTED");
			assertThat(okBody.get("delay_reason")).isEqualTo("PREP_SLOW");
		} finally {
			mockLlm.stop(0);
		}
	}

	// =========================================================================
	// Helpers
	// =========================================================================

	@SuppressWarnings("unchecked")
	private String loginAsAdmin() throws Exception {
		String body = """
				{"email": "%s", "password": "%s"}
				""".formatted(TEST_ADMIN_EMAIL, TEST_ADMIN_PASSWORD);
		HttpResponse<String> res = post("/api/auth/login", null, body);
		assertThat(res.statusCode()).isEqualTo(200);
		Map<String, Object> parsed = objectMapper.readValue(res.body(), Map.class);
		return String.valueOf(parsed.get("token"));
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
		HttpResponse<String> res = post("/api/eval/actors", null, body);
		assertThat(res.statusCode()).isEqualTo(200);
		Map<String, Object> parsed = objectMapper.readValue(res.body(), Map.class);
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

	private void pingRider(Actor rider, double lat, double lng) throws Exception {
		assertThat(post("/api/riders/" + rider.id() + "/location", rider.token(),
				"{\"lat\":" + lat + ",\"lng\":" + lng + "}").statusCode()).isEqualTo(200);
	}

	private long createOrder(Actor customer, Actor restaurant, String idemKey) throws Exception {
		String body = """
				{
				  "restaurant_id": %d,
				  "drop": {"lat": 28.6250, "lng": 77.2150},
				  "items": [{"name": "Pasta", "qty": 2, "price": 250}]
				}
				""".formatted(restaurant.id());
		HttpRequest req = HttpRequest.newBuilder()
				.uri(URI.create(baseUrl() + "/api/orders"))
				.header("Content-Type", "application/json")
				.header("Authorization", "Bearer " + customer.token())
				.header("Idempotency-Key", idemKey)
				.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
				.build();
		HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
		assertThat(res.statusCode()).isEqualTo(201);
		Map<?, ?> parsed = objectMapper.readValue(res.body(), Map.class);
		return ((Number) parsed.get("id")).longValue();
	}

	private void payOrder(long orderId, long amount) throws Exception {
		String eventId = "evt_m9_" + orderId + "_" + UUID.randomUUID();
		String body = """
				{"id": "%s", "type": "payment.succeeded", "data": {"order_id": %d, "amount": %d}}
				""".formatted(eventId, orderId, amount);
		long ts = Instant.now().getEpochSecond();
		String sig = "t=" + ts + ",v1=" + WebhookSignatureVerifier.computeSignatureHex(
				TEST_WEBHOOK_SECRET, ts, body.getBytes(StandardCharsets.UTF_8));
		HttpRequest req = HttpRequest.newBuilder()
				.uri(URI.create(baseUrl() + "/api/payments/webhook"))
				.header("Content-Type", "application/json")
				.header("X-Signature", sig)
				.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
				.build();
		assertThat(httpClient.send(req, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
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
