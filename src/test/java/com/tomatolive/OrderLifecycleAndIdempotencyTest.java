package com.tomatolive;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.tomatolive.auth.security.JwtService;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;
import com.tomatolive.order.repository.IdempotencyKeyRepository;
import com.tomatolive.order.repository.OrderEventRepository;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.restaurant.entity.Restaurant;
import com.tomatolive.restaurant.repository.RestaurantRepository;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OrderLifecycleAndIdempotencyTest {

	private static final Pattern ID_PATTERN = Pattern.compile("\"id\":(\\d+)");

	@LocalServerPort
	private int port;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private RestaurantRepository restaurantRepository;

	@Autowired
	private RiderRepository riderRepository;

	@Autowired
	private OrderRepository orderRepository;

	@Autowired
	private OrderEventRepository orderEventRepository;

	@Autowired
	private IdempotencyKeyRepository idempotencyKeyRepository;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private JwtService jwtService;

	private final HttpClient httpClient = HttpClient.newHttpClient();
	private final List<Long> createdOrderIds = new ArrayList<>();
	private final List<Long> createdUserIds = new ArrayList<>();

	@AfterEach
	void tearDown() {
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
	void missingIdempotencyKeyReturns400() throws Exception {
		User customer = createUser(UserRole.CUSTOMER);
		User restaurantUser = createRestaurant();
		String payload = orderPayload(restaurantUser.getId(), "Paneer Roll", 2, 150);

		HttpResponse<String> response = send("POST", "/api/orders", jwtService.generateToken(customer), null, payload);
		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(response.body()).contains("\"code\":\"VALIDATION_ERROR\"");
	}

	@Test
	void parallelDuplicateIdempotencyKeyCreatesSingleOrderAndConflictPayloadReturns409() throws Exception {
		User customer = createUser(UserRole.CUSTOMER);
		User restaurantUser = createRestaurant();
		String token = jwtService.generateToken(customer);
		String idemKey = "idem-" + UUID.randomUUID();
		String payload = orderPayload(restaurantUser.getId(), "Veg Biryani", 2, 250);

		int threads = 10;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch startGate = new CountDownLatch(1);
		List<Callable<HttpResponse<String>>> tasks = new ArrayList<>();
		for (int i = 0; i < threads; i++) {
			tasks.add(() -> {
				startGate.await();
				return send("POST", "/api/orders", token, idemKey, payload);
			});
		}
		List<Future<HttpResponse<String>>> futures = new ArrayList<>();
		for (Callable<HttpResponse<String>> task : tasks) {
			futures.add(pool.submit(task));
		}
		startGate.countDown();

		Set<Long> returnedIds = new java.util.HashSet<>();
		for (Future<HttpResponse<String>> future : futures) {
			HttpResponse<String> res = future.get();
			assertThat(res.statusCode()).isIn(200, 201);
			assertThat(res.body()).contains("\"status\":\"PLACED\"");
			assertThat(res.body()).contains("\"total\":500");
			returnedIds.add(extractOrderId(res.body()));
		}
		pool.shutdown();

		assertThat(returnedIds).hasSize(1);
		Long orderId = returnedIds.iterator().next();
		createdOrderIds.add(orderId);

		// Different payload with the SAME Idempotency-Key must return 409 CONFLICT
		String differentPayload = orderPayload(restaurantUser.getId(), "Veg Biryani", 3, 250);
		HttpResponse<String> conflictRes = send("POST", "/api/orders", token, idemKey, differentPayload);
		assertThat(conflictRes.statusCode()).isEqualTo(409);
		assertThat(conflictRes.body()).contains("\"code\":\"IDEMPOTENCY_KEY_CONFLICT\"");
	}

	@Test
	void stateMachineEnforcesTransitionsRolesPaymentAndActiveSlotRelease() throws Exception {
		User customer = createUser(UserRole.CUSTOMER);
		User otherCustomer = createUser(UserRole.CUSTOMER);
		User restaurantUser = createRestaurant();
		User riderUser = createRider(2);
		User otherRiderUser = createRider(2);
		User admin = createUser(UserRole.ADMIN);

		String customerToken = jwtService.generateToken(customer);
		String otherCustomerToken = jwtService.generateToken(otherCustomer);
		String restaurantToken = jwtService.generateToken(restaurantUser);
		String riderToken = jwtService.generateToken(riderUser);
		String otherRiderToken = jwtService.generateToken(otherRiderUser);
		String adminToken = jwtService.generateToken(admin);

		HttpResponse<String> created = send(
				"POST",
				"/api/orders",
				customerToken,
				"idem-" + UUID.randomUUID(),
				orderPayload(restaurantUser.getId(), "Masala Dosa", 2, 120)
		);
		assertThat(created.statusCode()).isEqualTo(201);
		Long orderId = extractOrderId(created.body());
		createdOrderIds.add(orderId);

		// Foreign customer cannot read order -> 403
		assertThat(send("GET", "/api/orders/" + orderId, otherCustomerToken, null, null).statusCode()).isEqualTo(403);
		// Owner, restaurant, admin can read order -> 200
		assertThat(send("GET", "/api/orders/" + orderId, customerToken, null, null).statusCode()).isEqualTo(200);
		assertThat(send("GET", "/api/orders/" + orderId, restaurantToken, null, null).statusCode()).isEqualTo(200);
		assertThat(send("GET", "/api/orders/" + orderId, adminToken, null, null).statusCode()).isEqualTo(200);

		// PLACED -> ACCEPTED before PAID must return 409
		HttpResponse<String> unpaidAccept = send("POST", "/api/orders/" + orderId + "/status", restaurantToken, null, "{\"status\":\"ACCEPTED\"}");
		assertThat(unpaidAccept.statusCode()).isEqualTo(409);
		assertThat(unpaidAccept.body()).contains("\"code\":\"PAYMENT_REQUIRED\"");

		// Illegal jump PLACED -> READY must return 409
		HttpResponse<String> illegalJump = send("POST", "/api/orders/" + orderId + "/status", restaurantToken, null, "{\"status\":\"READY\"}");
		assertThat(illegalJump.statusCode()).isEqualTo(409);
		assertThat(illegalJump.body()).contains("\"code\":\"INVALID_STATE_TRANSITION\"");

		// Mark PAID (simulating M4 payment before acceptance)
		Order order = orderRepository.findById(orderId).orElseThrow();
		order.setPaymentStatus(PaymentStatus.PAID);
		orderRepository.save(order);

		// Customer cannot accept order -> 403
		assertThat(send("POST", "/api/orders/" + orderId + "/status", customerToken, null, "{\"status\":\"ACCEPTED\"}").statusCode()).isEqualTo(403);

		// Restaurant PLACED -> ACCEPTED -> 200
		HttpResponse<String> accepted = send("POST", "/api/orders/" + orderId + "/status", restaurantToken, null, "{\"status\":\"ACCEPTED\"}");
		assertThat(accepted.statusCode()).isEqualTo(200);
		assertThat(accepted.body()).contains("\"status\":\"ACCEPTED\"");

		// Customer cannot cancel ACCEPTED order -> 403
		assertThat(send("POST", "/api/orders/" + orderId + "/status", customerToken, null, "{\"status\":\"CANCELLED\"}").statusCode()).isEqualTo(403);

		// Restaurant ACCEPTED -> READY -> 200
		HttpResponse<String> ready = send("POST", "/api/orders/" + orderId + "/status", restaurantToken, null, "{\"status\":\"READY\"}");
		assertThat(ready.statusCode()).isEqualTo(200);
		assertThat(ready.body()).contains("\"status\":\"READY\"");

		// READY -> PICKED_UP before rider assigned -> 409
		assertThat(send("POST", "/api/orders/" + orderId + "/status", riderToken, null, "{\"status\":\"PICKED_UP\"}").statusCode()).isEqualTo(409);

		// Assign rider (simulating M6 offer accept: rider_id set & active_count = 1)
		Order readyOrder = orderRepository.findById(orderId).orElseThrow();
		readyOrder.setRiderId(riderUser.getId());
		orderRepository.save(readyOrder);
		Rider rider = riderRepository.findById(riderUser.getId()).orElseThrow();
		rider.setActiveCount(1);
		riderRepository.save(rider);

		// Wrong rider cannot pick up -> 403
		assertThat(send("POST", "/api/orders/" + orderId + "/status", otherRiderToken, null, "{\"status\":\"PICKED_UP\"}").statusCode()).isEqualTo(403);

		// Assigned rider READY -> PICKED_UP -> 200
		HttpResponse<String> pickedUp = send("POST", "/api/orders/" + orderId + "/status", riderToken, null, "{\"status\":\"PICKED_UP\"}");
		assertThat(pickedUp.statusCode()).isEqualTo(200);
		assertThat(pickedUp.body()).contains("\"status\":\"PICKED_UP\"");

		// Cannot cancel PICKED_UP order -> 409
		assertThat(send("POST", "/api/orders/" + orderId + "/status", adminToken, null, "{\"status\":\"CANCELLED\"}").statusCode()).isEqualTo(409);

		// Assigned rider PICKED_UP -> DELIVERED -> 200 and releases rider active slot!
		HttpResponse<String> delivered = send("POST", "/api/orders/" + orderId + "/status", riderToken, null, "{\"status\":\"DELIVERED\"}");
		assertThat(delivered.statusCode()).isEqualTo(200);
		assertThat(delivered.body()).contains("\"status\":\"DELIVERED\"");

		Rider updatedRider = riderRepository.findById(riderUser.getId()).orElseThrow();
		assertThat(updatedRider.getActiveCount()).isZero();

		// DELIVERED -> CANCELLED must return 409
		assertThat(send("POST", "/api/orders/" + orderId + "/status", adminToken, null, "{\"status\":\"CANCELLED\"}").statusCode()).isEqualTo(409);

		// Verify event timeline recorded all state changes
		List<String> eventTypes = orderEventRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId).stream()
				.map(e -> e.getType())
				.collect(Collectors.toList());
		assertThat(eventTypes).containsExactly(
				"ORDER_PLACED",
				"ORDER_ACCEPTED",
				"ORDER_READY",
				"ORDER_PICKED_UP",
				"ORDER_DELIVERED"
		);
	}

	@Test
	void cancellingPaidPlacedOrderSetsRefundPending() throws Exception {
		User customer = createUser(UserRole.CUSTOMER);
		User restaurantUser = createRestaurant();
		String customerToken = jwtService.generateToken(customer);

		HttpResponse<String> created = send(
				"POST",
				"/api/orders",
				customerToken,
				"idem-" + UUID.randomUUID(),
				orderPayload(restaurantUser.getId(), "Idli", 1, 100)
		);
		Long orderId = extractOrderId(created.body());
		createdOrderIds.add(orderId);

		Order order = orderRepository.findById(orderId).orElseThrow();
		order.setPaymentStatus(PaymentStatus.PAID);
		orderRepository.save(order);

		HttpResponse<String> cancelled = send(
				"POST",
				"/api/orders/" + orderId + "/status",
				customerToken,
				null,
				"{\"status\":\"CANCELLED\",\"reason\":\"changed mind\"}"
		);
		assertThat(cancelled.statusCode()).isEqualTo(200);
		assertThat(cancelled.body()).contains("\"status\":\"CANCELLED\"");
		assertThat(cancelled.body()).contains("\"payment_status\":\"REFUND_PENDING\"");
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

	private User createRestaurant() {
		User user = createUser(UserRole.RESTAURANT);
		restaurantRepository.save(new Restaurant(
				user.getId(),
				"Test Kitchen",
				new BigDecimal("28.613900"),
				new BigDecimal("77.209000")
		));
		return user;
	}

	private User createRider(int capacity) {
		User user = createUser(UserRole.RIDER);
		riderRepository.save(new Rider(user.getId(), capacity));
		return user;
	}

	private static String orderPayload(Long restaurantId, String itemName, int qty, long price) {
		return """
				{
				  "restaurant_id": %d,
				  "items": [{"name": "%s", "qty": %d, "price": %d}],
				  "drop": {"lat": 28.620000, "lng": 77.215000}
				}
				""".formatted(restaurantId, itemName, qty, price);
	}

	private static Long extractOrderId(String body) {
		Matcher m = ID_PATTERN.matcher(body);
		assertThat(m.find()).as("Order id missing in response: " + body).isTrue();
		return Long.parseLong(m.group(1));
	}

	private HttpResponse<String> send(String method, String path, String bearerToken, String idemKey, String jsonBody)
			throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + port + path));
		if (bearerToken != null) {
			builder.header("Authorization", "Bearer " + bearerToken);
		}
		if (idemKey != null) {
			builder.header("Idempotency-Key", idemKey);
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
