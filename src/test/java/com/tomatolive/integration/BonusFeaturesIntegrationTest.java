package com.tomatolive.integration;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.tomatolive.dispatch.entity.Offer;
import com.tomatolive.dispatch.enums.OfferStatus;
import com.tomatolive.dispatch.repository.OfferRepository;
import com.tomatolive.dispatch.service.DispatchService;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderEvent;
import com.tomatolive.order.repository.OrderEventRepository;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.payment.service.WebhookSignatureVerifier;
import com.tomatolive.ratelimit.service.RateLimitProperties;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.tracking.dto.response.EtaEstimate;
import com.tomatolive.tracking.service.EtaCalculationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Bonus features (Guide Section 19) integration suite on real MySQL 8.4, Redis 7.4,
 * and RabbitMQ 4 Testcontainers:
 * 1. Redis counter rate limiting per user/IP (suitable limits for pings & tests).
 * 2. Surge-aware assignment (widened radius + longest-waiting order prioritization).
 * 3. Same-restaurant batching (close drops, capacity preservation, multi-stop route ETA).
 */
class BonusFeaturesIntegrationTest extends AbstractContainerIntegrationTest {

	private static final double BASE_LAT = 28.6139;
	private static final double BASE_LNG = 77.2090;

	@Autowired
	private RateLimitProperties rateLimitProperties;

	@Autowired
	private DispatchService dispatchService;

	@Autowired
	private OrderRepository orderRepository;

	@Autowired
	private OrderEventRepository orderEventRepository;

	@Autowired
	private OfferRepository offerRepository;

	@Autowired
	private RiderRepository riderRepository;

	@Autowired
	private EtaCalculationService etaCalculationService;

	@Autowired
	private ObjectMapper objectMapper;

	private final HttpClient httpClient = HttpClient.newHttpClient();

	@BeforeEach
	void setUp() {
		resetContainerState();
		restoreDefaultRateLimits();
	}

	@AfterEach
	void tearDown() {
		restoreDefaultRateLimits();
		resetContainerState();
	}

	private void restoreDefaultRateLimits() {
		rateLimitProperties.setEnabled(true);
		rateLimitProperties.setWindowSeconds(60L);
		rateLimitProperties.setDefaultLimit(1_000L);
		rateLimitProperties.setLocationLimit(300L);
		rateLimitProperties.setAuthLimit(60L);
		rateLimitProperties.setSupportLimit(60L);
	}

	// =========================================================================
	// Bonus 1: Redis Rate Limiting per User / IP
	// =========================================================================
	@Test
	void redisRateLimitingEnforcesPerUserPerIpAndDedicatedLocationBuckets() throws Exception {
		SeededActors actors = seedActors(1, 1, 2, 2);
		Actor rider = actors.riders().get(0);
		Actor userA = actors.customers().get(0);
		Actor userB = actors.customers().get(1);

		rateLimitProperties.setDefaultLimit(3L);
		rateLimitProperties.setLocationLimit(4L);
		rateLimitProperties.setAuthLimit(2L);

		// Per-user API bucket: User A gets 3 allowed requests, 4th -> 429
		for (int i = 1; i <= 3; i++) {
			HttpResponse<String> res = get("/api/auth/me", userA.token());
			assertThat(res.statusCode()).isEqualTo(200);
			assertThat(res.headers().firstValue("X-RateLimit-Limit")).contains("3");
			assertThat(res.headers().firstValue("X-RateLimit-Remaining")).contains(String.valueOf(3 - i));
		}
		HttpResponse<String> blockedA = get("/api/auth/me", userA.token());
		assertThat(blockedA.statusCode()).isEqualTo(429);
		assertThat(blockedA.body()).contains("\"code\":\"RATE_LIMIT_EXCEEDED\"");
		assertThat(blockedA.headers().firstValue("Retry-After")).isPresent();

		// User B from the SAME localhost IP has an independent per-user Redis counter -> 200
		assertThat(get("/api/auth/me", userB.token()).statusCode()).isEqualTo(200);

		// Dedicated Rider location bucket: 4 pings succeed, 5th -> 429
		for (int i = 1; i <= 4; i++) {
			HttpResponse<String> ping = post("/api/riders/" + rider.id() + "/location", rider.token(),
					"{\"lat\":28.6139,\"lng\":77.2090}");
			assertThat(ping.statusCode()).isEqualTo(200);
			assertThat(ping.headers().firstValue("X-RateLimit-Limit")).contains("4");
		}
		assertThat(post("/api/riders/" + rider.id() + "/location", rider.token(),
				"{\"lat\":28.6139,\"lng\":77.2090}").statusCode()).isEqualTo(429);

		// Per-IP anonymous auth bucket: 2 requests pass rate limit, 3rd -> 429
		String badLogin = "{\"email\":\"nobody@test.local\",\"password\":\"wrong\"}";
		assertThat(post("/api/auth/login", null, badLogin).statusCode()).isEqualTo(401);
		assertThat(post("/api/auth/login", null, badLogin).statusCode()).isEqualTo(401);
		assertThat(post("/api/auth/login", null, badLogin).statusCode()).isEqualTo(429);

		// Health probe remains exempt from rate limiting
		assertThat(get("/actuator/health", null).statusCode()).isEqualTo(200);
	}

	// =========================================================================
	// Bonus 2: Surge-Aware Dispatch (widened radius + longest-waiting first)
	// =========================================================================
	@Test
	void surgeAwareDispatchWidensRadiusAndPrioritizesLongestWaitingOrder() throws Exception {
		SeededActors actors = seedActors(1, 1, 2, 1);
		Actor rider = actors.riders().get(0);
		Actor restaurant = actors.restaurants().get(0);
		Actor customer1 = actors.customers().get(0);
		Actor customer2 = actors.customers().get(1);

		Map<String, Object> restCoords = jdbcTemplate.queryForMap(
				"SELECT lat, lng FROM restaurants WHERE id = ?", restaurant.id());
		double restLat = ((Number) restCoords.get("lat")).doubleValue();
		double restLng = ((Number) restCoords.get("lng")).doubleValue();

		// Place single capacity-1 rider ~7.2 km away (outside normal 5 km radius, inside 10 km surge radius)
		double riderLat = restLat + 0.065; // ~7.22 km north
		pingRider(rider, riderLat, restLng);

		// Part A: 1 READY order vs 1 free rider -> NO surge (1 <= 1) -> 5 km radius -> NO_RIDER
		long order1 = createPaidAcceptedOrder(customer1, restaurant, "surge-o1", restLat + 0.01, restLng);
		jdbcTemplate.update(
				"UPDATE orders SET status = 'READY', ready_at = DATE_SUB(created_at, INTERVAL 120 SECOND) WHERE id = ?",
				order1);

		DispatchService.DispatchOutcome nonSurgeOutcome = dispatchService.dispatchOrder(order1);
		assertThat(nonSurgeOutcome).isEqualTo(DispatchService.DispatchOutcome.NO_RIDER);
		assertThat(offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(order1)).isEmpty();

		// Part B: Add 2nd newer READY order -> 2 READY unassigned > 1 free rider -> SURGE ACTIVE!
		long order2 = createPaidAcceptedOrder(customer2, restaurant, "surge-o2", restLat + 0.01, restLng);
		jdbcTemplate.update("UPDATE orders SET status = 'READY', ready_at = created_at WHERE id = ?", order2);

		// Trigger dispatch specifically for the NEWER order2:
		// Surge must widen radius to 10 km AND prioritize the LONGEST-WAITING order1 first!
		DispatchService.DispatchOutcome order2Outcome = dispatchService.dispatchOrder(order2);
		assertThat(order2Outcome).isEqualTo(DispatchService.DispatchOutcome.NO_RIDER);

		List<Offer> order1Offers = offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(order1);
		assertThat(order1Offers).hasSize(1);
		assertThat(order1Offers.get(0).getStatus()).isEqualTo(OfferStatus.PENDING);
		assertThat(order1Offers.get(0).getRiderId()).isEqualTo(rider.id());

		// Verify surge metadata recorded on order1's offer event
		OrderEvent offerCreatedEvent = orderEventRepository.findByOrderIdOrderByCreatedAtAscIdAsc(order1).stream()
				.filter(e -> "ORDER_OFFER_CREATED".equals(e.getType()))
				.findFirst()
				.orElseThrow();
		assertThat(offerCreatedEvent.getDetail().get("surge_active")).isEqualTo(true);
		assertThat(((Number) offerCreatedEvent.getDetail().get("effective_radius_km")).doubleValue()).isEqualTo(10.0);

		// Capacity preserved strictly: rider has reserved=1, active=0, order2 has no offer
		Rider reloadedRider = riderRepository.findById(rider.id()).orElseThrow();
		assertThat(reloadedRider.getReservedCount()).isEqualTo(1);
		assertThat(reloadedRider.getActiveCount()).isZero();
		assertThat(offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(order2)).isEmpty();
	}

	// =========================================================================
	// Bonus 3: Same-Restaurant Batching + Capacity Preservation + Route ETA
	// =========================================================================
	@Test
	void batchingOffersSecondOrderWithCloseDropPreservesCapacityAndComputesMultiStopRouteEta() throws Exception {
		SeededActors actors = seedActors(2, 1, 3, 2);
		Actor riderA = actors.riders().get(0);
		Actor riderB = actors.riders().get(1);
		Actor restaurant = actors.restaurants().get(0);
		Actor cust1 = actors.customers().get(0);
		Actor cust2 = actors.customers().get(1);
		Actor cust3 = actors.customers().get(2);

		Map<String, Object> restCoords = jdbcTemplate.queryForMap(
				"SELECT lat, lng FROM restaurants WHERE id = ?", restaurant.id());
		double restLat = ((Number) restCoords.get("lat")).doubleValue();
		double restLng = ((Number) restCoords.get("lng")).doubleValue();

		// Rider A is 1.5 km south heading to restaurant; Rider B is 0.1 km from restaurant (closer!)
		pingRider(riderA, restLat - 0.0135, restLng);
		pingRider(riderB, restLat + 0.0008, restLng);

		// Assign Order 1 (Drop 1 = ~1.1 km north of restaurant) to Rider A (READY, heading to restaurant)
		double drop1Lat = restLat + 0.010;
		double drop1Lng = restLng;
		long order1 = createPaidAcceptedOrder(cust1, restaurant, "batch-o1", drop1Lat, drop1Lng);
		jdbcTemplate.update("UPDATE orders SET status = 'READY', ready_at = created_at, rider_id = ? WHERE id = ?",
				riderA.id(), order1);
		jdbcTemplate.update("UPDATE riders SET active_count = 1, reserved_count = 0 WHERE id = ?", riderA.id());

		// Order 2 at SAME restaurant with close Drop 2 (~0.9 km north of Drop 1, within 2.0 km batch threshold)
		double drop2Lat = restLat + 0.018;
		double drop2Lng = restLng;
		long order2 = createPaidAcceptedOrder(cust2, restaurant, "batch-o2", drop2Lat, drop2Lng);
		jdbcTemplate.update("UPDATE orders SET status = 'READY', ready_at = created_at WHERE id = ?", order2);

		// Dispatch Order 2 -> even though Rider B is closer to restaurant, batching must offer to Rider A!
		assertThat(dispatchService.dispatchOrder(order2)).isEqualTo(DispatchService.DispatchOutcome.OFFERED);
		Offer offer2 = offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(order2).get(0);
		assertThat(offer2.getRiderId()).isEqualTo(riderA.id());

		OrderEvent batchEvent = orderEventRepository.findByOrderIdOrderByCreatedAtAscIdAsc(order2).stream()
				.filter(e -> "ORDER_OFFER_CREATED".equals(e.getType()))
				.findFirst()
				.orElseThrow();
		assertThat(batchEvent.getDetail().get("batched")).isEqualTo(true);
		assertThat(((Number) batchEvent.getDetail().get("batched_with_order_id")).longValue()).isEqualTo(order1);

		// Rider A accepts Order 2 -> active=2, reserved=0 (capacity 2 reached)
		assertThat(post("/api/riders/" + riderA.id() + "/offers/" + offer2.getId() + "/accept",
				riderA.token(), "{}").statusCode()).isEqualTo(200);
		Rider reloadedA = riderRepository.findById(riderA.id()).orElseThrow();
		assertThat(reloadedA.getActiveCount()).isEqualTo(2);
		assertThat(reloadedA.getReservedCount()).isZero();

		// Order 3 at same restaurant with close drop -> Rider A is at full capacity (2/2),
		// so batching must preserve capacity and fall back to Rider B!
		long order3 = createPaidAcceptedOrder(cust3, restaurant, "batch-o3", drop1Lat + 0.001, drop1Lng);
		jdbcTemplate.update("UPDATE orders SET status = 'READY', ready_at = created_at WHERE id = ?", order3);
		assertThat(dispatchService.dispatchOrder(order3)).isEqualTo(DispatchService.DispatchOutcome.OFFERED);
		Offer offer3 = offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(order3).get(0);
		assertThat(offer3.getRiderId()).isEqualTo(riderB.id());
		assertThat(riderRepository.findById(riderA.id()).orElseThrow().getActiveCount()).isEqualTo(2);
		assertThat(riderRepository.findById(riderA.id()).orElseThrow().getReservedCount()).isZero();

		// Verify Multi-Stop Route ETA for Rider A carrying Order 1 (Stop 1) + Order 2 (Stop 2)
		Order o1Entity = orderRepository.findById(order1).orElseThrow();
		Order o2Entity = orderRepository.findById(order2).orElseThrow();

		EtaEstimate eta1BeforeMove = etaCalculationService.calculateEta(o1Entity);
		EtaEstimate eta2BeforeMove = etaCalculationService.calculateEta(o2Entity);
		assertThat(eta1BeforeMove.batchedOrderCount()).isEqualTo(2);
		assertThat(eta1BeforeMove.routeStopOrder()).isEqualTo(1);
		assertThat(eta2BeforeMove.batchedOrderCount()).isEqualTo(2);
		assertThat(eta2BeforeMove.routeStopOrder()).isEqualTo(2);
		assertThat(eta2BeforeMove.etaSeconds())
				.as("Second batched stop ETA must include stop 1 plus leg from drop 1 to drop 2")
				.isGreaterThan(eta1BeforeMove.etaSeconds());

		// As Rider A moves closer to restaurant, both batched route ETAs decrease
		pingRider(riderA, restLat - 0.002, restLng);
		EtaEstimate eta2Closer = etaCalculationService.calculateEta(o2Entity);
		assertThat(eta2Closer.etaSeconds()).isLessThan(eta2BeforeMove.etaSeconds());

		// Pick up both, deliver Order 1 -> Order 2 becomes single-stop route (batchedOrderCount=1)
		assertThat(post("/api/orders/" + order1 + "/status", riderA.token(), "{\"status\":\"PICKED_UP\"}")
				.statusCode()).isEqualTo(200);
		assertThat(post("/api/orders/" + order2 + "/status", riderA.token(), "{\"status\":\"PICKED_UP\"}")
				.statusCode()).isEqualTo(200);
		assertThat(post("/api/orders/" + order1 + "/status", riderA.token(), "{\"status\":\"DELIVERED\"}")
				.statusCode()).isEqualTo(200);

		pingRider(riderA, drop1Lat, drop1Lng);
		Order o2PickedUp = orderRepository.findById(order2).orElseThrow();
		EtaEstimate eta2Solo = etaCalculationService.calculateEta(o2PickedUp);
		assertThat(eta2Solo.batchedOrderCount()).isEqualTo(1);
		assertThat(eta2Solo.routeStopOrder()).isEqualTo(1);
		assertThat(eta2Solo.etaSeconds()).isLessThan(eta2Closer.etaSeconds());
	}

	// =========================================================================
	// Helpers
	// =========================================================================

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

	private long createPaidAcceptedOrder(
			Actor customer, Actor restaurant, String idemKey, double dropLat, double dropLng) throws Exception {
		String createBody = """
				{
				  "restaurant_id": %d,
				  "drop": {"lat": %s, "lng": %s},
				  "items": [{"name": "Combo", "qty": 1, "price": 300}]
				}
				""".formatted(restaurant.id(), dropLat, dropLng);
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

		String eventId = "evt_bonus_" + orderId + "_" + UUID.randomUUID();
		String webhookBody = """
				{"id": "%s", "type": "payment.succeeded", "data": {"order_id": %d, "amount": 300}}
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
		assertThat(httpClient.send(webhookReq, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);

		assertThat(post("/api/orders/" + orderId + "/status", restaurant.token(), "{\"status\":\"ACCEPTED\"}")
				.statusCode()).isEqualTo(200);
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
