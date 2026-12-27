# Tomato Live — API Documentation

Interactive OpenAPI 3 documentation is served live by the running application at:
- **Swagger UI:** `GET /docs`
- **OpenAPI JSON:** `GET /v3/api-docs`

---

## Conventions

- **Authentication:** Stateless Bearer JWT (`Authorization: Bearer <token>`, HS256).
- **Request Correlation:** Optional `X-Request-Id` request header (auto-generated if omitted) is echoed in the response header and recorded in logs alongside `orderId`.
- **Unified Error Envelope (`ApiErrorResponse`):**
  ```json
  {
    "code": "INVALID_STATE_TRANSITION",
    "message": "Transition from PLACED to READY is not allowed",
    "timestamp": "2026-12-26T17:30:00Z",
    "path": "/api/orders/12",
    "details": []
  }
  ```
- **Common HTTP Status Codes:** `200 OK`, `201 Created`, `400 Bad Request` (`VALIDATION_ERROR`), `401 Unauthorized` (`UNAUTHORIZED`, `INVALID_TOKEN`, `TOKEN_EXPIRED`, `INVALID_WEBHOOK_SIGNATURE`), `403 Forbidden` (`FORBIDDEN`, `ROLE_FORBIDDEN`, `ORDER_ACCESS_FORBIDDEN`, `OFFER_OWNERSHIP_REQUIRED`), `404 Not Found`, `409 Conflict` (`INVALID_STATE_TRANSITION`, `PAYMENT_REQUIRED`, `IDEMPOTENCY_HASH_MISMATCH`, `PAYMENT_AMOUNT_MISMATCH`, `OFFER_EXPIRED`, `ORDER_NOT_ASSIGNABLE`), `429 Too Many Requests` (`RATE_LIMIT_EXCEEDED`, includes `Retry-After`, `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Window-Seconds`), `503 Service Unavailable` (`REDIS_UNAVAILABLE`).

---

## 1. Health & Observability

### `GET /actuator/health`
- **Auth:** Public
- **Response (`200`):** Overall `UP` status plus `db` (MySQL), `redis`, and `rabbit` component indicators.

---

## 2. Authentication & Users

### `POST /api/auth/register`
- **Auth:** Public (rejects `ADMIN` role with `400`/`403`)
- **Request:**
  ```json
  {
    "email": "customer1@example.com",
    "password": "StrongPassword123!",
    "role": "CUSTOMER",
    "name": "Aarav",
    "lat": 28.6139,
    "lng": 77.2090,
    "capacity": 2
  }
  ```
  - `RESTAURANT` requires `lat` and `lng` (`[-90,90]`, `[-180,180]`).
  - `RIDER` accepts optional `capacity` (default `2`, `>= 1`).
- **Response (`201`):** User summary + JWT `token`.

### `POST /api/auth/login`
- **Auth:** Public
- **Request:** `{"email": "user@example.com", "password": "StrongPassword123!"}`
- **Response (`200`):** `{"token": "<jwt>", "token_type": "Bearer", "expires_in": 3600, "user": {...}}`

### `GET /api/auth/me`
- **Auth:** Any authenticated user
- **Response (`200`):** Authenticated user's profile (`id`, `email`, `role`).

### `GET /api/users/{id}`
- **Auth:** Self or `ADMIN` (`403` for other users)

---

## 3. Orders

### `POST /api/orders`
- **Auth:** `CUSTOMER`
- **Required Header:** `Idempotency-Key: <unique-key>` (max 128 chars)
- **Request:**
  ```json
  {
    "restaurant_id": 12,
    "drop": {"lat": 28.6250, "lng": 77.2150},
    "items": [
      {"name": "Paneer Tikka", "qty": 2, "price": 250}
    ]
  }
  ```
- **Response (`201` on first create, `200` on identical idempotent replay, `409` on same key + different payload):**
  ```json
  {
    "id": 101,
    "status": "PLACED",
    "total": 500,
    "payment_status": "PENDING",
    "customer_id": 5,
    "restaurant_id": 12,
    "rider_id": null,
    "drop": {"lat": 28.625000, "lng": 77.215000},
    "items": [{"id": 1, "name": "Paneer Tikka", "qty": 2, "price": 250}],
    "events": [{"id": 1, "type": "ORDER_PLACED", "detail": {}, "created_at": "..."}],
    "promised_eta": null,
    "created_at": "...",
    "updated_at": "..."
  }
  ```

### `GET /api/orders/{id}`
- **Auth:** Order `CUSTOMER`, order `RESTAURANT`, assigned `RIDER`, or `ADMIN` (`403` otherwise)
- **Response (`200`):** Full `OrderResponse` including `id`, `status`, `total`, `payment_status`, `items`, and `events` timeline.

### `POST /api/orders/{id}/status`
- **Auth & Allowed Transitions:**
  - `PLACED -> ACCEPTED`: owning `RESTAURANT` only; requires `payment_status == PAID` (`409 PAYMENT_REQUIRED` otherwise)
  - `ACCEPTED -> READY`: owning `RESTAURANT` only; writes transactional dispatch outbox row
  - `READY -> PICKED_UP`: assigned `RIDER` only
  - `PICKED_UP -> DELIVERED`: assigned `RIDER` only; releases rider active capacity slot
  - `PLACED -> CANCELLED`: owning `CUSTOMER`, owning `RESTAURANT`, or `ADMIN`
  - `ACCEPTED | READY -> CANCELLED`: owning `RESTAURANT` or `ADMIN`; marks `REFUND_PENDING` if paid, releases rider slot / cancels pending offer
- **Request:** `{"status": "ACCEPTED", "reason": "optional cancellation reason"}`
- **Response (`200`):** Updated `OrderResponse` (`403` for non-participants/wrong role, `409` for illegal transitions).

---

## 4. Payment Webhook

### `POST /api/payments/webhook`
- **Auth:** Public, authenticated via raw-body HMAC-SHA256 signature header:
  - Header: `X-Signature: t=<unix_epoch_seconds>,v1=<lowercase_hex_hmac_sha256>`
  - Signed payload: `<t>.<exact_raw_request_body_bytes>` using `PAYMENT_WEBHOOK_SECRET`
  - Rejects missing/invalid signatures (`401`) and timestamps older/newer than 5 minutes (`401 STALE_WEBHOOK_TIMESTAMP`)
- **Request:**
  ```json
  {
    "id": "evt_123456",
    "type": "payment.succeeded",
    "data": {
      "order_id": 101,
      "amount": 500
    }
  }
  ```
- **Response:**
  - `200 OK` on first processing (`processed: true, duplicate: false`) and on duplicate `id` replay (`duplicate: true`, zero second side effect)
  - `409 Conflict` (`PAYMENT_AMOUNT_MISMATCH`) if `amount != order.total` (rolled back without recording `event_id`)

---

## 5. Riders & Dispatch Offers

### `POST /api/riders/{id}/location`
- **Auth:** `RIDER` (self only; `403` for other riders)
- **Request:** `{"lat": 28.6139, "lng": 77.2090}` (`lat` in `[-90,90]`, `lng` in `[-180,180]`)
- **Response (`200`):** `{"rider_id": 42, "lat": 28.6139, "lng": 77.2090, "last_seen_epoch_ms": 1766700000000}`
- **Errors:** `400` invalid coordinates, `503 REDIS_UNAVAILABLE` if Redis is down.

### `GET /api/riders/{id}`
- **Auth:** `RIDER` (self only)
- **Response (`200`):** Rider capacity counts (`capacity`, `active_count`, `reserved_count`), `online` freshness flag, and latest Redis coordinates.

### `GET /api/riders/{id}/offers`
- **Auth:** `RIDER` (self only)
- **Response (`200`):** JSON array of active, unexpired `PENDING` offers for this rider:
  ```json
  [
    {
      "id": 77,
      "order_id": 101,
      "rider_id": 42,
      "status": "PENDING",
      "expires_at": "2026-12-26T17:30:30Z",
      "created_at": "2026-12-26T17:30:00Z"
    }
  ]
  ```

### `POST /api/riders/{id}/offers/{offerId}/accept`
- **Auth:** `RIDER` (self and offer owner only; `403 OFFER_OWNERSHIP_REQUIRED` otherwise)
- **Response:**
  - `200 OK` on atomic acceptance (and idempotent retry by the same winning rider)
  - `409 Conflict` (`OFFER_EXPIRED` or `ORDER_NOT_ASSIGNABLE`) if offer expired (>30s), not `PENDING`, or order already assigned

---

## 6. Live Tracking (SSE)

### `GET /api/orders/{id}/track`
- **Auth:** Order `CUSTOMER`, `RESTAURANT`, assigned `RIDER`, or `ADMIN`
- **Produces:** `text/event-stream`
- **Behaviour:**
  1. Immediately sends current snapshot (`event: status`, optional `event: location`, `event: eta`).
  2. Streams real-time `status`, `location`, and `eta` events via Redis Pub/Sub channel `order:{id}` (status events published strictly `AFTER_COMMIT`).
  3. Sends `event: heartbeat` every 15 seconds.
  4. Reconnecting immediately receives a fresh snapshot.
- **Note on Bearer Auth:** Native browser `EventSource` does not support custom headers; use a `fetch`-based SSE client when sending `Authorization: Bearer <jwt>`.

---

## 7. AI Customer Support & Admin Delays

### `POST /api/support/ask`
- **Auth:** `CUSTOMER` (must own `order_id`; `403` for foreign orders)
- **Request:**
  ```json
  {
    "order_id": 101,
    "question": "Why is my order delayed?"
  }
  ```
- **Response (`200`):**
  ```json
  {
    "answer": "Order #101 is currently READY. Your food is ready and our dispatch system is actively searching for the nearest available rider. Current estimated arrival is about 6 minute(s).",
    "order_id": 101,
    "status": "READY",
    "delay_reason": "NO_RIDER"
  }
  ```

### `GET /api/admin/delays`
- **Auth:** `ADMIN` only (`403` for non-admin roles)
- **Query Params:** `include_none=false` (default returns only delayed active orders; `true` includes on-track `NONE` orders)
- **Response (`200`):**
  ```json
  {
    "generated_at": "2026-12-26T17:35:00Z",
    "total_delayed": 2,
    "summary": {"PREP_SLOW": 1, "NO_RIDER": 1},
    "delays": [
      {
        "order_id": 101,
        "customer_id": 5,
        "restaurant_id": 12,
        "rider_id": null,
        "status": "READY",
        "payment_status": "PAID",
        "delay_reason": "NO_RIDER",
        "detail": "No eligible nearby rider was available during dispatch",
        "promised_eta": "2026-12-26T17:55:00Z",
        "created_at": "2026-12-26T17:20:00Z"
      }
    ]
  }
  ```

---

## 8. Evaluation Hook (Conditional)

### `POST /api/eval/actors`
- **Availability:** Registered **only** when `EVAL_HOOKS_ENABLED=true` (disabled by default; returns `401`/`404` when disabled).
- **Request:**
  ```json
  {
    "riders": 10,
    "restaurants": 2,
    "customers": 5,
    "near": {"lat": 28.6139, "lng": 77.2090},
    "rider_capacity": 2
  }
  ```
- **Response (`200`):**
  ```json
  {
    "riders": [{"id": "1", "token": "<jwt>", "capacity": 2}],
    "restaurants": [{"id": "11", "token": "<jwt>"}],
    "customers": [{"id": "13", "token": "<jwt>"}]
  }
  ```
  *(Seeded riders are not added to Redis GEO until they send their first `POST /api/riders/{id}/location` ping.)*
