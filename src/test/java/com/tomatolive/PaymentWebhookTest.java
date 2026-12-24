package com.tomatolive;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.tomatolive.auth.security.JwtService;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;
import com.tomatolive.order.repository.OrderEventRepository;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.payment.repository.PaymentEventRepository;
import com.tomatolive.payment.service.WebhookSignatureVerifier;
import com.tomatolive.restaurant.entity.Restaurant;
import com.tomatolive.restaurant.repository.RestaurantRepository;
import com.tomatolive.user.entity.User;
import com.tomatolive.user.entity.UserRole;
import com.tomatolive.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = "app.payment.webhook-secret=test_private_hmac_secret_for_m4_verification"
)
class PaymentWebhookTest {

	private static final String TEST_SECRET = "test_private_hmac_secret_for_m4_verification";

	@LocalServerPort
	private int port;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private RestaurantRepository restaurantRepository;

	@Autowired
	private OrderRepository orderRepository;

	@Autowired
	private OrderEventRepository orderEventRepository;

	@Autowired
	private PaymentEventRepository paymentEventRepository;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private JwtService jwtService;

	private final HttpClient httpClient = HttpClient.newHttpClient();
	private final List<String> createdEventIds = new ArrayList<>();
	private final List<Long> createdOrderIds = new ArrayList<>();
	private final List<Long> createdUserIds = new ArrayList<>();

	@AfterEach
	void tearDown() {
		if (!createdEventIds.isEmpty()) {
			paymentEventRepository.deleteAllById(createdEventIds);
			createdEventIds.clear();
		}
		if (!createdOrderIds.isEmpty()) {
			orderRepository.deleteAllById(createdOrderIds);
			createdOrderIds.clear();
		}
		if (!createdUserIds.isEmpty()) {
			userRepository.deleteAllById(createdUserIds);
			createdUserIds.clear();
		}
	}

	@Test
	void rejectsInvalidModifiedWrongSecretAndStaleSignatures() throws Exception {
		Order order = createOrder(500L);
		String eventId = "evt_" + UUID.randomUUID();
		String body = webhookJson(eventId, order.getId(), 500L);
		long now = Instant.now().getEpochSecond();

		// Missing X-Signature -> 401
		assertThat(sendWebhook(null, body).statusCode()).isEqualTo(401);

		// Wrong secret -> 401
		String wrongSecretSig = sign("wrong_secret", now, body);
		assertThat(sendWebhook(wrongSecretSig, body).statusCode()).isEqualTo(401);

		// Modified body after signing (even a single extra space alters raw bytes!) -> 401
		String validSig = sign(TEST_SECRET, now, body);
		assertThat(sendWebhook(validSig, body + " ").statusCode()).isEqualTo(401);

		// Stale timestamp (> 5 minutes old = 360s ago) -> 401
		String staleSig = sign(TEST_SECRET, now - 360, body);
		HttpResponse<String> staleRes = sendWebhook(staleSig, body);
		assertThat(staleRes.statusCode()).isEqualTo(401);
		assertThat(staleRes.body()).contains("\"code\":\"STALE_WEBHOOK_TIMESTAMP\"");

		// Order remains PENDING and no payment_events recorded
		assertThat(orderRepository.findById(order.getId()).orElseThrow().getPaymentStatus())
				.isEqualTo(PaymentStatus.PENDING);
		assertThat(paymentEventRepository.existsById(eventId)).isFalse();
	}

	@Test
	void amountMismatchRollsBackSoEventIdIsNotMarkedProcessedAndValidWebhookSucceeds() throws Exception {
		User restaurantUser = createRestaurant();
		Order order = createOrderForRestaurant(restaurantUser.getId(), 500L);
		String eventId = "evt_" + UUID.randomUUID();
		long now = Instant.now().getEpochSecond();

		// Mismatched amount (499 != 500) -> 409 and rollback
		String wrongAmountBody = webhookJson(eventId, order.getId(), 499L);
		HttpResponse<String> mismatchRes = sendWebhook(sign(TEST_SECRET, now, wrongAmountBody), wrongAmountBody);
		assertThat(mismatchRes.statusCode()).isEqualTo(409);
		assertThat(mismatchRes.body()).contains("\"code\":\"PAYMENT_AMOUNT_MISMATCH\"");
		assertThat(paymentEventRepository.existsById(eventId)).isFalse();
		assertThat(orderRepository.findById(order.getId()).orElseThrow().getPaymentStatus())
				.isEqualTo(PaymentStatus.PENDING);

		// Re-sending the SAME eventId with exact matching amount succeeds!
		String correctBody = webhookJson(eventId, order.getId(), 500L);
		HttpResponse<String> okRes = sendWebhook(sign(TEST_SECRET, now, correctBody), correctBody);
		assertThat(okRes.statusCode()).isEqualTo(200);
		createdEventIds.add(eventId);

		Order updated = orderRepository.findById(order.getId()).orElseThrow();
		assertThat(updated.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
		// Restaurant acceptance must remain a separate transition
		assertThat(updated.getStatus()).isEqualTo(OrderStatus.PLACED);

		// Now restaurant can accept the paid order via M3 endpoint
		HttpRequest acceptReq = HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + port + "/api/orders/" + order.getId() + "/status"))
				.header("Authorization", "Bearer " + jwtService.generateToken(restaurantUser))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString("{\"status\":\"ACCEPTED\"}"))
				.build();
		HttpResponse<String> acceptRes = httpClient.send(acceptReq, HttpResponse.BodyHandlers.ofString());
		assertThat(acceptRes.statusCode()).isEqualTo(200);
		assertThat(acceptRes.body()).contains("\"status\":\"ACCEPTED\"");
	}

	@Test
	void cancelledOrderPaymentSetsRefundPending() throws Exception {
		Order order = createOrder(750L);
		order.setStatus(OrderStatus.CANCELLED);
		orderRepository.save(order);

		String eventId = "evt_" + UUID.randomUUID();
		String body = webhookJson(eventId, order.getId(), 750L);
		long now = Instant.now().getEpochSecond();

		HttpResponse<String> res = sendWebhook(sign(TEST_SECRET, now, body), body);
		assertThat(res.statusCode()).isEqualTo(200);
		createdEventIds.add(eventId);

		Order updated = orderRepository.findById(order.getId()).orElseThrow();
		assertThat(updated.getStatus()).isEqualTo(OrderStatus.CANCELLED);
		assertThat(updated.getPaymentStatus()).isEqualTo(PaymentStatus.REFUND_PENDING);
	}

	@Test
	void sameWebhookRepeated10TimesInParallelCausesSinglePaymentEffect() throws Exception {
		Order order = createOrder(600L);
		String eventId = "evt_" + UUID.randomUUID();
		String body = webhookJson(eventId, order.getId(), 600L);
		long now = Instant.now().getEpochSecond();
		String sig = sign(TEST_SECRET, now, body);

		int threads = 10;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch startGate = new CountDownLatch(1);
		List<Callable<HttpResponse<String>>> tasks = new ArrayList<>();
		for (int i = 0; i < threads; i++) {
			tasks.add(() -> {
				startGate.await();
				return sendWebhook(sig, body);
			});
		}
		List<Future<HttpResponse<String>>> futures = new ArrayList<>();
		for (Callable<HttpResponse<String>> task : tasks) {
			futures.add(pool.submit(task));
		}
		startGate.countDown();

		for (Future<HttpResponse<String>> future : futures) {
			HttpResponse<String> res = future.get();
			assertThat(res.statusCode()).isEqualTo(200);
		}
		pool.shutdown();
		createdEventIds.add(eventId);

		assertThat(paymentEventRepository.findByOrderId(order.getId())).hasSize(1);
		long paymentSucceededEvents = orderEventRepository.findByOrderIdOrderByCreatedAtAscIdAsc(order.getId())
				.stream()
				.filter(e -> "PAYMENT_SUCCEEDED".equals(e.getType()))
				.count();
		assertThat(paymentSucceededEvents).isEqualTo(1);
		assertThat(orderRepository.findById(order.getId()).orElseThrow().getPaymentStatus())
				.isEqualTo(PaymentStatus.PAID);
	}

	private Order createOrder(long total) {
		User restaurantUser = createRestaurant();
		return createOrderForRestaurant(restaurantUser.getId(), total);
	}

	private Order createOrderForRestaurant(Long restaurantId, long total) {
		User customer = createUser(UserRole.CUSTOMER);
		Order order = orderRepository.save(new Order(
				customer.getId(),
				restaurantId,
				total,
				new BigDecimal("28.620000"),
				new BigDecimal("77.215000"),
				Instant.now()
		));
		createdOrderIds.add(order.getId());
		return order;
	}

	private User createRestaurant() {
		User user = createUser(UserRole.RESTAURANT);
		restaurantRepository.save(new Restaurant(
				user.getId(),
				"Webhook Test Kitchen",
				new BigDecimal("28.613900"),
				new BigDecimal("77.209000")
		));
		return user;
	}

	private User createUser(UserRole role) {
		User user = userRepository.save(new User(
				"Test " + role.name(),
				role.name().toLowerCase() + "-" + UUID.randomUUID() + "@tomatolive.test",
				passwordEncoder.encode("StrongPass123!"),
				null,
				role
		));
		createdUserIds.add(user.getId());
		return user;
	}

	private static String webhookJson(String eventId, Long orderId, long amount) {
		return "{\"id\":\"" + eventId + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":" + orderId + ",\"amount\":" + amount + "}}";
	}

	private static String sign(String secret, long timestampSeconds, String rawBody) {
		String hex = WebhookSignatureVerifier.computeSignatureHex(
				secret,
				timestampSeconds,
				rawBody.getBytes(StandardCharsets.UTF_8)
		);
		return "t=" + timestampSeconds + ",v1=" + hex;
	}

	private HttpResponse<String> sendWebhook(String signatureHeader, String rawBody) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + port + "/api/payments/webhook"))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(rawBody));
		if (signatureHeader != null) {
			builder.header("X-Signature", signatureHeader);
		}
		return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
	}

}
