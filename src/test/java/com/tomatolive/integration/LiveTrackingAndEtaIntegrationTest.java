package com.tomatolive.integration;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.tomatolive.dispatch.entity.Offer;
import com.tomatolive.dispatch.enums.OfferStatus;
import com.tomatolive.dispatch.repository.OfferRepository;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.enums.PaymentStatus;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.order.state.OrderStatusChangedEvent;
import com.tomatolive.payment.service.WebhookSignatureVerifier;
import com.tomatolive.tracking.dto.response.EtaEstimate;
import com.tomatolive.tracking.enums.EtaStage;
import com.tomatolive.tracking.service.EtaCalculationService;
import com.tomatolive.tracking.service.TrackingSseRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
				"app.tracking.heartbeat-interval-ms=1000"
		}
)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class LiveTrackingAndEtaIntegrationTest extends AbstractContainerIntegrationTest {

	private static final double BASE_LAT = 28.6139;
	private static final double BASE_LNG = 77.2090;

	@Autowired
	private OrderRepository orderRepository;

	@Autowired
	private OfferRepository offerRepository;

	@Autowired
	private EtaCalculationService etaCalculationService;

	@Autowired
	private TrackingSseRegistry trackingSseRegistry;

	@Autowired
	private ApplicationEventPublisher eventPublisher;

	@Autowired
	private TransactionTemplate transactionTemplate;

	@Autowired
	private ObjectMapper objectMapper;

	private final HttpClient httpClient = HttpClient.newHttpClient();

	@BeforeEach
	void setUp() {
		resetContainerState();
	}

	@AfterEach
	void tearDown() {
		resetContainerState();
	}

	@Test
	void sseEndpointEnforcesAuthorizationStreamsSnapshotLiveUpdatesHeartbeatAndReconnect() throws Exception {
		SeededActors actors = seedActors(1, 1, 2, 2);
		Actor rider = actors.riders().get(0);
		Actor restaurant = actors.restaurants().get(0);
		Actor ownerCustomer = actors.customers().get(0);
		Actor foreignCustomer = actors.customers().get(1);

		long orderId = createOrder(ownerCustomer, restaurant, "idem-track-1", 28.6400, 77.2300);

		// 1. Authorization checks: unauthenticated -> 401, foreign customer -> 403
		assertThat(getStatus("/api/orders/" + orderId + "/track", null)).isEqualTo(401);
		assertThat(getStatus("/api/orders/" + orderId + "/track", foreignCustomer.token())).isEqualTo(403);

		// 2. Owner opens SSE stream -> immediately receives snapshot status + eta
		try (SseClientStream stream = openSseStream(orderId, ownerCustomer.token())) {
			SseFrame snapshotStatus = stream.awaitEvent("status", 5_000);
			assertThat(snapshotStatus.data()).contains("\"order_id\":\"" + orderId + "\"");
			assertThat(snapshotStatus.data()).contains("\"status\":\"PLACED\"");

			SseFrame snapshotEta = stream.awaitEvent("eta", 5_000);
			assertThat(snapshotEta.data()).contains("\"type\":\"eta\"");

			// 3. Verify heartbeat arrives cleanly
			SseFrame heartbeat = stream.awaitEvent("heartbeat", 5_000);
			assertThat(heartbeat.data()).contains("\"type\":\"heartbeat\"");

			// 4. Verify ROLLED-BACK transaction does NOT broadcast any status event!
			transactionTemplate.executeWithoutResult(txStatus -> {
				eventPublisher.publishEvent(new OrderStatusChangedEvent(
						orderId, OrderStatus.DELIVERED, PaymentStatus.PAID, rider.id(), Instant.now()));
				txStatus.setRollbackOnly();
			});
			SseFrame phantom = stream.pollEvent("status", 800);
			assertThat(phantom)
					.as("Rolled-back transaction must NOT broadcast to Redis Pub/Sub or SSE")
					.isNull();

			// 5. Commit payment + ACCEPTED + READY -> live status events stream via Redis Pub/Sub!
			payOrderViaWebhook(orderId, 500L);
			SseFrame paidStatus = stream.awaitEventMatching(
					"status", data -> data.contains("\"payment_status\":\"PAID\""), 5_000);
			assertThat(paidStatus).isNotNull();

			// Position rider far from restaurant first, then dispatch and accept
			Map<String, Object> restCoords = jdbcTemplate.queryForMap(
					"SELECT lat, lng FROM restaurants WHERE id = ?", restaurant.id());
			double restLat = ((Number) restCoords.get("lat")).doubleValue();
			double restLng = ((Number) restCoords.get("lng")).doubleValue();
			pingRider(rider, restLat + 0.025, restLng + 0.025);

			assertThat(post("/api/orders/" + orderId + "/status", restaurant.token(), "{\"status\":\"ACCEPTED\"}")
					.statusCode()).isEqualTo(200);
			assertThat(post("/api/orders/" + orderId + "/status", restaurant.token(), "{\"status\":\"READY\"}")
					.statusCode()).isEqualTo(200);

			SseFrame readyEvent = stream.awaitEventMatching(
					"status", data -> data.contains("\"status\":\"READY\""), 5_000);
			assertThat(readyEvent).isNotNull();

			// Wait for offer & accept as rider
			Offer offer = awaitPendingOffer(orderId, 10_000);
			assertThat(post("/api/riders/" + rider.id() + "/offers/" + offer.getId() + "/accept",
					rider.token(), "{}").statusCode()).isEqualTo(200);

			SseFrame assignedEvent = stream.awaitEventMatching(
					"status", data -> data.contains("\"rider_id\":" + rider.id()), 5_000);
			assertThat(assignedEvent).isNotNull();

			// 6. Rider moves closer to restaurant -> live location + updated ETA stream!
			pingRider(rider, restLat + 0.015, restLng + 0.015);
			SseFrame loc1 = stream.awaitEvent("location", 5_000);
			long etaBeforeMove = extractLong(loc1.data(), "eta_seconds");

			pingRider(rider, restLat + 0.002, restLng + 0.002);
			SseFrame loc2 = stream.awaitEventMatching(
					"location", data -> !data.equals(loc1.data()), 5_000);
			long etaAfterMoveCloserToRest = extractLong(loc2.data(), "eta_seconds");
			assertThat(etaAfterMoveCloserToRest)
					.as("Before pickup, moving closer to restaurant must reduce ETA")
					.isLessThan(etaBeforeMove);

			// 7. Rider picks up order -> after pickup, ETA = rider-to-customer travel time and shrinks as rider approaches drop
			assertThat(post("/api/orders/" + orderId + "/status", rider.token(), "{\"status\":\"PICKED_UP\"}")
					.statusCode()).isEqualTo(200);
			SseFrame pickedUpEvent = stream.awaitEventMatching(
					"status", data -> data.contains("\"status\":\"PICKED_UP\""), 5_000);
			assertThat(pickedUpEvent).isNotNull();

			pingRider(rider, 28.6250, 77.2150);
			SseFrame locPostPickup1 = stream.awaitEventMatching(
					"location", data -> data.contains("28.625"), 5_000);
			long etaPostPickupFar = extractLong(locPostPickup1.data(), "eta_seconds");

			pingRider(rider, 28.6380, 77.2280);
			SseFrame locPostPickup2 = stream.awaitEventMatching(
					"location", data -> data.contains("28.638"), 5_000);
			long etaPostPickupNear = extractLong(locPostPickup2.data(), "eta_seconds");
			assertThat(etaPostPickupNear)
					.as("After pickup, moving closer to customer drop must reduce ETA")
					.isLessThan(etaPostPickupFar);
		}

		// 8. Reconnect gets a fresh snapshot with latest PICKED_UP state + live rider location
		try (SseClientStream reconnected = openSseStream(orderId, ownerCustomer.token())) {
			SseFrame freshStatus = reconnected.awaitEvent("status", 5_000);
			assertThat(freshStatus.data()).contains("\"status\":\"PICKED_UP\"");
			assertThat(freshStatus.data()).contains("\"rider_id\":" + rider.id());

			SseFrame freshLocation = reconnected.awaitEvent("location", 5_000);
			assertThat(freshLocation.data()).contains("28.638");
		}
	}

	@Test
	void etaCalculatorMatchesFormulaBeforeAndAfterPickupAndUpdatesWithLocation() throws Exception {
		SeededActors actors = seedActors(1, 1, 1, 2);
		Actor restaurant = actors.restaurants().get(0);
		Actor customer = actors.customers().get(0);

		Map<String, Object> restCoords = jdbcTemplate.queryForMap(
				"SELECT lat, lng FROM restaurants WHERE id = ?", restaurant.id());
		double restLat = ((Number) restCoords.get("lat")).doubleValue();
		double restLng = ((Number) restCoords.get("lng")).doubleValue();
		double dropLat = restLat + 0.02;
		double dropLng = restLng + 0.02;

		long orderId = createOrder(customer, restaurant, "idem-eta-formula", dropLat, dropLng);
		Order order = orderRepository.findById(orderId).orElseThrow();

		long expectedRestToCust = etaCalculationService.estimateTravelSeconds(restLat, restLng, dropLat, dropLng);

		// PLACED (before pickup, no rider): max(defaultPrep=900, 0) + restToCust
		EtaEstimate placedEta = etaCalculationService.calculateEtaWithRiderCoords(order, null, null);
		assertThat(placedEta.stage()).isEqualTo(EtaStage.BEFORE_PICKUP);
		assertThat(placedEta.remainingPrepSeconds()).isEqualTo(900L);
		assertThat(placedEta.etaSeconds()).isEqualTo(900L + expectedRestToCust);

		// READY (remainingPrep = 0): max(0, riderToRest) + restToCust
		order.setStatus(OrderStatus.READY);
		double riderLat = restLat - 0.015;
		double riderLng = restLng - 0.015;
		long expectedRiderToRest = etaCalculationService.estimateTravelSeconds(riderLat, riderLng, restLat, restLng);
		EtaEstimate readyEta = etaCalculationService.calculateEtaWithRiderCoords(order, riderLat, riderLng);
		assertThat(readyEta.stage()).isEqualTo(EtaStage.BEFORE_PICKUP);
		assertThat(readyEta.remainingPrepSeconds()).isZero();
		assertThat(readyEta.etaSeconds()).isEqualTo(expectedRiderToRest + expectedRestToCust);

		// PICKED_UP (after pickup): riderToCust only
		order.setStatus(OrderStatus.PICKED_UP);
		double midLat = restLat + 0.01;
		double midLng = restLng + 0.01;
		long expectedRiderToCust = etaCalculationService.estimateTravelSeconds(midLat, midLng, dropLat, dropLng);
		EtaEstimate pickedUpEta = etaCalculationService.calculateEtaWithRiderCoords(order, midLat, midLng);
		assertThat(pickedUpEta.stage()).isEqualTo(EtaStage.AFTER_PICKUP);
		assertThat(pickedUpEta.etaSeconds()).isEqualTo(expectedRiderToCust);

		// DELIVERED -> 0
		order.setStatus(OrderStatus.DELIVERED);
		EtaEstimate deliveredEta = etaCalculationService.calculateEtaWithRiderCoords(order, dropLat, dropLng);
		assertThat(deliveredEta.stage()).isEqualTo(EtaStage.COMPLETED);
		assertThat(deliveredEta.etaSeconds()).isZero();
	}

	// =========================================================================
	// Helpers
	// =========================================================================

	private SseClientStream openSseStream(long orderId, String bearerToken) throws Exception {
		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create(baseUrl() + "/api/orders/" + orderId + "/track"))
				.header("Authorization", "Bearer " + bearerToken)
				.header("Accept", "text/event-stream")
				.GET()
				.build();
		HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.headers().firstValue("Content-Type").orElse("")).contains("text/event-stream");
		return new SseClientStream(response.body());
	}

	private int getStatus(String path, String bearerToken) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder()
				.uri(URI.create(baseUrl() + path))
				.GET();
		if (bearerToken != null) {
			builder.header("Authorization", "Bearer " + bearerToken);
		}
		return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
	}

	private long extractLong(String json, String field) {
		Map<?, ?> map = objectMapper.readValue(json, Map.class);
		return ((Number) map.get(field)).longValue();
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

	private void pingRider(Actor rider, double lat, double lng) throws Exception {
		HttpResponse<String> res = post(
				"/api/riders/" + rider.id() + "/location",
				rider.token(),
				"{\"lat\":" + lat + ",\"lng\":" + lng + "}"
		);
		assertThat(res.statusCode()).isEqualTo(200);
	}

	private long createOrder(Actor customer, Actor restaurant, String idemKey, double dropLat, double dropLng) throws Exception {
		String body = """
				{
				  "restaurant_id": %d,
				  "drop": {"lat": %s, "lng": %s},
				  "items": [{"name": "Dosa", "qty": 2, "price": 250}]
				}
				""".formatted(restaurant.id(), dropLat, dropLng);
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

	private void payOrderViaWebhook(long orderId, long amount) throws Exception {
		String eventId = "evt_track_" + orderId + "_" + UUID.randomUUID();
		String body = """
				{
				  "id": "%s",
				  "type": "payment.succeeded",
				  "data": { "order_id": %d, "amount": %d }
				}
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

	private Offer awaitPendingOffer(long orderId, long timeoutMs) throws Exception {
		long deadline = System.currentTimeMillis() + timeoutMs;
		while (System.currentTimeMillis() < deadline) {
			var found = offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId).stream()
					.filter(o -> o.getStatus() == OfferStatus.PENDING)
					.findFirst();
			if (found.isPresent()) {
				return found.get();
			}
			Thread.sleep(100L);
		}
		throw new AssertionError("No pending offer arrived for order " + orderId);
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

	private record SseFrame(String event, String data) {
	}

	private static final class SseClientStream implements AutoCloseable {
		private final InputStream inputStream;
		private final ExecutorService readerExecutor = Executors.newSingleThreadExecutor();
		private final BlockingQueue<SseFrame> frames = new LinkedBlockingQueue<>();

		SseClientStream(InputStream inputStream) {
			this.inputStream = inputStream;
			readerExecutor.submit(() -> {
				try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
					String eventName = "message";
					StringBuilder data = new StringBuilder();
					String line;
					while ((line = reader.readLine()) != null) {
						if (line.isEmpty()) {
							if (!data.isEmpty()) {
								frames.offer(new SseFrame(eventName, data.toString().trim()));
								eventName = "message";
								data.setLength(0);
							}
						} else if (line.startsWith("event:")) {
							eventName = line.substring("event:".length()).trim();
						} else if (line.startsWith("data:")) {
							if (!data.isEmpty()) {
								data.append('\n');
							}
							data.append(line.substring("data:".length()).trim());
						}
					}
				} catch (Exception ignored) {
					// Stream closed cleanly on close()
				}
			});
		}

		SseFrame awaitEvent(String expectedEvent, long timeoutMs) throws Exception {
			return awaitEventMatching(expectedEvent, ignored -> true, timeoutMs);
		}

		SseFrame awaitEventMatching(
				String expectedEvent,
				java.util.function.Predicate<String> predicate,
				long timeoutMs
		) throws Exception {
			long deadline = System.currentTimeMillis() + timeoutMs;
			while (System.currentTimeMillis() < deadline) {
				long remaining = Math.max(1L, deadline - System.currentTimeMillis());
				SseFrame frame = frames.poll(remaining, TimeUnit.MILLISECONDS);
				if (frame != null && expectedEvent.equals(frame.event()) && predicate.test(frame.data())) {
					return frame;
				}
			}
			throw new AssertionError("Timed out waiting for SSE event=" + expectedEvent);
		}

		SseFrame pollEvent(String expectedEvent, long waitMs) throws Exception {
			long deadline = System.currentTimeMillis() + waitMs;
			while (System.currentTimeMillis() < deadline) {
				long remaining = Math.max(1L, deadline - System.currentTimeMillis());
				SseFrame frame = frames.poll(remaining, TimeUnit.MILLISECONDS);
				if (frame != null && expectedEvent.equals(frame.event())) {
					return frame;
				}
			}
			return null;
		}

		@Override
		public void close() throws Exception {
			inputStream.close();
			readerExecutor.shutdownNow();
			readerExecutor.awaitTermination(3, TimeUnit.SECONDS);
		}
	}

	private record Actor(Long id, String token) {
	}

	private record SeededActors(List<Actor> riders, List<Actor> restaurants, List<Actor> customers) {
	}

}
