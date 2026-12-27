# Tomato Live — Architecture & Engineering Design

## 1. System Overview

Tomato Live is a **modular monolith** built on **Java 21** and **Spring Boot 4.2.1** backed by three stateful infrastructure components:

1. **MySQL 8.4 (InnoDB):** Authoritative source of truth for users, restaurants, riders, capacity counters, orders, items, events, idempotency keys, payment events, dispatch offers, and transactional outbox rows. Managed strictly by Flyway (`V1`–`V6`) with `hibernate.ddl-auto=validate`.
2. **Redis 7.4:**
   - `riders:geo` (GEO set, **longitude first, latitude second**) for 5-second rider GPS pings and radius queries (`GEOSEARCH`).
   - `riders:last_seen` (Sorted Set scored by epoch ms) for independent 60-second rider freshness enforcement and 5-second stale eviction.
   - Pub/Sub channels `order:{id}` for real-time fan-out of committed order status, rider location, and ETA updates to SSE subscribers.
3. **RabbitMQ 4:** Durable direct exchange (`tomato.direct`) handling asynchronous order dispatch, 5-second retry delays, 30-second offer expiry timers, and dead-lettering (`tomato.dlq`).

```mermaid
flowchart LR
    Client["Customers / Restaurants / Riders / Admin"] -->|REST + JWT + SSE| App["Tomato Live Spring Boot Monolith"]
    Gateway["Payment Gateway"] -->|Raw-Body HMAC-SHA256| App
    App -->|InnoDB ACID + Row Locks| MySQL["MySQL 8.4"]
    App -->|GEO + last_seen + Pub/Sub order:id| Redis["Redis 7.4"]
    App -->|OutboxRelay 500ms + Publisher Confirms| Rabbit["RabbitMQ 4 (tomato.direct)"]
    Rabbit -->|Manual ACK after DB Commit| App
    App -.->|Optional LLM_API_KEY + Timeout Fallback| LLM["Hosted LLM API"]
```

---

## 2. Module Boundaries

Cross-module communication is strictly service-to-service (no feature accesses another feature's JPA repository):

| Module | Package | Responsibility |
|---|---|---|
| Auth | `com.tomatolive.auth` | BCrypt registration/login, Nimbus HS256 JWT filter, `AuthorizationGuard`, `CurrentUserProvider` |
| User | `com.tomatolive.user` | `User` entity, roles (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), idempotent `AdminSeeder` |
| Restaurant | `com.tomatolive.restaurant` | Restaurant profile (`users.id` 1:1) & coordinates (`DECIMAL(9,6)`) |
| Rider | `com.tomatolive.rider` | Rider capacity profile, Redis GEO/last_seen service, 5s `RiderOfflineCleanupScheduler` |
| Order | `com.tomatolive.order` | Idempotent creation (`SHA-256`), strict `OrderStateMachine`, `OrderQueryService`, append-only `order_events` |
| Payment | `com.tomatolive.payment` | Raw-byte HMAC-SHA256 verifier, `INSERT IGNORE` deduplication, transactional order payment updates |
| Dispatch | `com.tomatolive.dispatch` | Outbox publisher, `DispatchConsumer`, `OfferExpiryConsumer`, atomic accept/expiry, 10s `DispatchSafetySweeper` |
| Tracking | `com.tomatolive.tracking` | `SseEmitter` registry, `AFTER_COMMIT` Redis Pub/Sub publisher, 15s heartbeat, Haversine ETA calculator |
| Delay | `com.tomatolive.delay` | Deterministic 8-rule `DelayClassificationService` & `GET /api/admin/delays` |
| Support | `com.tomatolive.support` | Read-only `SupportToolsService`, optional `LlmSupportClient` with timeout/fallback, `POST /api/support/ask` |
| Rate Limit | `com.tomatolive.ratelimit` | Atomic Redis Lua per-user/IP fixed-window rate limiter (`RedisRateLimitFilter`, `RedisRateLimitService`) |
| Evaluation | `com.tomatolive.evaluation` | Conditional `POST /api/eval/actors` enabled only when `EVAL_HOOKS_ENABLED=true` |
| Common / Config | `com.tomatolive.common`, `com.tomatolive.config` | Global error envelope, MDC `RequestLoggingFilter`, `OutboxRelay`, Security/CORS, RabbitMQ, Redis Pub/Sub, OpenAPI |

---

## 3. Core Flows

### 3.1 Order Creation & Payment Webhook Flow
1. `POST /api/orders` requires `CUSTOMER` role + `Idempotency-Key` header.
2. Canonical payload is hashed with `SHA-256`. Within one MySQL transaction, `(user_id, idem_key)` is inserted into `idempotency_keys`, then `orders`, `order_items`, and `ORDER_PLACED` event are persisted. Concurrent duplicate keys roll back and read the winning committed order (`409` on hash mismatch).
3. `POST /api/payments/webhook` reads exact raw request `byte[]` **before** JSON parsing, verifies `X-Signature: t=<unix>,v1=<hex>` using `HMAC-SHA256(secret, "<t>.<rawBody>")` and constant-time `MessageDigest.isEqual`, and rejects timestamps skewed by more than 5 minutes.
4. Inside one transaction: locks `orders` row (`SELECT ... FOR UPDATE`), checks `existsById(event_id)`, validates `amount == order.total`, inserts into `payment_events` via `INSERT IGNORE` (preventing InnoDB `REPEATABLE READ` gap-lock deadlocks), and marks `PAID` (or `REFUND_PENDING` if already `CANCELLED`).

### 3.2 Asynchronous Dispatch, Offer Acceptance & 30s Expiry Flow
```mermaid
sequenceDiagram
    participant Rest as Restaurant
    participant MySQL as MySQL (InnoDB)
    participant Relay as OutboxRelay (500ms)
    participant RMQ as RabbitMQ (tomato.direct)
    participant Cons as Dispatch/Expiry Consumers
    participant Redis as Redis GEO
    participant Rider as Rider

    Rest->>MySQL: POST /status READY (TX: status=READY + outbox_events row)
    Relay->>MySQL: SELECT ... FOR UPDATE SKIP LOCKED (batch 20)
    Relay->>RMQ: Publish persistent dispatch msg + wait Publisher Confirm
    Relay->>MySQL: UPDATE outbox_events SET published_at = NOW()
    RMQ->>Cons: Deliver dispatch(order_id)
    Cons->>MySQL: Lock order -> check READY & rider_id IS NULL & no PENDING offer
    Cons->>Redis: GEOSEARCH 20 nearest within 5 km + verify last_seen < 60s
    Cons->>MySQL: Pre-filter available riders -> conditional UPDATE reserved_count + 1
    Cons->>MySQL: INSERT PENDING offer (expires_at = +30s) + offer.timer outbox
    Cons->>RMQ: basicAck (ONLY after DB commit)
    alt Rider accepts before 30s
        Rider->>MySQL: POST /accept (Lock order -> rider -> offer -> ACCEPTED, reserved--, active++)
    else 30s timer elapses
        RMQ->>Cons: offer.timer (30s TTL) -> DLX -> offer.expired
        Cons->>MySQL: Lock order -> rider -> offer -> EXPIRED, reserved--, enqueue dispatch outbox
        Cons->>RMQ: basicAck (after DB commit)
    end
```

### 3.3 Live Tracking (SSE + Redis Pub/Sub)
- On `GET /api/orders/{id}/track`, `OrderTrackingController` verifies order participation/admin, registers an `SseEmitter` with completion/timeout/error cleanup hooks, and immediately pushes a fresh snapshot (`status`, `location` if available, `eta`).
- Committed state/payment/rider updates emit `OrderStatusChangedEvent`, handled strictly by `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)`, publishing JSON events to Redis channel `order:{id}`. Rolled-back transactions never broadcast.
- Rider location pings emit `RiderLocationUpdatedEvent`, recomputing ETA for all active orders assigned to that rider and publishing `location` + `eta` events to `order:{id}`.
- `RedisMessageListenerContainer` subscribes to `PatternTopic("order:*")` and forwards messages to matching local `SseEmitter` instances. A scheduled 15-second heartbeat keeps streams alive and evicts closed connections.

---

## 4. Database Schema (Flyway V1–V6)

| Migration | Tables & Key Constraints |
|---|---|
| `V1__init_base_schema.sql` | Initial base tables (`users`, `restaurants`, `riders`) |
| `V2__align_users_role_model.sql` | `users` role CHECK (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), unique email |
| `V3__align_restaurants_and_riders_schema.sql` | 1:1 FK to `users.id`; `restaurants(lat, lng DECIMAL(9,6))`; `riders(capacity, active_count, reserved_count)` with CHECK constraints `active_count >= 0`, `reserved_count >= 0`, `active_count + reserved_count <= capacity` |
| `V4__create_orders_and_idempotency_schema.sql` | `orders`, `order_items`, `order_events` (JSON `detail`), `idempotency_keys` composite PK `(user_id, idem_key)` + unique `order_id` |
| `V5__create_payment_events_schema.sql` | `payment_events` PK `(event_id)` FK to `orders(id)` |
| `V6__create_offers_and_outbox_schema.sql` | `offers` with `VIRTUAL` generated column `pending_order_id` (`UNIQUE` while `PENDING`, `NULL` otherwise); `outbox_events` with `INDEX (published_at, id)` |

---

## 5. Strict Global Lock Order

Every multi-row transaction acquires InnoDB pessimistic locks in the **exact same global hierarchy**:

$$\text{orders (id)} \longrightarrow \text{riders (id)} \longrightarrow \text{offers (id)}$$

- **Offer Accept (`OfferAcceptTransactionService`):** Reads `(orderId, riderId)` via non-entity projection `OfferLockTarget` (preventing Hibernate 1st-level cache staleness), then locks `order -> rider -> offer`.
- **Offer Expiry (`OfferExpiryTransactionService`):** Same `OfferLockTarget` projection + `order -> rider -> offer`.
- **Order Cancellation (`OrderStateTransactionService` + `DispatchCancellationHook`):** Locks `order`, releases active/reserved rider slot (`rider`), cancels pending offer (`offer`).
- **Dispatch (`DispatchTransactionService`):** Locks `order`, filters candidates via non-locking availability query, conditionally updates at most one `rider` row (`order -> rider`), inserts `PENDING` offer.
- **Delivery (`OrderStateTransactionService`):** Locks `order -> rider` to decrement `active_count`.

All lock-contended services wrap `REQUIRES_NEW` transactions in bounded lock-retry loops (`MAX_LOCK_RETRIES = 3`) with short backoff.

---

## 6. RabbitMQ Topology

Durable direct exchange: `tomato.direct` (all messages `PERSISTENT`, JSON content-type):

| Queue | Routing Key | TTL / DLX Configuration | Purpose |
|---|---|---|---|
| `dispatch` | `dispatch` | DLX -> `tomato.dlq` | Primary async dispatch consumer (`concurrency=2..3`, `prefetch=5`, manual ACK) |
| `dispatch.retry` | `dispatch.retry` | TTL `5000ms` -> DLX -> `dispatch` | Delayed retry for `NO_RIDER` or transient dispatch failures |
| `offer.timer` | `offer.timer` | TTL `30000ms` -> DLX -> `offer.expired` | Plugin-free 30-second offer expiry timer |
| `offer.expired` | `offer.expired` | DLX -> `tomato.dlq` | Expires overdue `PENDING` offers, releases reservation, requeues dispatch |
| `tomato.dlq` | `tomato.dlq` | Durable sink | Poison messages or messages failing > 5 retry attempts |

---

## 7. Failure Handling Matrix

| Failure Scenario | Implemented Behaviour |
|---|---|
| RabbitMQ down | Order transitions and `outbox_events` still commit in MySQL; `OutboxRelay` retains `published_at IS NULL` and publishes automatically once RabbitMQ recovers |
| Redis down | `POST /api/riders/{id}/location` returns `503 Service Unavailable`; dispatch catches exception and retries via `dispatch.retry` (5s TTL) |
| App restarts mid-dispatch | Consumers use manual ACK after DB commit; unacknowledged RabbitMQ messages redeliver automatically; `dispatchOrder` is idempotent |
| Lost or delayed timer/message | `DispatchSafetySweeper` runs every 10s to expire overdue `PENDING` offers and requeue unassigned `READY` orders past grace period |
| LLM API down / slow / unconfigured | `LlmSupportClient` enforces strict HTTP timeout (`4000ms`) and falls back to deterministic grounded template; backend always populates `status` and `delay_reason` |
| InnoDB lock contention / deadlock | Strict `order -> rider -> offer` lock order + gap-lock-free `INSERT IGNORE` + bounded retry loop; RabbitMQ messages never ACKed before DB commit |
