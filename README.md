# Tomato Live — Food Delivery Dispatch & Live Tracking Backend

Tomato Live is a production-oriented **Java 21 + Spring Boot 4.2.1** modular monolith backend for high-concurrency food delivery order orchestration, transactional payment webhooks, Redis GEO rider tracking, RabbitMQ asynchronous dispatch with 30-second offer timers, live Server-Sent Events (SSE) tracking with dynamic ETA, grounded AI customer support, and admin delay classification.

> **Live Deployment URL (Railway Cloud):** https://tomato-live-api-production-809c6a7f.up.railway.app  
> **Live Health Check:** https://tomato-live-api-production-809c6a7f.up.railway.app/actuator/health  
> **Live Swagger / OpenAPI Docs:** https://tomato-live-api-production-809c6a7f.up.railway.app/docs  
> **Live OpenAPI JSON:** https://tomato-live-api-production-809c6a7f.up.railway.app/v3/api-docs

---

## Tech Stack

- **Language & Framework:** Java 21, Spring Boot 4.2.1, Spring Security (stateless HS256 JWT via Nimbus JOSE+JWT), Spring Data JPA (Hibernate 7), Spring Data Redis, Spring AMQP
- **Primary Database:** MySQL 8.4 (InnoDB) + Flyway (`V1`–`V6`, `ddl-auto: validate`)
- **In-Memory Geo & Pub/Sub:** Redis 7.4 (`riders:geo`, `riders:last_seen`, `order:{id}` Pub/Sub)
- **Message Broker:** RabbitMQ 4 (durable direct exchange `tomato.direct`, TTL/DLX queues, correlated publisher confirms, manual ACK after DB commit)
- **API Docs & Observability:** Springdoc OpenAPI UI at `/docs` (`/v3/api-docs`), Spring Boot Actuator `/actuator/health` (`db`, `redis`, `rabbit`), SLF4J MDC (`requestId`, `orderId`)
- **Testing:** JUnit 5 + Testcontainers 2.0.5 (real MySQL 8.4, Redis 7.4, RabbitMQ 4 containers)
- **Cloud Deployment:** Deployed on **Railway** (4 isolated cloud services over Railway private networking: Spring Boot `Dockerfile`, MySQL + persistent volume, Redis + persistent volume, RabbitMQ 4, auto-deploying from `main`) with optional Docker Compose + Cloudflare Tunnel support

---

## Cloud Deployment (Railway)

Tomato Live runs live in the cloud on **Railway** (`production` environment) with 4 managed services communicating over Railway's private internal network (`*.railway.internal`):

- **`tomato-live-api`** — Multi-stage non-root Java 21 Alpine `Dockerfile` built automatically on every push to `main`, with `/actuator/health` healthcheck and container-tuned JVM flags (`-XX:+UseContainerSupport -XX:MaxRAMPercentage=60.0 -XX:MaxMetaspaceSize=256m -Xss512k`).
- **`MySQL`** — Managed MySQL with persistent volume (`/var/lib/mysql`); Flyway automatically applies `V1`–`V6` on startup.
- **`Redis`** — Managed Redis with persistent volume (`/data`) backing rider GEO/freshness, SSE Pub/Sub, and Lua rate limiting.
- **`RabbitMQ`** — `rabbitmq:4-alpine` connected over private AMQP (`rabbitmq.railway.internal:5672`).

Live public endpoints:
- **Health (`db`, `redis`, `rabbit`):** `GET https://tomato-live-api-production-809c6a7f.up.railway.app/actuator/health`
- **Swagger UI:** `GET https://tomato-live-api-production-809c6a7f.up.railway.app/docs`
- **OpenAPI 3 Spec:** `GET https://tomato-live-api-production-809c6a7f.up.railway.app/v3/api-docs`

---

## Quick Start (Local Development)

### 1. Prerequisites
- Java 21 JDK
- Docker Desktop (running)
- Python 3 (optional, for the end-to-end simulator)

### 2. Environment Configuration
Copy `.env.example` to `.env` and fill in private values (`.env` is gitignored and must never be committed):

```bash
cp .env.example .env
```

Key environment variables:
- `DB_URL`, `DB_USER`, `DB_PASSWORD` (and `MYSQL_ROOT_PASSWORD`, `MYSQL_PASSWORD` for Docker Compose)
- `REDIS_URL`
- `RABBITMQ_URL` (or `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD`)
- `JWT_SECRET` (minimum 32 characters for HS256)
- `ADMIN_EMAIL`, `ADMIN_PASSWORD` (idempotent startup admin seeder)
- `PAYMENT_WEBHOOK_SECRET` (HMAC-SHA256 webhook verification secret)
- `EVAL_HOOKS_ENABLED` (`false` by default; set `true` only for simulator/evaluation runs)
- `LLM_API_KEY` (optional; leave empty to use the deterministic grounded template fallback)
- `FRONTEND_ORIGIN` (comma-separated allowed CORS origins; no wildcard)

### 3. Run Infrastructure (MySQL, Redis, RabbitMQ)
```bash
docker compose up -d mysql redis rabbitmq
docker compose ps
```

### 4. Run Application Locally
```bash
./mvnw spring-boot:run
```
Or build and run the full containerized stack (App + MySQL + Redis + RabbitMQ):
```bash
docker compose up -d --build
```

Verify health and interactive API docs:
- Health: `GET http://localhost:8080/actuator/health`
- Swagger UI: `http://localhost:8080/docs`
- OpenAPI JSON: `http://localhost:8080/v3/api-docs`

---

## Architecture & Module Layout

Every feature module follows a strict modular monolith boundary (cross-module access goes through services, never another module's repository) with separated `controller/`, `service/`, `repository/`, `entity/`, `enums/`, `dto/request/`, `dto/response/`, and `transformer/` packages:

- `auth` & `user` — BCrypt registration (rejects self-registration as `ADMIN`), HS256 JWT login, RBAC + resource ownership guards, idempotent `AdminSeeder`
- `restaurant` & `rider` — 1:1 user-linked actor profiles, MySQL capacity CHECK constraints, Redis GEO (`riders:geo`, longitude-first) + sorted-set `riders:last_seen`, 5s stale-rider cleanup + independent 60s dispatch freshness check
- `order` — `POST /api/orders` with durable SHA-256 `Idempotency-Key`, strict state machine (`PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`, controlled `CANCELLED`), append-only `order_events` timeline
- `payment` — `POST /api/payments/webhook` raw-byte HMAC-SHA256 verification (`X-Signature: t=<unix>,v1=<hex>`, constant-time `MessageDigest.isEqual`, 5-minute replay skew), gap-lock-free `INSERT IGNORE` deduplication, amount verification, `REFUND_PENDING` for cancelled orders
- `dispatch` & `common/outbox` — Transactional outbox (`FOR UPDATE SKIP LOCKED`, 500ms relay, correlated publisher confirms), RabbitMQ topology (`dispatch`, `dispatch.retry`, `offer.timer`, `offer.expired`, `tomato.dlq`), nearest-first conditional SQL capacity reservation, atomic accept/expiry, 10s safety sweeper
- `tracking` — `GET /api/orders/{id}/track` SSE stream with immediate snapshot, `@TransactionalEventListener(AFTER_COMMIT)` Redis Pub/Sub (`order:{id}`), 15s heartbeat, reconnect snapshot, configurable ETA calculator
- `delay` & `support` — Deterministic 8-rule delay classifier (`GET /api/admin/delays`) and strictly read-only customer support tools (`POST /api/support/ask`) with optional LLM client + timeout/error template fallback
- `ratelimit` — Atomic Redis Lua fixed-window rate limiter per authenticated user (`user:<id>`) or client IP (`ip:<addr>`) with dedicated buckets for rider GPS pings, auth, support, and general API
- `evaluation` — Conditional `POST /api/eval/actors` hook (disabled unless `EVAL_HOOKS_ENABLED=true`)

### Implemented Bonus Features (Guide Section 19)
1. **Redis Per-User / Per-IP Rate Limiting (`com.tomatolive.ratelimit`):** Atomic Redis Lua counters (`rl:<bucket>:<subject>`) after JWT authentication so every user has an isolated counter (`default=1000/min`, rider `location=300/min`, `auth=60/min`, `support=60/min`; health, `/docs`, `/api/payments/webhook`, `/api/eval/actors` exempt). Returns `429 RATE_LIMIT_EXCEEDED` with `Retry-After` and `X-RateLimit-*` headers; fails open if Redis is unavailable.
2. **Surge-Aware Assignment (`DispatchService` / `DispatchTransactionService`):** When unassigned `READY` orders outnumber riders with free capacity, widens Redis GEO search radius from `5 km` to `10 km` (`limit 20 -> 40`) and prioritizes the longest-waiting unassigned `READY` order first.
3. **Same-Restaurant Batching & Multi-Stop Route ETA (`DispatchTransactionService` / `EtaCalculationService`):** Offers a second `READY` order to a fresh rider already heading to the same restaurant when drop locations are within `2.0 km`, strictly preserving MySQL capacity (`active_count + reserved_count <= capacity`) and computing cumulative nearest-next multi-stop route ETAs (`batched_order_count`, `route_stop_order`).

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for full diagrams, schema constraints, and failure handling.

---

## Concurrency & Invariant Guarantees

1. **Zero Double Assignment:**
   - Global InnoDB row-lock ordering **`order -> rider -> offer`** across accept, expiry, cancellation, and dispatch eliminates lock-order deadlocks.
   - `offers.pending_order_id` is a `VIRTUAL` generated column (`CASE WHEN status = 'PENDING' THEN order_id ELSE NULL END`) with a `UNIQUE` index so MySQL enforces at most one `PENDING` offer per order.
   - Non-entity projection `OfferLockTarget` avoids Hibernate 1st-level cache staleness prior to acquiring pessimistic locks.
2. **Zero Capacity Breach:**
   - Redis GEO only narrows nearby fresh candidates; MySQL is the sole authority via conditional `UPDATE riders SET reserved_count = reserved_count + 1 WHERE id = ? AND (active_count + reserved_count) < capacity` plus DB `CHECK (active_count + reserved_count <= capacity)`.
   - Dispatch pre-filters already-full candidates with a non-locking read before reserving to avoid multi-rider InnoDB X-lock cycles across competing restaurants.
3. **At-Least-Once Safe Async Delivery:**
   - `ACCEPTED -> READY` writes an `outbox_events` row in the same MySQL transaction.
   - `OutboxRelay` marks `published_at` only after positive RabbitMQ publisher confirm.
   - Consumers commit MySQL transactions **before** calling `channel.basicAck(...)`; bounded retries (max 5) route poison messages to `tomato.dlq`; a 10-second `DispatchSafetySweeper` recovers overdue offers and stranded `READY` orders.
4. **Idempotent Orders & Payments:**
   - `POST /api/orders` stores `(user_id, idem_key, sha256_request_hash, order_id)` in a single transaction (`409` on payload mismatch).
   - `POST /api/payments/webhook` locks the order row and uses `INSERT IGNORE INTO payment_events` (avoiding InnoDB `REPEATABLE READ` gap-lock deadlocks under parallel webhooks).

---

## SSE Event Format (`GET /api/orders/{id}/track`)

Authorized for order participants (`CUSTOMER`, `RESTAURANT`, assigned `RIDER`) and `ADMIN`.

> **Browser Note:** Native `EventSource` cannot send custom `Authorization: Bearer <jwt>` headers. Use a `fetch`-based SSE client (e.g., `@microsoft/fetch-event-source` or `fetch` + `ReadableStream`).

Events emitted:
- `event: status` — sent immediately as initial snapshot on connect/reconnect and after every committed status/payment/rider change:
  ```text
  event: status
  data: {"type":"status","order_id":"123","status":"READY","payment_status":"PAID","rider_id":42,"eta_seconds":840,"promised_eta":"2026-12-26T18:00:00Z","occurred_at":"2026-12-26T17:30:00Z"}
  ```
- `event: location` — sent on snapshot (if assigned rider has a fresh Redis location) and on every assigned rider ping:
  ```text
  event: location
  data: {"type":"location","order_id":"123","lat":28.61,"lng":77.20,"eta_seconds":840,"recorded_at":"2026-12-26T17:31:00Z"}
  ```
- `event: eta` — sent on snapshot and whenever status or rider location changes:
  ```text
  event: eta
  data: {"type":"eta","order_id":"123","eta_seconds":840,"stage":"BEFORE_PICKUP","calculated_at":"2026-12-26T17:31:00Z"}
  ```
- `event: heartbeat` — sent every `15000ms` (configurable via `TRACKING_HEARTBEAT_INTERVAL_MS`):
  ```text
  event: heartbeat
  data: {"type":"heartbeat","timestamp":"2026-12-26T17:31:15Z"}
  ```

---

## ETA Starting Assumptions

Configurable via `app.tracking.*` (`TRACKING_ETA_ROAD_FACTOR`, `TRACKING_ETA_AVG_SPEED_KMH`, `TRACKING_DEFAULT_PREP_SECONDS`):
- **Road distance:** `Haversine straight-line distance × 1.3`
- **Average speed:** `20 km/h`
- **Default kitchen prep duration:** `900s` (15 minutes from `accepted_at`)
- **Before pickup (`PLACED`, `ACCEPTED`, `READY`):** `max(remaining_prep_time, rider_to_restaurant_travel_time) + restaurant_to_customer_travel_time`
- **After pickup (`PICKED_UP`):** `rider_to_customer_travel_time`
- **Terminal:** `0` (`DELIVERED`) or `null` (`CANCELLED`)

---

## Test Suite & Verified Results

Run all tests (unit, security, local integration, and real Testcontainers MySQL/Redis/RabbitMQ race & load suites):
```bash
./mvnw clean test
```

Run specific Testcontainers suites:
```bash
# 11 mandatory concurrency, expiry, idempotency, freshness & RBAC race tests
./mvnw test -Dtest=CriticalConcurrencyRaceIntegrationTest

# 100 riders (capacity 2) + 300 orders load evaluation test (< 2 min)
./mvnw test -Dtest=LoadEvaluationIntegrationTest

# SSE live tracking, AFTER_COMMIT Redis Pub/Sub & ETA calculation tests
./mvnw test -Dtest=LiveTrackingAndEtaIntegrationTest

# All 8 delay classification rules + AI support read-only tools & LLM timeout/error fallback
./mvnw test -Dtest=AiSupportAndDelaysIntegrationTest
```

### Verified Testcontainers Load Evaluation Result (`LoadEvaluationIntegrationTest`)
- **Scale:** `100` riders (capacity 2), `10` restaurants, `50` customers, `300` orders (including `5` intentionally ignored offers to exercise real 30-second RabbitMQ expiry & requeue)
- **Delivered:** `300 / 300` orders in **`54.67 seconds`** (budget: `120s`)
- **Assignment Latency:** `min=4.79s`, `avg=16.98s`, `p50=17.22s`, `p95=18.98s`, `max=47.16s` (max includes 30s expiry requeue path)
- **Invariants:** `double_assignments=0`, `capacity_violations=0` (live + final), `http_failures=0`, `dlq_depth=0`, `expired_offers=5`

---

## End-to-End Simulator

Ensure the backend is running with `EVAL_HOOKS_ENABLED=true` and export `PAYMENT_WEBHOOK_SECRET` matching the backend:

```bash
export BASE_URL=http://localhost:8080
export PAYMENT_WEBHOOK_SECRET="<matching_backend_secret>"
bash scripts/run-simulator.sh
```

Custom run example (Windows PowerShell or Linux/macOS):
```bash
python scripts/simulator.py --base-url http://localhost:8080 --riders 100 --restaurants 10 --customers 40 --orders 200 --ignore-offers 10
```

---

## Documentation Index

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — System design, data flows, Flyway schema, lock order, and failure recovery
- [docs/API_DOCUMENTATION.md](docs/API_DOCUMENTATION.md) — Exact API endpoints, payloads, error codes, webhook HMAC, and SSE specification
- [docs/AI_USAGE.md](docs/AI_USAGE.md) — Grounded AI customer support architecture and AI engineering log
- [docs/DEPLOYMENT_CLOUDFLARE.md](docs/DEPLOYMENT_CLOUDFLARE.md) — Deploying with Cloudflare Tunnel (`cloudflared` Named & Quick Tunnel profiles)
