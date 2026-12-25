package com.tomatolive.integration;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import com.tomatolive.common.exception.ConflictException;
import com.tomatolive.config.RabbitMqConfig;
import com.tomatolive.dispatch.entity.Offer;
import com.tomatolive.dispatch.enums.OfferStatus;
import com.tomatolive.dispatch.repository.OfferRepository;
import com.tomatolive.dispatch.service.DispatchService;
import com.tomatolive.dispatch.service.OfferAcceptService;
import com.tomatolive.dispatch.service.OfferExpiryService;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.enums.PaymentStatus;
import com.tomatolive.order.repository.OrderEventRepository;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.payment.service.WebhookSignatureVerifier;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderLocationProperties;
import com.tomatolive.rider.service.RiderLocationService;
import com.tomatolive.rider.service.RiderService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * M7 Step 33 — All 11 mandatory concurrency, idempotency, freshness, expiry,
 * and RBAC/ownership race tests executed against real MySQL 8.4 (InnoDB),
 * Redis 7.4, and RabbitMQ 4 Testcontainers.
 */
class CriticalConcurrencyRaceIntegrationTest extends AbstractContainerIntegrationTest {

	private static final double BASE_LAT = 28.6139;
	private static final double BASE_LNG = 77.2090;

	@Autowired
	private OrderRepository orderRepository;

	@Autowired
	private OrderEventRepository orderEventRepository;

	@Autowired
	private RiderRepository riderRepository;

	@Autowired
	private RiderService riderService;

	@Autowired
	private OfferRepository offerRepository;

	@Autowired
	private RiderLocationService riderLocationService;

	@Autowired
	private RiderLocationProperties riderLocationProperties;

	@Autowired
	private DispatchService dispatchService;

	@Autowired
	private OfferAcceptService offerAcceptService;

	@Autowired
	private OfferExpiryService offerExpiryService;

	@Autowired
	private RabbitTemplate rabbitTemplate;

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

	// =========================================================================
	// 1. 50 parallel accepts on one offer -> 1 assignment; others safe retry/409
	// =========================================================================
	@Test
	void parallel50AcceptsOnOneOfferProducesSingleAssignmentAndSafeRetriesOr409() throws Exception {
		SeededActors actors = seedActors(1, 1, 1, 2);
		Actor rider = actors.riders().get(0);
		Actor restaurant = actors.restaurants().get(0);
		Actor customer = actors.customers().get(0);

		pingRiderLocation(rider, BASE_LAT, BASE_LNG);
		long orderId = createPaidAcceptedReadyOrder(customer, restaurant, "idem-50-accepts");
		Offer pendingOffer = awaitPendingOfferForOrder(orderId, 10_000);

		int threads = 50;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch readyLatch = new CountDownLatch(threads);
		CountDownLatch startLatch = new CountDownLatch(1);
		List<Future<Integer>> futures = new ArrayList<>();

		for (int i = 0; i < threads; i++) {
			futures.add(pool.submit(() -> {
				readyLatch.countDown();
				startLatch.await();
				HttpResponse<String> response = post(
						"/api/riders/" + rider.id() + "/offers/" + pendingOffer.getId() + "/accept",
						rider.token(),
						"{}"
				);
				return response.statusCode();
			}));
		}

		assertThat(readyLatch.await(10, TimeUnit.SECONDS)).isTrue();
		startLatch.countDown();

		List<Integer> statuses = new ArrayList<>();
		for (Future<Integer> future : futures) {
			statuses.add(future.get(30, TimeUnit.SECONDS));
		}
		pool.shutdownNow();

		// Every response must be either 200 (winner or idempotent retry) or 409 (lock conflict)
		assertThat(statuses).allSatisfy(code -> assertThat(code).isIn(200, 409));
		assertThat(statuses).contains(200);

		// DB invariants: exactly 1 assignment, active=1, reserved=0, single OFFER_ACCEPTED event
		Order reloadedOrder = orderRepository.findById(orderId).orElseThrow();
		assertThat(reloadedOrder.getRiderId()).isEqualTo(rider.id());

		Rider reloadedRider = riderRepository.findById(rider.id()).orElseThrow();
		assertThat(reloadedRider.getActiveCount()).isEqualTo(1);
		assertThat(reloadedRider.getReservedCount()).isZero();

		List<Offer> orderOffers = offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId);
		assertThat(orderOffers).hasSize(1);
		assertThat(orderOffers.get(0).getStatus()).isEqualTo(OfferStatus.ACCEPTED);

		long acceptedEventCount = orderEventRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId).stream()
				.filter(e -> "OFFER_ACCEPTED".equals(e.getType()))
				.count();
		assertThat(acceptedEventCount).isEqualTo(1);
	}

	// =========================================================================
	// 2. 100 READY orders, 10 riders capacity 2 -> <= 20 active + reserved
	// =========================================================================
	@Test
	void hundredReadyOrdersWithTenRidersCapacityTwoNeverExceedsTwentyCapacity() throws Exception {
		SeededActors actors = seedActors(10, 2, 10, 2);

		// All 10 riders online near restaurants
		for (int i = 0; i < actors.riders().size(); i++) {
			pingRiderLocation(actors.riders().get(i), BASE_LAT + (i * 0.0002), BASE_LNG + (i * 0.0002));
		}

		// Create 100 orders concurrently, pay them, accept them, and mark all 100 READY
		int totalOrders = 100;
		List<Long> orderIds = new ArrayList<>();
		ExecutorService prepPool = Executors.newFixedThreadPool(16);
		try {
			List<Future<Long>> orderFutures = new ArrayList<>();
			for (int i = 0; i < totalOrders; i++) {
				final int idx = i;
				orderFutures.add(prepPool.submit(() -> {
					Actor customer = actors.customers().get(idx % actors.customers().size());
					Actor restaurant = actors.restaurants().get(idx % actors.restaurants().size());
					return createPaidAcceptedReadyOrder(customer, restaurant, "idem-100-ready-" + idx);
				}));
			}

			for (Future<Long> future : orderFutures) {
				orderIds.add(future.get(60, TimeUnit.SECONDS));
			}
		} finally {
			prepPool.shutdownNow();
			prepPool.awaitTermination(10, TimeUnit.SECONDS);
		}
		assertThat(orderIds).hasSize(totalOrders);

		// Wait until all 100 dispatch outbox events are published and processed by RabbitMQ consumers
		waitUntil(() -> {
			Integer processedOrders = jdbcTemplate.queryForObject("""
					SELECT COUNT(DISTINCT o.id)
					FROM orders o
					WHERE EXISTS (SELECT 1 FROM offers ofr WHERE ofr.order_id = o.id AND ofr.status = 'PENDING')
					   OR EXISTS (SELECT 1 FROM order_events oe WHERE oe.order_id = o.id AND oe.type = 'NO_RIDER')
					""", Integer.class);
			return processedOrders != null && processedOrders == totalOrders;
		}, 30_000, "All 100 READY orders should be processed by async dispatch");

		// Verify strict capacity invariants across all 10 riders
		List<Rider> ridersAfterDispatch = riderRepository.findAll();
		assertThat(ridersAfterDispatch).hasSize(10);
		int totalLoadAfterDispatch = 0;
		for (Rider r : ridersAfterDispatch) {
			assertThat(r.getActiveCount()).isGreaterThanOrEqualTo(0);
			assertThat(r.getReservedCount()).isGreaterThanOrEqualTo(0);
			assertThat(r.getActiveCount() + r.getReservedCount())
					.as("Rider %d must never exceed capacity 2", r.getId())
					.isLessThanOrEqualTo(2);
			totalLoadAfterDispatch += r.getActiveCount() + r.getReservedCount();
		}
		assertThat(totalLoadAfterDispatch).isLessThanOrEqualTo(20);
		assertThat(totalLoadAfterDispatch).isEqualTo(20);

		// Verify at most 20 PENDING offers and zero duplicate pending offers per order
		Integer pendingOffersCount = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM offers WHERE status = 'PENDING'", Integer.class);
		Integer distinctOrdersWithPending = jdbcTemplate.queryForObject(
				"SELECT COUNT(DISTINCT order_id) FROM offers WHERE status = 'PENDING'", Integer.class);
		assertThat(pendingOffersCount).isEqualTo(20);
		assertThat(distinctOrdersWithPending).isEqualTo(20);

		// Concurrently accept all 20 pending offers and verify final active/reserved totals
		Map<Long, String> tokenByRiderId = actors.riders().stream()
				.collect(Collectors.toMap(Actor::id, Actor::token));
		List<Offer> pendingOffers = offerRepository.findAll().stream()
				.filter(o -> o.getStatus() == OfferStatus.PENDING)
				.toList();
		assertThat(pendingOffers).hasSize(20);

		ExecutorService acceptPool = Executors.newFixedThreadPool(20);
		CountDownLatch acceptStart = new CountDownLatch(1);
		List<Future<Integer>> acceptFutures = new ArrayList<>();
		for (Offer offer : pendingOffers) {
			acceptFutures.add(acceptPool.submit(() -> {
				acceptStart.await();
				HttpResponse<String> res = post(
						"/api/riders/" + offer.getRiderId() + "/offers/" + offer.getId() + "/accept",
						tokenByRiderId.get(offer.getRiderId()),
						"{}"
				);
				return res.statusCode();
			}));
		}
		acceptStart.countDown();
		for (Future<Integer> future : acceptFutures) {
			assertThat(future.get(20, TimeUnit.SECONDS)).isEqualTo(200);
		}
		acceptPool.shutdownNow();

		List<Rider> ridersAfterAccept = riderRepository.findAll();
		int totalActive = 0;
		int totalReserved = 0;
		for (Rider r : ridersAfterAccept) {
			assertThat(r.getActiveCount() + r.getReservedCount()).isLessThanOrEqualTo(2);
			totalActive += r.getActiveCount();
			totalReserved += r.getReservedCount();
		}
		assertThat(totalActive).isEqualTo(20);
		assertThat(totalReserved).isZero();

		Integer assignedOrderCount = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM orders WHERE rider_id IS NOT NULL", Integer.class);
		assertThat(assignedOrderCount).isEqualTo(20);
	}

	// =========================================================================
	// 3. Duplicate dispatch message -> no duplicate pending offers
	// =========================================================================
	@Test
	void duplicateDispatchMessagesProduceSinglePendingOffer() throws Exception {
		SeededActors actors = seedActors(3, 1, 1, 2);
		for (int i = 0; i < actors.riders().size(); i++) {
			pingRiderLocation(actors.riders().get(i), BASE_LAT + (i * 0.0001), BASE_LNG);
		}

		long orderId = createPaidAcceptedReadyOrder(
				actors.customers().get(0), actors.restaurants().get(0), "idem-dup-dispatch");

		// Blast 10 duplicate dispatch messages concurrently (5 via RabbitMQ + 5 direct parallel service calls)
		int directThreads = 5;
		ExecutorService pool = Executors.newFixedThreadPool(directThreads);
		CountDownLatch startLatch = new CountDownLatch(1);
		List<Future<DispatchService.DispatchOutcome>> directFutures = new ArrayList<>();
		for (int i = 0; i < directThreads; i++) {
			directFutures.add(pool.submit(() -> {
				startLatch.await();
				return dispatchService.dispatchOrder(orderId);
			}));
		}
		startLatch.countDown();

		for (int i = 0; i < 5; i++) {
			publishRawDispatchMessage(orderId);
		}

		for (Future<DispatchService.DispatchOutcome> future : directFutures) {
			assertThat(future.get(15, TimeUnit.SECONDS))
					.isIn(DispatchService.DispatchOutcome.OFFERED, DispatchService.DispatchOutcome.SKIPPED);
		}
		pool.shutdownNow();

		// Wait briefly for RabbitMQ duplicate deliveries to drain
		waitUntil(() -> {
			List<Offer> offers = offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId);
			return offers.size() == 1 && offers.get(0).getStatus() == OfferStatus.PENDING;
		}, 10_000, "Order should have exactly one PENDING offer");
		Thread.sleep(600L);

		List<Offer> allOffers = offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId);
		assertThat(allOffers).hasSize(1);
		assertThat(allOffers.get(0).getStatus()).isEqualTo(OfferStatus.PENDING);

		int totalReserved = riderRepository.findAll().stream()
				.mapToInt(Rider::getReservedCount)
				.sum();
		assertThat(totalReserved).isEqualTo(1);
	}

	// =========================================================================
	// 4. Accept vs expiry at same instant -> exactly one wins
	// =========================================================================
	@Test
	void acceptAndExpiryAtSameInstantHaveExactlyOneWinner() throws Exception {
		SeededActors actors = seedActors(1, 1, 1, 2);
		Actor rider = actors.riders().get(0);
		Actor restaurant = actors.restaurants().get(0);
		Actor customer = actors.customers().get(0);

		// Run 5 tight accept-vs-expiry lock races at the exact expiry boundary
		for (int round = 0; round < 5; round++) {
			resetContainerState();
			actors = seedActors(1, 1, 1, 2);
			rider = actors.riders().get(0);
			restaurant = actors.restaurants().get(0);
			customer = actors.customers().get(0);

			long orderId = createPaidAcceptedOrder(customer, restaurant, "idem-race-" + round);
			// Move order to READY directly in DB so no competing async offer is created before our controlled race
			Instant now = Instant.now();
			jdbcTemplate.update(
					"UPDATE orders SET status = 'READY', ready_at = ?, updated_at = ? WHERE id = ?",
					java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), orderId);

			// Reserve rider slot + insert PENDING offer on an exact whole-second boundary (no MySQL TIMESTAMP rounding)
			assertThat(riderService.tryReserveCapacitySlot(rider.id(), now)).isTrue();
			Instant boundaryExpiry = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(1);
			if (boundaryExpiry.toEpochMilli() - System.currentTimeMillis() < 350L) {
				boundaryExpiry = boundaryExpiry.plusSeconds(1);
			}
			Offer offer = offerRepository.saveAndFlush(new Offer(orderId, rider.id(), boundaryExpiry, now));
			long sleepUntilRaceMs = boundaryExpiry.toEpochMilli() - System.currentTimeMillis() - 250L;
			if (sleepUntilRaceMs > 0) {
				Thread.sleep(sleepUntilRaceMs);
			}

			final Long riderId = rider.id();
			final Long offerId = offer.getId();

			ExecutorService pool = Executors.newFixedThreadPool(2);
			CountDownLatch ready = new CountDownLatch(2);
			CountDownLatch go = new CountDownLatch(1);

			Future<Boolean> acceptFuture = pool.submit(() -> {
				ready.countDown();
				go.await();
				try {
					offerAcceptService.acceptOffer(riderId, offerId);
					return true;
				} catch (ConflictException ex) {
					return false;
				}
			});

			Future<Boolean> expiryFuture = pool.submit(() -> {
				ready.countDown();
				go.await();
				return offerExpiryService.expireOffer(offerId);
			});

			assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
			go.countDown();

			boolean acceptWon = acceptFuture.get(15, TimeUnit.SECONDS);
			boolean expiryWon = expiryFuture.get(15, TimeUnit.SECONDS);
			pool.shutdownNow();

			// Exactly one winner in every single round
			assertThat(acceptWon ^ expiryWon)
					.as("Round %d: exactly one of accept(%s) or expiry(%s) must win", round, acceptWon, expiryWon)
					.isTrue();

			Offer reloadedOffer = offerRepository.findById(offerId).orElseThrow();
			Order reloadedOrder = orderRepository.findById(orderId).orElseThrow();
			Rider reloadedRider = riderRepository.findById(riderId).orElseThrow();

			if (acceptWon) {
				assertThat(reloadedOffer.getStatus()).isEqualTo(OfferStatus.ACCEPTED);
				assertThat(reloadedOrder.getRiderId()).isEqualTo(riderId);
				assertThat(reloadedRider.getActiveCount()).isEqualTo(1);
				assertThat(reloadedRider.getReservedCount()).isZero();
			} else {
				assertThat(reloadedOffer.getStatus()).isEqualTo(OfferStatus.EXPIRED);
				assertThat(reloadedOrder.getRiderId()).isNull();
				assertThat(reloadedRider.getActiveCount()).isZero();
				assertThat(reloadedRider.getReservedCount()).isZero();
			}
		}
	}

	// =========================================================================
	// 5. Same webhook 10 times in parallel -> one payment effect
	// =========================================================================
	@Test
	void samePaymentWebhookTenTimesInParallelCausesSinglePaymentEffect() throws Exception {
		SeededActors actors = seedActors(1, 1, 1, 2);
		long orderId = createOrder(actors.customers().get(0), actors.restaurants().get(0), "idem-webhook-10x");

		String eventId = "evt_parallel_" + UUID.randomUUID();
		String body = """
				{
				  "id": "%s",
				  "type": "payment.succeeded",
				  "data": {
				    "order_id": %d,
				    "amount": 500
				  }
				}
				""".formatted(eventId, orderId);
		String signature = signWebhook(body, Instant.now().getEpochSecond());

		int threads = 10;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch go = new CountDownLatch(1);
		List<Future<Integer>> futures = new ArrayList<>();

		for (int i = 0; i < threads; i++) {
			futures.add(pool.submit(() -> {
				ready.countDown();
				go.await();
				HttpRequest request = HttpRequest.newBuilder()
						.uri(URI.create(baseUrl() + "/api/payments/webhook"))
						.header("Content-Type", "application/json")
						.header("X-Signature", signature)
						.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
						.build();
				return httpClient.send(request, HttpResponse.BodyHandlers.ofString()).statusCode();
			}));
		}

		assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
		go.countDown();

		for (Future<Integer> future : futures) {
			assertThat(future.get(15, TimeUnit.SECONDS)).isEqualTo(200);
		}
		pool.shutdownNow();

		Integer paymentEventRows = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM payment_events WHERE event_id = ?", Integer.class, eventId);
		assertThat(paymentEventRows).isEqualTo(1);

		Order order = orderRepository.findById(orderId).orElseThrow();
		assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);

		long paymentSucceededEvents = orderEventRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId).stream()
				.filter(e -> "PAYMENT_SUCCEEDED".equals(e.getType()))
				.count();
		assertThat(paymentSucceededEvents).isEqualTo(1);
	}

	// =========================================================================
	// 6. Same idempotency key 10 times in parallel -> one order effect
	// =========================================================================
	@Test
	void sameIdempotencyKeyTenTimesInParallelCreatesSingleOrder() throws Exception {
		SeededActors actors = seedActors(1, 1, 1, 2);
		Actor customer = actors.customers().get(0);
		Actor restaurant = actors.restaurants().get(0);

		String idemKey = "idem-parallel-10x-" + UUID.randomUUID();
		String body = """
				{
				  "restaurant_id": %d,
				  "drop": {"lat": 28.6200, "lng": 77.2100},
				  "items": [{"name": "Paneer Tikka", "qty": 2, "price": 250}]
				}
				""".formatted(restaurant.id());

		int threads = 10;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch go = new CountDownLatch(1);
		List<Future<HttpResponse<String>>> futures = new ArrayList<>();

		for (int i = 0; i < threads; i++) {
			futures.add(pool.submit(() -> {
				ready.countDown();
				go.await();
				HttpRequest request = HttpRequest.newBuilder()
						.uri(URI.create(baseUrl() + "/api/orders"))
						.header("Content-Type", "application/json")
						.header("Authorization", "Bearer " + customer.token())
						.header("Idempotency-Key", idemKey)
						.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
						.build();
				return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
			}));
		}

		assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
		go.countDown();

		List<Long> returnedIds = new ArrayList<>();
		AtomicInteger created201Count = new AtomicInteger();
		for (Future<HttpResponse<String>> future : futures) {
			HttpResponse<String> response = future.get(15, TimeUnit.SECONDS);
			assertThat(response.statusCode()).isIn(200, 201);
			if (response.statusCode() == 201) {
				created201Count.incrementAndGet();
			}
			Map<?, ?> map = objectMapper.readValue(response.body(), Map.class);
			returnedIds.add(((Number) map.get("id")).longValue());
		}
		pool.shutdownNow();

		assertThat(Set.copyOf(returnedIds)).hasSize(1);
		assertThat(created201Count.get()).isEqualTo(1);

		Integer orderCount = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM orders WHERE customer_id = ?", Integer.class, customer.id());
		Integer idemCount = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM idempotency_keys WHERE user_id = ? AND idem_key = ?",
				Integer.class, customer.id(), idemKey);
		assertThat(orderCount).isEqualTo(1);
		assertThat(idemCount).isEqualTo(1);
	}

	// =========================================================================
	// 7. Two riders / one order -> only one rider assigned
	// =========================================================================
	@Test
	void twoRidersCompetingForOneOrderAssignsOnlyOneRider() throws Exception {
		SeededActors actors = seedActors(2, 1, 1, 2);
		Actor rider1 = actors.riders().get(0);
		Actor rider2 = actors.riders().get(1);
		Actor restaurant = actors.restaurants().get(0);
		Actor customer = actors.customers().get(0);

		// Part A: Rider 1 owns PENDING offer, Rider 2 races concurrently to accept Rider 1's offer -> 403
		pingRiderLocation(rider1, BASE_LAT, BASE_LNG);
		long orderA = createPaidAcceptedReadyOrder(customer, restaurant, "idem-two-riders-a");
		Offer offerA = awaitPendingOfferForOrder(orderA, 10_000);
		assertThat(offerA.getRiderId()).isEqualTo(rider1.id());

		ExecutorService pool = Executors.newFixedThreadPool(2);
		CountDownLatch startA = new CountDownLatch(1);
		Future<Integer> r1Res = pool.submit(() -> {
			startA.await();
			return post("/api/riders/" + rider1.id() + "/offers/" + offerA.getId() + "/accept",
					rider1.token(), "{}").statusCode();
		});
		Future<Integer> r2Res = pool.submit(() -> {
			startA.await();
			return post("/api/riders/" + rider2.id() + "/offers/" + offerA.getId() + "/accept",
					rider2.token(), "{}").statusCode();
		});
		startA.countDown();

		assertThat(r1Res.get(15, TimeUnit.SECONDS)).isEqualTo(200);
		assertThat(r2Res.get(15, TimeUnit.SECONDS)).isEqualTo(403);
		assertThat(orderRepository.findById(orderA).orElseThrow().getRiderId()).isEqualTo(rider1.id());
		assertThat(riderRepository.findById(rider2.id()).orElseThrow().getActiveCount()).isZero();

		// Part B: Order B had expired offer for Rider 1 and active PENDING offer for Rider 2; both race simultaneously
		long orderB = createPaidAcceptedOrder(customer, restaurant, "idem-two-riders-b");
		Instant now = Instant.now();
		jdbcTemplate.update(
				"UPDATE orders SET status = 'READY', ready_at = ?, updated_at = ? WHERE id = ?",
				java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), orderB);

		Offer expiredOfferR1 = new Offer(orderB, rider1.id(), now.minusSeconds(5), now.minusSeconds(35));
		expiredOfferR1.setStatus(OfferStatus.EXPIRED);
		expiredOfferR1 = offerRepository.saveAndFlush(expiredOfferR1);

		assertThat(riderService.tryReserveCapacitySlot(rider2.id(), now)).isTrue();
		Offer pendingOfferR2 = offerRepository.saveAndFlush(
				new Offer(orderB, rider2.id(), now.plusSeconds(30), now));

		final long expiredOfferId = expiredOfferR1.getId();
		final long pendingOfferId = pendingOfferR2.getId();
		CountDownLatch startB = new CountDownLatch(1);
		Future<Integer> staleR1 = pool.submit(() -> {
			startB.await();
			return post("/api/riders/" + rider1.id() + "/offers/" + expiredOfferId + "/accept",
					rider1.token(), "{}").statusCode();
		});
		Future<Integer> freshR2 = pool.submit(() -> {
			startB.await();
			return post("/api/riders/" + rider2.id() + "/offers/" + pendingOfferId + "/accept",
					rider2.token(), "{}").statusCode();
		});
		startB.countDown();

		assertThat(staleR1.get(15, TimeUnit.SECONDS)).isEqualTo(409);
		assertThat(freshR2.get(15, TimeUnit.SECONDS)).isEqualTo(200);
		pool.shutdownNow();

		assertThat(orderRepository.findById(orderB).orElseThrow().getRiderId()).isEqualTo(rider2.id());
		long acceptedCountForOrderB = offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderB).stream()
				.filter(o -> o.getStatus() == OfferStatus.ACCEPTED)
				.count();
		assertThat(acceptedCountForOrderB).isEqualTo(1);
		Rider reloadedR2 = riderRepository.findById(rider2.id()).orElseThrow();
		assertThat(reloadedR2.getActiveCount()).isEqualTo(1);
		assertThat(reloadedR2.getReservedCount()).isZero();
	}

	// =========================================================================
	// 8. Many orders / one rider -> capacity never exceeded
	// =========================================================================
	@Test
	void manyOrdersCompetingForSingleRiderNeverExceedsCapacity() throws Exception {
		SeededActors actors = seedActors(1, 1, 2, 2);
		Actor rider = actors.riders().get(0);
		Actor restaurant = actors.restaurants().get(0);
		Actor customer = actors.customers().get(0);
		pingRiderLocation(rider, BASE_LAT, BASE_LNG);

		// Prepare 15 READY orders directly in DB (without auto-outbox) and blast dispatchOrder concurrently
		List<Long> orderIds = new ArrayList<>();
		Instant now = Instant.now();
		for (int i = 0; i < 15; i++) {
			long orderId = createPaidAcceptedOrder(customer, restaurant, "idem-many-one-" + i);
			jdbcTemplate.update(
					"UPDATE orders SET status = 'READY', ready_at = ?, updated_at = ? WHERE id = ?",
					java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), orderId);
			orderIds.add(orderId);
		}

		ExecutorService pool = Executors.newFixedThreadPool(15);
		CountDownLatch ready = new CountDownLatch(15);
		CountDownLatch go = new CountDownLatch(1);
		List<Future<DispatchService.DispatchOutcome>> futures = new ArrayList<>();
		for (Long orderId : orderIds) {
			futures.add(pool.submit(() -> {
				ready.countDown();
				go.await();
				return dispatchService.dispatchOrder(orderId);
			}));
		}
		assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
		go.countDown();

		int offered = 0;
		int noRider = 0;
		for (Future<DispatchService.DispatchOutcome> future : futures) {
			DispatchService.DispatchOutcome outcome = future.get(20, TimeUnit.SECONDS);
			if (outcome == DispatchService.DispatchOutcome.OFFERED) {
				offered++;
			} else if (outcome == DispatchService.DispatchOutcome.NO_RIDER) {
				noRider++;
			}
		}
		pool.shutdownNow();

		assertThat(offered).isEqualTo(2);
		assertThat(noRider).isEqualTo(13);

		Rider reloaded = riderRepository.findById(rider.id()).orElseThrow();
		assertThat(reloaded.getActiveCount()).isZero();
		assertThat(reloaded.getReservedCount()).isEqualTo(2);
		assertThat(reloaded.getActiveCount() + reloaded.getReservedCount()).isLessThanOrEqualTo(2);

		// Accept both offers -> active=2, reserved=0; dispatching 5 more orders must still keep capacity at 2
		List<Offer> pending = offerRepository.findAll().stream()
				.filter(o -> o.getStatus() == OfferStatus.PENDING)
				.toList();
		assertThat(pending).hasSize(2);
		for (Offer offer : pending) {
			HttpResponse<String> acceptRes = post(
					"/api/riders/" + rider.id() + "/offers/" + offer.getId() + "/accept",
					rider.token(),
					"{}"
			);
			assertThat(acceptRes.statusCode()).isEqualTo(200);
		}

		for (int i = 0; i < 5; i++) {
			long extraOrder = createPaidAcceptedOrder(customer, restaurant, "idem-many-one-extra-" + i);
			jdbcTemplate.update(
					"UPDATE orders SET status = 'READY', ready_at = ?, updated_at = ? WHERE id = ?",
					java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), extraOrder);
			assertThat(dispatchService.dispatchOrder(extraOrder)).isEqualTo(DispatchService.DispatchOutcome.NO_RIDER);
		}

		Rider finalRider = riderRepository.findById(rider.id()).orElseThrow();
		assertThat(finalRider.getActiveCount()).isEqualTo(2);
		assertThat(finalRider.getReservedCount()).isZero();
	}

	// =========================================================================
	// 9. Accept after 30 seconds -> 409 (real 30s RabbitMQ offer.timer TTL)
	// =========================================================================
	@Test
	void acceptAfter30SecondsExpiryReturns409AndRequeuesOrder() throws Exception {
		SeededActors actors = seedActors(2, 1, 1, 2);
		Actor rider1 = actors.riders().get(0);
		Actor rider2 = actors.riders().get(1);
		Actor restaurant = actors.restaurants().get(0);
		Actor customer = actors.customers().get(0);

		// Place rider1 right at the restaurant, rider2 slightly farther (still within 5 km)
		Map<String, Object> restaurantCoords = jdbcTemplate.queryForMap(
				"SELECT lat, lng FROM restaurants WHERE id = ?", restaurant.id());
		double restLat = ((Number) restaurantCoords.get("lat")).doubleValue();
		double restLng = ((Number) restaurantCoords.get("lng")).doubleValue();

		pingRiderLocation(rider1, restLat, restLng);
		pingRiderLocation(rider2, restLat + 0.005, restLng + 0.005);

		long orderId = createPaidAcceptedReadyOrder(customer, restaurant, "idem-30s-expiry");
		Offer firstOffer = awaitPendingOfferForOrder(orderId, 10_000);
		assertThat(firstOffer.getRiderId()).isEqualTo(rider1.id());
		assertThat(riderRepository.findById(rider1.id()).orElseThrow().getReservedCount()).isEqualTo(1);

		// Wait for real 30-second RabbitMQ offer.timer TTL -> offer.expired -> OfferExpiryConsumer -> requeue to rider2
		waitUntil(() -> {
			Offer current = offerRepository.findById(firstOffer.getId()).orElseThrow();
			return current.getStatus() == OfferStatus.EXPIRED;
		}, 40_000, "Offer should expire after real 30-second RabbitMQ timer TTL");

		// Rider 1 attempts late accept after 30s -> must receive 409
		HttpResponse<String> lateAccept = post(
				"/api/riders/" + rider1.id() + "/offers/" + firstOffer.getId() + "/accept",
				rider1.token(),
				"{}"
		);
		assertThat(lateAccept.statusCode()).isEqualTo(409);
		assertThat(lateAccept.body()).contains("OFFER_EXPIRED");

		// Rider 1 reservation released
		Rider reloadedR1 = riderRepository.findById(rider1.id()).orElseThrow();
		assertThat(reloadedR1.getReservedCount()).isZero();
		assertThat(reloadedR1.getActiveCount()).isZero();

		// Order must be automatically requeued and offered to Rider 2 (Rider 1 is in 2-minute cooldown)
		waitUntil(() -> offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId).stream()
				.anyMatch(o -> o.getStatus() == OfferStatus.PENDING && o.getRiderId().equals(rider2.id())),
				10_000, "Requeued order should be offered to Rider 2 after Rider 1's 30s expiry");

		Offer secondOffer = offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId).stream()
				.filter(o -> o.getStatus() == OfferStatus.PENDING && o.getRiderId().equals(rider2.id()))
				.findFirst()
				.orElseThrow();

		HttpResponse<String> rider2Accept = post(
				"/api/riders/" + rider2.id() + "/offers/" + secondOffer.getId() + "/accept",
				rider2.token(),
				"{}"
		);
		assertThat(rider2Accept.statusCode()).isEqualTo(200);
		assertThat(orderRepository.findById(orderId).orElseThrow().getRiderId()).isEqualTo(rider2.id());
	}

	// =========================================================================
	// 10. Rider silent 60 seconds -> treated offline and excluded from dispatch
	// =========================================================================
	@Test
	void riderSilentFor60SecondsIsTreatedOfflineAndExcludedFromDispatch() throws Exception {
		SeededActors actors = seedActors(1, 1, 1, 2);
		Actor rider = actors.riders().get(0);
		Actor restaurant = actors.restaurants().get(0);
		Actor customer = actors.customers().get(0);

		pingRiderLocation(rider, BASE_LAT, BASE_LNG);
		assertThat(riderLocationService.isRiderFresh(rider.id())).isTrue();

		HttpResponse<String> onlineProfile = get("/api/riders/" + rider.id(), rider.token());
		assertThat(onlineProfile.statusCode()).isEqualTo(200);
		assertThat(onlineProfile.body()).contains("\"online\":true");

		// Simulate rider silent for 61 seconds by backdating riders:last_seen score in Redis
		long staleEpochMs = Instant.now().toEpochMilli() - 61_000L;
		redisTemplate.opsForZSet().add(
				riderLocationProperties.getLastSeenKey(),
				String.valueOf(rider.id()),
				(double) staleEpochMs
		);

		// Independently treated offline even before background cleanup runs
		assertThat(riderLocationService.isRiderFresh(rider.id())).isFalse();
		assertThat(riderLocationService.findNearestFreshRiders(BASE_LAT, BASE_LNG, 5.0, 20)).isEmpty();

		HttpResponse<String> offlineProfile = get("/api/riders/" + rider.id(), rider.token());
		assertThat(offlineProfile.statusCode()).isEqualTo(200);
		assertThat(offlineProfile.body()).contains("\"online\":false");

		long orderId = createPaidAcceptedOrder(customer, restaurant, "idem-silent-60s");
		Instant now = Instant.now();
		jdbcTemplate.update(
				"UPDATE orders SET status = 'READY', ready_at = ?, updated_at = ? WHERE id = ?",
				java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), orderId);

		assertThat(dispatchService.dispatchOrder(orderId)).isEqualTo(DispatchService.DispatchOutcome.NO_RIDER);
		assertThat(offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId)).isEmpty();

		// Offline cleanup evicts stale rider from both Redis GEO and last_seen
		int evicted = riderLocationService.evictStaleRiders();
		assertThat(evicted).isEqualTo(1);
		assertThat(redisTemplate.opsForZSet().score(
				riderLocationProperties.getLastSeenKey(), String.valueOf(rider.id()))).isNull();
		assertThat(redisTemplate.opsForGeo().position(
				riderLocationProperties.getGeoKey(), String.valueOf(rider.id())))
				.satisfies(pos -> assertThat(pos == null || pos.isEmpty() || pos.get(0) == null).isTrue());
	}

	// =========================================================================
	// 11. Wrong role / foreign resource -> 401 / 403 as appropriate
	// =========================================================================
	@Test
	void wrongRoleAndForeignResourceRequestsReturn401And403() throws Exception {
		SeededActors actors = seedActors(2, 2, 2, 2);
		Actor rider1 = actors.riders().get(0);
		Actor rider2 = actors.riders().get(1);
		Actor restaurant1 = actors.restaurants().get(0);
		Actor restaurant2 = actors.restaurants().get(1);
		Actor customer1 = actors.customers().get(0);
		Actor customer2 = actors.customers().get(1);

		pingRiderLocation(rider1, BASE_LAT, BASE_LNG);
		long orderId = createPaidAcceptedReadyOrder(customer1, restaurant1, "idem-rbac-1");
		Offer rider1Offer = awaitPendingOfferForOrder(orderId, 10_000);

		// Unauthenticated -> 401
		assertThat(get("/api/auth/me", null).statusCode()).isEqualTo(401);
		assertThat(get("/api/orders/" + orderId, null).statusCode()).isEqualTo(401);
		assertThat(get("/api/riders/" + rider1.id() + "/offers", null).statusCode()).isEqualTo(401);

		// Wrong roles -> 403
		HttpResponse<String> riderCreatingOrder = postWithIdem(
				"/api/orders",
				rider1.token(),
				"idem-wrong-role-rider",
				"""
				{"restaurant_id": %d, "drop": {"lat": 28.62, "lng": 77.21}, "items": [{"name": "Naan", "qty": 1, "price": 50}]}
				""".formatted(restaurant1.id())
		);
		assertThat(riderCreatingOrder.statusCode()).isEqualTo(403);

		assertThat(post("/api/riders/" + rider1.id() + "/location", customer1.token(),
				"{\"lat\":28.61,\"lng\":77.20}").statusCode()).isEqualTo(403);
		assertThat(get("/api/riders/" + rider1.id() + "/offers", customer1.token()).statusCode()).isEqualTo(403);
		assertThat(post("/api/orders/" + orderId + "/status", customer1.token(),
				"{\"status\":\"PICKED_UP\"}").statusCode()).isEqualTo(403);

		// Foreign resource ownership -> 403
		assertThat(get("/api/orders/" + orderId, customer2.token()).statusCode()).isEqualTo(403);
		assertThat(post("/api/riders/" + rider1.id() + "/location", rider2.token(),
				"{\"lat\":28.61,\"lng\":77.20}").statusCode()).isEqualTo(403);
		assertThat(get("/api/riders/" + rider1.id() + "/offers", rider2.token()).statusCode()).isEqualTo(403);
		assertThat(post("/api/riders/" + rider2.id() + "/offers/" + rider1Offer.getId() + "/accept",
				rider2.token(), "{}").statusCode()).isEqualTo(403);
		assertThat(post("/api/orders/" + orderId + "/status", restaurant2.token(),
				"{\"status\":\"READY\"}").statusCode()).isEqualTo(403);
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

	private void pingRiderLocation(Actor rider, double lat, double lng) throws Exception {
		HttpResponse<String> res = post(
				"/api/riders/" + rider.id() + "/location",
				rider.token(),
				"{\"lat\":" + lat + ",\"lng\":" + lng + "}"
		);
		assertThat(res.statusCode()).isEqualTo(200);
	}

	private long createOrder(Actor customer, Actor restaurant, String idemKey) throws Exception {
		String body = """
				{
				  "restaurant_id": %d,
				  "drop": {"lat": 28.6200, "lng": 77.2100},
				  "items": [{"name": "Biryani", "qty": 2, "price": 250}]
				}
				""".formatted(restaurant.id());
		HttpResponse<String> res = postWithIdem("/api/orders", customer.token(), idemKey, body);
		assertThat(res.statusCode()).isEqualTo(201);
		Map<?, ?> parsed = objectMapper.readValue(res.body(), Map.class);
		return ((Number) parsed.get("id")).longValue();
	}

	private long createPaidAcceptedOrder(Actor customer, Actor restaurant, String idemKey) throws Exception {
		long orderId = createOrder(customer, restaurant, idemKey);
		payOrderViaWebhook(orderId, 500L);
		HttpResponse<String> acceptRes = post(
				"/api/orders/" + orderId + "/status",
				restaurant.token(),
				"{\"status\":\"ACCEPTED\"}"
		);
		assertThat(acceptRes.statusCode()).isEqualTo(200);
		return orderId;
	}

	private long createPaidAcceptedReadyOrder(Actor customer, Actor restaurant, String idemKey) throws Exception {
		long orderId = createPaidAcceptedOrder(customer, restaurant, idemKey);
		HttpResponse<String> readyRes = post(
				"/api/orders/" + orderId + "/status",
				restaurant.token(),
				"{\"status\":\"READY\"}"
		);
		assertThat(readyRes.statusCode()).isEqualTo(200);
		return orderId;
	}

	private void payOrderViaWebhook(long orderId, long amount) throws Exception {
		String eventId = "evt_" + orderId + "_" + UUID.randomUUID();
		String body = """
				{
				  "id": "%s",
				  "type": "payment.succeeded",
				  "data": {
				    "order_id": %d,
				    "amount": %d
				  }
				}
				""".formatted(eventId, orderId, amount);
		String signature = signWebhook(body, Instant.now().getEpochSecond());

		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create(baseUrl() + "/api/payments/webhook"))
				.header("Content-Type", "application/json")
				.header("X-Signature", signature)
				.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
				.build();
		HttpResponse<String> res = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
		assertThat(res.statusCode()).isEqualTo(200);
	}

	private Offer awaitPendingOfferForOrder(long orderId, long timeoutMs) throws Exception {
		waitUntil(() -> offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId).stream()
				.anyMatch(o -> o.getStatus() == OfferStatus.PENDING),
				timeoutMs, "Expected a PENDING offer for order " + orderId);
		return offerRepository.findByOrderIdOrderByCreatedAtAscIdAsc(orderId).stream()
				.filter(o -> o.getStatus() == OfferStatus.PENDING)
				.findFirst()
				.orElseThrow();
	}

	private void publishRawDispatchMessage(long orderId) {
		MessageProperties props = new MessageProperties();
		props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
		props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
		byte[] body = ("{\"order_id\":" + orderId + "}").getBytes(StandardCharsets.UTF_8);
		rabbitTemplate.send(
				RabbitMqConfig.EXCHANGE_DIRECT,
				RabbitMqConfig.ROUTING_DISPATCH,
				new Message(body, props)
		);
	}

	private String signWebhook(String rawBody, long timestampSeconds) {
		String sigHex = WebhookSignatureVerifier.computeSignatureHex(
				TEST_WEBHOOK_SECRET,
				timestampSeconds,
				rawBody.getBytes(StandardCharsets.UTF_8)
		);
		return "t=" + timestampSeconds + ",v1=" + sigHex;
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

	private HttpResponse<String> postWithIdem(
			String path, String bearerToken, String idemKey, String jsonBody) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder()
				.uri(URI.create(baseUrl() + path))
				.header("Content-Type", "application/json")
				.header("Idempotency-Key", idemKey)
				.POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
		if (bearerToken != null) {
			builder.header("Authorization", "Bearer " + bearerToken);
		}
		return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
	}

	private static void waitUntil(Callable<Boolean> condition, long timeoutMs, String failureMessage) throws Exception {
		long deadline = System.currentTimeMillis() + timeoutMs;
		while (System.currentTimeMillis() < deadline) {
			if (Boolean.TRUE.equals(condition.call())) {
				return;
			}
			Thread.sleep(100L);
		}
		assertThat(condition.call()).as(failureMessage).isTrue();
	}

	private record Actor(Long id, String token) {
	}

	private record SeededActors(List<Actor> riders, List<Actor> restaurants, List<Actor> customers) {
	}

}
