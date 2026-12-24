package com.tomatolive;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.tomatolive.auth.security.JwtService;
import com.tomatolive.common.outbox.OutboxEventRepository;
import com.tomatolive.config.RabbitMqConfig;
import com.tomatolive.dispatch.entity.Offer;
import com.tomatolive.dispatch.enums.OfferStatus;
import com.tomatolive.dispatch.repository.OfferRepository;
import com.tomatolive.dispatch.scheduler.DispatchSafetySweeper;
import com.tomatolive.dispatch.service.DispatchService;
import com.tomatolive.dispatch.service.OfferAcceptService;
import com.tomatolive.dispatch.service.OfferExpiryService;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.enums.PaymentStatus;
import com.tomatolive.order.repository.OrderEventRepository;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.restaurant.entity.Restaurant;
import com.tomatolive.restaurant.repository.RestaurantRepository;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderLocationService;
import com.tomatolive.user.entity.User;
import com.tomatolive.user.enums.UserRole;
import com.tomatolive.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
				"spring.rabbitmq.listener.simple.auto-startup=true",
				"app.dispatch.offer-ttl-ms=2000",
				"app.dispatch.retry-delay-ms=1000",
				"app.outbox.poll-interval-ms=200",
				"app.dispatch.sweeper-interval-ms=60000"
		}
)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AsyncDispatchAndOffersTest {

	@LocalServerPort
	private int port;

	@Autowired
	private RabbitAdmin rabbitAdmin;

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
	private OfferRepository offerRepository;

	@Autowired
	private OutboxEventRepository outboxEventRepository;

	@Autowired
	private RiderLocationService riderLocationService;

	@Autowired
	private DispatchService dispatchService;

	@Autowired
	private OfferAcceptService offerAcceptService;

	@Autowired
	private OfferExpiryService offerExpiryService;

	@Autowired
	private DispatchSafetySweeper safetySweeper;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private JwtService jwtService;

	private final HttpClient httpClient = HttpClient.newHttpClient();
	private final List<Long> createdOrderIds = new ArrayList<>();
	private final List<Long> createdUserIds = new ArrayList<>();
	private final List<Long> createdRiderIds = new ArrayList<>();

	@BeforeEach
	void purgeQueuesBeforeTest() {
		rabbitAdmin.purgeQueue(RabbitMqConfig.QUEUE_DISPATCH, false);
		rabbitAdmin.purgeQueue(RabbitMqConfig.QUEUE_DISPATCH_RETRY, false);
		rabbitAdmin.purgeQueue(RabbitMqConfig.QUEUE_OFFER_TIMER, false);
		rabbitAdmin.purgeQueue(RabbitMqConfig.QUEUE_OFFER_EXPIRED, false);
	}

	@AfterEach
	void tearDown() {
		for (Long riderId : createdRiderIds) {
			riderLocationService.removeRider(riderId);
		}
		createdRiderIds.clear();

		for (Long orderId : createdOrderIds) {
			offerRepository.deleteAll(offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId));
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
	void rabbitMqDurableTopologyQueuesExist() {
		assertThat(rabbitAdmin.getQueueInfo(RabbitMqConfig.QUEUE_DISPATCH)).isNotNull();
		assertThat(rabbitAdmin.getQueueInfo(RabbitMqConfig.QUEUE_DISPATCH_RETRY)).isNotNull();
		assertThat(rabbitAdmin.getQueueInfo(RabbitMqConfig.QUEUE_OFFER_TIMER)).isNotNull();
		assertThat(rabbitAdmin.getQueueInfo(RabbitMqConfig.QUEUE_OFFER_EXPIRED)).isNotNull();
		assertThat(rabbitAdmin.getQueueInfo(RabbitMqConfig.QUEUE_DLQ)).isNotNull();
	}

	@Test
	void readyOrderDispatchesAsynchronouslyViaOutboxAndRiderAcceptsAtomically() throws Exception {
		// Use an isolated coordinate region so other tests/riders never interfere
		double restLat = 12.971600;
		double restLng = 77.594600;

		User restaurant = createRestaurant(restLat, restLng);
		User customer = createUser(UserRole.CUSTOMER);
		User riderNear = createRider(2);
		User riderFar = createRider(2);

		// Ping both riders: riderNear is ~100m away, riderFar is ~2km away
		riderLocationService.updateLocation(riderNear.getId(), 12.9720, 77.5950);
		riderLocationService.updateLocation(riderFar.getId(), 12.9900, 77.5950);

		Order order = createPaidAcceptedOrder(customer.getId(), restaurant.getId(), 400L);

		// Restaurant marks ACCEPTED -> READY via HTTP API (writes dispatch outbox in same tx)
		HttpResponse<String> readyRes = sendPost(
				"/api/orders/" + order.getId() + "/status",
				jwtService.generateToken(restaurant),
				"{\"status\":\"READY\"}"
		);
		assertThat(readyRes.statusCode()).isEqualTo(200);

		// Wait asynchronously for outbox relay -> RabbitMQ dispatch -> offer creation for nearest rider
		Offer pendingOffer = awaitCondition(() ->
				offerRepository.findFirstByOrderIdAndStatus(order.getId(), OfferStatus.PENDING).orElse(null), 8_000L);
		assertThat(pendingOffer).isNotNull();
		assertThat(pendingOffer.getRiderId()).isEqualTo(riderNear.getId());

		Rider reservedRider = riderRepository.findById(riderNear.getId()).orElseThrow();
		assertThat(reservedRider.getReservedCount()).isEqualTo(1);
		assertThat(reservedRider.getActiveCount()).isZero();

		// Duplicate dispatch call is harmless and does not create a second pending offer
		dispatchService.dispatchOrder(order.getId());
		assertThat(offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(order.getId())).hasSize(1);

		// DB unique pending_order_id invariant rejects inserting a second PENDING offer directly
		Offer illegalSecondPending = new Offer(order.getId(), riderFar.getId(), Instant.now().plusSeconds(30), Instant.now());
		assertThatThrownBy(() -> offerRepository.saveAndFlush(illegalSecondPending))
				.isInstanceOf(DataIntegrityViolationException.class);

		// Nearest rider fetches active offers via GET /api/riders/{id}/offers
		String nearToken = jwtService.generateToken(riderNear);
		HttpResponse<String> offersRes = sendGet("/api/riders/" + riderNear.getId() + "/offers", nearToken);
		assertThat(offersRes.statusCode()).isEqualTo(200);
		assertThat(offersRes.body()).contains("\"id\":" + pendingOffer.getId());

		// Wrong rider cannot accept -> 403
		HttpResponse<String> wrongAccept = sendPost(
				"/api/riders/" + riderFar.getId() + "/offers/" + pendingOffer.getId() + "/accept",
				jwtService.generateToken(riderFar),
				""
		);
		assertThat(wrongAccept.statusCode()).isEqualTo(403);

		// Nearest rider accepts atomically via POST /api/riders/{id}/offers/{offerId}/accept
		HttpResponse<String> acceptRes = sendPost(
				"/api/riders/" + riderNear.getId() + "/offers/" + pendingOffer.getId() + "/accept",
				nearToken,
				""
		);
		assertThat(acceptRes.statusCode()).isEqualTo(200);
		assertThat(acceptRes.body()).contains("\"status\":\"ACCEPTED\"");

		// Idempotent repeat accept by same rider returns 200
		HttpResponse<String> repeatAccept = sendPost(
				"/api/riders/" + riderNear.getId() + "/offers/" + pendingOffer.getId() + "/accept",
				nearToken,
				""
		);
		assertThat(repeatAccept.statusCode()).isEqualTo(200);

		Order assignedOrder = orderRepository.findById(order.getId()).orElseThrow();
		assertThat(assignedOrder.getRiderId()).isEqualTo(riderNear.getId());

		Rider activeRider = riderRepository.findById(riderNear.getId()).orElseThrow();
		assertThat(activeRider.getReservedCount()).isZero();
		assertThat(activeRider.getActiveCount()).isEqualTo(1);
	}

	@Test
	void offerExpiryReleasesReservationRequeuesToNextRiderAndLateAcceptReturns409() throws Exception {
		// Isolated region (Pune)
		double restLat = 18.520400;
		double restLng = 73.856700;

		User restaurant = createRestaurant(restLat, restLng);
		User customer = createUser(UserRole.CUSTOMER);
		User rider1 = createRider(2);
		User rider2 = createRider(2);

		// rider1 closer, rider2 slightly farther
		riderLocationService.updateLocation(rider1.getId(), 18.5208, 73.8570);
		riderLocationService.updateLocation(rider2.getId(), 18.5300, 73.8570);

		Order order = createPaidAcceptedOrder(customer.getId(), restaurant.getId(), 350L);

		// Mark READY -> triggers async dispatch -> offer goes to rider1 (with 2s test TTL)
		HttpResponse<String> readyRes = sendPost(
				"/api/orders/" + order.getId() + "/status",
				jwtService.generateToken(restaurant),
				"{\"status\":\"READY\"}"
		);
		assertThat(readyRes.statusCode()).isEqualTo(200);

		Offer firstOffer = awaitCondition(() ->
				offerRepository.findFirstByOrderIdAndStatus(order.getId(), OfferStatus.PENDING).orElse(null), 8_000L);
		assertThat(firstOffer).isNotNull();
		assertThat(firstOffer.getRiderId()).isEqualTo(rider1.getId());

		// Rider 1 ignores offer -> RabbitMQ offer.timer expires after 2s -> offer.expired releases slot & requeues
		// -> Dispatch excludes rider1 (2-min cooldown) and offers order to rider2!
		Offer secondOffer = awaitCondition(() -> {
			List<Offer> all = offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(order.getId());
			return all.stream()
					.filter(o -> o.getRiderId().equals(rider2.getId()) && o.getStatus() == OfferStatus.PENDING)
					.findFirst()
					.orElse(null);
		}, 10_000L);

		assertThat(secondOffer).isNotNull();
		assertThat(offerRepository.findById(firstOffer.getId()).orElseThrow().getStatus()).isEqualTo(OfferStatus.EXPIRED);
		assertThat(riderRepository.findById(rider1.getId()).orElseThrow().getReservedCount()).isZero();
		assertThat(riderRepository.findById(rider2.getId()).orElseThrow().getReservedCount()).isEqualTo(1);

		// Late accept by rider1 on expired offer returns 409 CONFLICT
		HttpResponse<String> lateAccept = sendPost(
				"/api/riders/" + rider1.getId() + "/offers/" + firstOffer.getId() + "/accept",
				jwtService.generateToken(rider1),
				""
		);
		assertThat(lateAccept.statusCode()).isEqualTo(409);

		// Cancelling READY order cancels rider2's PENDING offer and releases reserved_count back to 0!
		HttpResponse<String> cancelRes = sendPost(
				"/api/orders/" + order.getId() + "/status",
				jwtService.generateToken(restaurant),
				"{\"status\":\"CANCELLED\",\"reason\":\"kitchen issue\"}"
		);
		assertThat(cancelRes.statusCode()).isEqualTo(200);
		assertThat(offerRepository.findById(secondOffer.getId()).orElseThrow().getStatus()).isEqualTo(OfferStatus.CANCELLED);
		assertThat(riderRepository.findById(rider2.getId()).orElseThrow().getReservedCount()).isZero();
	}

	@Test
	void acceptAndExpiryRaceHasExactlyOneWinnerAndSafetySweeperRecoversOverdueOffers() throws Exception {
		// Isolated region (Jaipur)
		double restLat = 26.912400;
		double restLng = 75.787300;

		User restaurant = createRestaurant(restLat, restLng);
		User customer = createUser(UserRole.CUSTOMER);
		User rider = createRider(2);

		Order order = createPaidReadyOrderDirect(customer.getId(), restaurant.getId(), 300L);

		// Reserve slot & insert offer expiring just now (race window!)
		Rider r = riderRepository.findById(rider.getId()).orElseThrow();
		r.setReservedCount(1);
		riderRepository.save(r);

		Offer offer = offerRepository.saveAndFlush(new Offer(
				order.getId(),
				rider.getId(),
				Instant.now().plusMillis(80),
				Instant.now()
		));

		ExecutorService pool = Executors.newFixedThreadPool(2);
		CountDownLatch gate = new CountDownLatch(1);
		Future<Boolean> acceptFuture = pool.submit(() -> {
			gate.await();
			try {
				offerAcceptService.acceptOffer(rider.getId(), offer.getId());
				return true;
			} catch (Exception ex) {
				return false;
			}
		});
		Future<Boolean> expireFuture = pool.submit(() -> {
			gate.await();
			Thread.sleep(90);
			return offerExpiryService.expireOffer(offer.getId());
		});
		gate.countDown();

		boolean accepted = acceptFuture.get();
		boolean expired = expireFuture.get();
		pool.shutdown();

		// Strictly XOR: either accept won OR expiry won, NEVER both!
		assertThat(accepted ^ expired).as("Accept and expiry race must have exactly one winner").isTrue();

		Offer finalOffer = offerRepository.findById(offer.getId()).orElseThrow();
		Order finalOrder = orderRepository.findById(order.getId()).orElseThrow();
		Rider finalRider = riderRepository.findById(rider.getId()).orElseThrow();

		if (accepted) {
			assertThat(finalOffer.getStatus()).isEqualTo(OfferStatus.ACCEPTED);
			assertThat(finalOrder.getRiderId()).isEqualTo(rider.getId());
			assertThat(finalRider.getActiveCount()).isEqualTo(1);
			assertThat(finalRider.getReservedCount()).isZero();
		} else {
			assertThat(finalOffer.getStatus()).isEqualTo(OfferStatus.EXPIRED);
			assertThat(finalOrder.getRiderId()).isNull();
			assertThat(finalRider.getActiveCount()).isZero();
			assertThat(finalRider.getReservedCount()).isZero();
		}

		// Also verify safety sweeper recovers an overdue PENDING offer directly
		Order order2 = createPaidReadyOrderDirect(customer.getId(), restaurant.getId(), 200L);
		User rider2 = createRider(2);
		Rider r2 = riderRepository.findById(rider2.getId()).orElseThrow();
		r2.setReservedCount(1);
		riderRepository.save(r2);

		Offer overdueOffer = offerRepository.saveAndFlush(new Offer(
				order2.getId(),
				rider2.getId(),
				Instant.now().minusSeconds(5),
				Instant.now().minusSeconds(35)
		));
		int swept = safetySweeper.sweepOverdueOffers();
		assertThat(swept).isGreaterThanOrEqualTo(1);
		assertThat(offerRepository.findById(overdueOffer.getId()).orElseThrow().getStatus()).isEqualTo(OfferStatus.EXPIRED);
		assertThat(riderRepository.findById(rider2.getId()).orElseThrow().getReservedCount()).isZero();
	}

	@Test
	void noRiderRecordsNoRiderEventAndSchedulesRetry() {
		// Isolated ocean coordinates with zero riders within 5 km
		User restaurant = createRestaurant(0.100000, 0.100000);
		User customer = createUser(UserRole.CUSTOMER);
		Order order = createPaidReadyOrderDirect(customer.getId(), restaurant.getId(), 250L);

		DispatchService.DispatchOutcome outcome = dispatchService.dispatchOrder(order.getId());
		assertThat(outcome).isEqualTo(DispatchService.DispatchOutcome.NO_RIDER);

		boolean hasNoRiderEvent = orderEventRepository.findByOrderIdOrderByCreatedAtAscIdAsc(order.getId())
				.stream()
				.anyMatch(e -> "NO_RIDER".equals(e.getType()));
		assertThat(hasNoRiderEvent).isTrue();
	}

	private Order createPaidAcceptedOrder(Long customerId, Long restaurantId, long total) {
		Instant now = Instant.now();
		Order order = new Order(customerId, restaurantId, total, new BigDecimal("12.980000"), new BigDecimal("77.600000"), now);
		order.setPaymentStatus(PaymentStatus.PAID);
		order.setStatus(OrderStatus.ACCEPTED);
		order.setAcceptedAt(now);
		order = orderRepository.save(order);
		createdOrderIds.add(order.getId());
		return order;
	}

	private Order createPaidReadyOrderDirect(Long customerId, Long restaurantId, long total) {
		Instant now = Instant.now();
		Order order = new Order(customerId, restaurantId, total, new BigDecimal("26.920000"), new BigDecimal("75.790000"), now);
		order.setPaymentStatus(PaymentStatus.PAID);
		order.setStatus(OrderStatus.READY);
		order.setAcceptedAt(now);
		order.setReadyAt(now);
		order = orderRepository.save(order);
		createdOrderIds.add(order.getId());
		return order;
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

	private User createRestaurant(double lat, double lng) {
		User user = createUser(UserRole.RESTAURANT);
		restaurantRepository.save(new Restaurant(
				user.getId(),
				"Dispatch Test Kitchen",
				BigDecimal.valueOf(lat),
				BigDecimal.valueOf(lng)
		));
		return user;
	}

	private User createRider(int capacity) {
		User user = createUser(UserRole.RIDER);
		riderRepository.save(new Rider(user.getId(), capacity));
		createdRiderIds.add(user.getId());
		return user;
	}

	private HttpResponse<String> sendPost(String path, String bearerToken, String jsonBody) throws Exception {
		HttpRequest req = HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + port + path))
				.header("Authorization", "Bearer " + bearerToken)
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(jsonBody))
				.build();
		return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
	}

	private HttpResponse<String> sendGet(String path, String bearerToken) throws Exception {
		HttpRequest req = HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + port + path))
				.header("Authorization", "Bearer " + bearerToken)
				.GET()
				.build();
		return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
	}

	private static <T> T awaitCondition(java.util.function.Supplier<T> supplier, long timeoutMs) throws InterruptedException {
		long deadline = System.currentTimeMillis() + timeoutMs;
		while (System.currentTimeMillis() < deadline) {
			T result = supplier.get();
			if (result != null) {
				return result;
			}
			Thread.sleep(150);
		}
		return supplier.get();
	}

}
