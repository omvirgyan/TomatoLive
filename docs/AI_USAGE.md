# Tomato Live — AI Support Architecture & AI Usage Log

## 1. Grounded AI Customer Support Design (`POST /api/support/ask`)

Tomato Live's customer support endpoint is engineered so **no LLM can ever leak foreign order data, invent order status/ETA/delay reasons, or mutate system state**.

### Safety & Grounding Invariants
1. **Authentication & Ownership Before Model Invocation:**
   - Spring Security restricts `/api/support/**` to `ROLE_CUSTOMER`.
   - `SupportToolsService` verifies `order.customerId == authenticatedUser.userId` before reading any data (throwing `403 ORDER_OWNERSHIP_REQUIRED` for foreign orders).
2. **Strictly Read-Only Backend Tools:**
   - `getOrder(customer, orderId)` — loads the verified `Order` entity from MySQL.
   - `getTimeline(customer, orderId)` — reads append-only `order_events` from MySQL.
   - `getRiderLocation(customer, orderId)` — reads live fresh coordinates from Redis GEO/last_seen if a rider is assigned.
   - `getEta(customer, orderId)` — runs `EtaCalculationService` using Haversine × 1.3 @ 20 km/h.
   - The LLM never receives tool schemas capable of selecting arbitrary order IDs, updating order status, accepting offers, cancelling orders, or assigning riders.
3. **Backend-Authoritative Structured Response:**
   - Endpoint returns exact JSON `{answer, order_id, status, delay_reason}`.
   - `order_id`, `status`, and `delay_reason` are **always** filled by Java backend code directly from MySQL + Redis (`DelayClassificationService`), never parsed from LLM text.
4. **Optional Hosted LLM + Timeout & Error Fallback:**
   - Configured via `LLM_API_KEY` (read from environment only; never committed), `LLM_API_URL` (OpenAI-compatible chat completions), `LLM_MODEL`, and `LLM_TIMEOUT_MS` (default `4000ms`).
   - When `LLM_API_KEY` is blank, or if the upstream LLM returns non-2xx / network error / times out, `SupportService` falls back cleanly to a deterministic, grounded template built exclusively from the 4 tool outputs.

### Deterministic Delay Classification Rules (`DelayClassificationService`)
| Delay Reason | Grounded Rule |
|---|---|
| `PAYMENT_PENDING` | `PLACED`, not `PAID`, age >= 5 minutes |
| `RESTAURANT_NOT_ACCEPTED` | `PLACED`, `PAID`, not accepted >= 5 minutes after payment |
| `PREP_SLOW` | `ACCEPTED`, not `READY` >= 20 minutes after `accepted_at` |
| `OFFERS_EXPIRED` | `READY`, unassigned (`rider_id IS NULL`), and `>= 2` expired offers |
| `NO_RIDER` | `READY`, unassigned, and `order_events` contains `NO_RIDER` |
| `RIDER_SIGNAL_LOST` | Assigned rider silent for `>= 60` seconds in Redis `riders:last_seen` |
| `TRANSIT_SLOW` | `PICKED_UP`, active rider signal, and `now > promised_eta` |
| `NONE` | No delay rule matches |

---

## 2. AI Engineering Usage Log

### Tools Used
- **Antigravity (Google DeepMind coding agent)** was used iteratively milestone-by-milestone (M1 through M10) with explicit human review, local Git commits per module, and verification against real MySQL 8.4, Redis 7.4, and RabbitMQ 4 containers.

### How AI Assistance Was Verified (No Blind Trust)
- Every milestone was compiled with JDK 21 and verified with live integration tests (never mocks for InnoDB locks, Redis GEO, or RabbitMQ delivery).
- Running the real Testcontainers M7 race suite (`CriticalConcurrencyRaceIntegrationTest`) caught **4 genuine production concurrency/security bugs** that static inspection alone could have missed:
  1. **MySQL `TIMESTAMP` sub-second rounding vs RabbitMQ 30s timer:** `expires_at` rounding `.500+` ms upward caused premature timer drop; fixed by truncating `expiresAt` to whole seconds and adding a bounded jitter absorption guard.
  2. **InnoDB `REPEATABLE READ` gap-lock deadlock in `payment_events`:** `SELECT ... FOR UPDATE` on missing `event_id` deadlocked parallel webhooks across distinct orders (`ErrorCode 1213`); fixed by replacing with non-locking `existsById` + atomic `INSERT IGNORE`.
  3. **Hibernate 1st-level persistence context staleness in accept-vs-expiry race:** Pre-loading `Offer` via `findById` before acquiring `order -> rider -> offer` locks caused Hibernate to return stale `PENDING` state after lock acquisition; fixed with non-entity projection `OfferLockTarget`.
  4. **Multi-rider InnoDB X-lock cycle in dispatch + foreign status-probe leak:** Full riders locked in opposite distance orders across two restaurants deadlocked (`ErrorCode 1213`); fixed via non-locking `findAvailableRiderIds` pre-filtering + bounded `DispatchTransactionService` retry. `OrderStateMachine` was tightened to verify order participation before checking `current == target`.
