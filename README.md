# Tomato Delivery Backend

High-concurrency food delivery backend built with **Spring Boot 3.5**, **Java 21**, **Maven**, **PostgreSQL 16 (Flyway)**, **Redis 7 (GEO + Pub/Sub + Lua Rate Limiting)**, **SSE live tracking**, and **Groq tool-calling AI support** — 100% free & open-source stack, Docker-ready and Render-ready.

---

## Architecture

```mermaid
flowchart LR
    C[Customer / Test Harness] -->|REST + SSE| API[Spring Boot API]
    R[Rider / Simulator] -->|5s Location Pings| API
    REST[Restaurant] -->|Order Status Updates| API
    PAY[Payment Provider] -->|HMAC Webhook| API

    subgraph App["Tomato Backend (Modular Monolith)"]
        API --> ORD[order: State Machine + Idempotency]
        API --> LOC[location: Redis GEO + 60s Sweeper]
        API --> PAYM[payment: Raw-Body HMAC Verification]
        API --> SUP[support: Groq Tool Calling]
        API --> TRK[tracking: SSE Gateway]
        API --> BON[bonus: Rate Limit, Surge, Batching]
        API --> EVAL[eval: Flag-Gated Test Hooks]
        DISP[dispatch: SKIP LOCKED Worker & 30s Timeout Sweeper]
    end

    ORD -->|TX + Outbox Row| PG[(PostgreSQL 16)]
    PAYM -->|Idempotent Event| PG
    DISP -->|FOR UPDATE SKIP LOCKED| PG
    LOC -->|Pipeline GEOADD + ZADD| RD[(Redis 7)]
    DISP -->|GEOSEARCH| RD
    TRK <-->|Pub/Sub order:track:*| RD
    BON -->|Lua Fixed Window| RD
    SUP -->|Read-Only Tools| PG
    SUP -->|Live Rider Loc| RD
```

### Package Layout (`com.tomato`)
- `auth` — JWT HS256 issuer/decoder, RBAC (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), `/api/auth/{register,login,me}`
- `user` — `users`, `restaurants`, `riders` entities & repositories
- `order` — state machine, `Idempotency-Key` replay, transactional outbox enqueue on `READY`
- `payment` — raw-body `HMAC-SHA256` verification, replay window, `ON CONFLICT DO NOTHING` idempotency
- `location` — Redis pipeline pings (no Postgres write per 5s ping), batch `ZMSCORE` filter, 60s offline sweeper, Haversine ETA
- `dispatch` — `FOR UPDATE SKIP LOCKED` worker, 30s timeout sweeper, atomic offer acceptance with deadlock-free lock ordering
- `tracking` — `SseEmitter` registry, Redis Pub/Sub bridge, live ETA recalculation, 25s heartbeats
- `support` — Groq OpenAI-compatible multi-round tool calling (`get_order_status`, `get_order_timeline`, `get_rider_location_and_eta`, `classify_delay_reason`)
- `bonus` — Redis Lua rate limiter, demand/supply surge multiplier & weighted dispatch scoring, 2-order route batching
- `eval` — `POST /api/eval/actors` gated by `EVAL_HOOKS_ENABLED=true`

---

## Local Setup (Docker Images)

1. **Copy env file & add your Groq API key** (`.env` is gitignored):
   ```bash
   cp .env.example .env
   # Edit .env and set AI_API_KEY=<your-groq-key>
   ```
2. **Start PostgreSQL 16 & Redis 7 via Docker:**
   ```bash
   docker compose up -d
   ```
3. **Run the Spring Boot app:**
   ```bash
   mvn spring-boot:run
   ```
   Or build and run the container image directly:
   ```bash
   docker build -t tomato-api .
   docker run --rm -p 8080:8080 --env-file .env --network host tomato-api
   ```
4. **Open API docs & health check:**
   - Swagger UI (OpenAPI): `http://localhost:8080/docs`
   - OpenAPI JSON: `http://localhost:8080/v3/api-docs`
   - Health Check: `http://localhost:8080/actuator/health`

---

## API Contract & Test Hooks

### Core Endpoints
| Method & Path | Auth | Notes |
|---|---|---|
| `POST /api/auth/register` | Public | Register `CUSTOMER`, `RESTAURANT`, or `RIDER` |
| `POST /api/auth/login` | Public | Obtain JWT |
| `GET /api/auth/me` | JWT | Current actor info |
| `POST /api/orders` | `CUSTOMER` / `ADMIN` | Requires `Idempotency-Key` header; returns `id`, `status`, `total` |
| `GET /api/orders/:id` | Owner / Assigned / `ADMIN` | Returns order JSON with `id`, `status`, `total` |
| `POST /api/orders/:id/status` | Role-checked | `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED` (+ `CANCELLED`); `ACCEPTED` requires `payment_status == SUCCEEDED` |
| `POST /api/riders/:id/location` | Matching `RIDER` / `ADMIN` | Writes strictly to Redis GEO + `riders:last_seen` |
| `GET /api/riders/:id/offers` | Matching `RIDER` / `ADMIN` | Returns `{"offers": [{"offer_id", "order_id"}]}` |
| `POST /api/riders/:id/offers/:offerId/accept` | Matching `RIDER` / `ADMIN` | Atomic accept enforcing timeout, capacity, single assignment |
| `GET /api/orders/:id/track` | Owner / Assigned / `ADMIN` | **SSE** stream (`snapshot`, `status`, `assignment`, `location` + live ETA) |
| `POST /api/payments/webhook` | HMAC (`X-Signature`) | Body `{"id", "type", "data": {"order_id", "amount"}}`, secret `whsec_aiopen_r2_test` |
| `POST /api/support/ask` | JWT | Grounded AI answer via Groq tool calls + delay classification |
| `GET /api/ops/orders/:id/delay` | `ADMIN` / `RESTAURANT` | Structured delay reason classification |
| `GET /api/ops/surge` | JWT | Live demand/supply surge snapshot (Bonus) |
| `GET /api/ops/batches` | JWT | Active 2-order batched routes (Bonus) |
| `POST /api/eval/actors` | Flag-gated | Enabled only when `EVAL_HOOKS_ENABLED=true` |

### Live Tracking (SSE) Usage
With `Authorization` header (CLI / test scripts):
```bash
curl -N -H "Authorization: Bearer $CUSTOMER_TOKEN" \
  http://localhost:8080/api/orders/$ORDER_ID/track
```
With browser `EventSource` (no custom headers allowed by browsers — query param is accepted **strictly** on `GET /api/orders/*/track`):
```js
const es = new EventSource(`/api/orders/${orderId}/track?token=${customerToken}`);
es.addEventListener("snapshot", (e) => console.log("snapshot:", JSON.parse(e.data)));
es.addEventListener("assignment", (e) => console.log("assigned:", JSON.parse(e.data)));
es.addEventListener("location", (e) => console.log("location + ETA:", JSON.parse(e.data)));
es.addEventListener("status", (e) => console.log("status:", JSON.parse(e.data)));
```

### Signed Payment Webhook Format
```text
X-Signature: t=<unix_seconds>,v1=<hex HMAC-SHA256(PAYMENT_WEBHOOK_SECRET, "<t>.<raw_body>")>
```
- Verified over **exact raw request bytes** (`@RequestBody byte[]`) using constant-time `MessageDigest.isEqual`.
- Timestamps outside ±300 seconds are rejected with `401`.
- Duplicate `id` values hit `INSERT ... ON CONFLICT (event_id) DO NOTHING` and return an idempotent no-op (`duplicate: true`).
- `payment.succeeded` marks `payment_status = SUCCEEDED`, unlocking `PLACED → ACCEPTED`.

### Consistent Error Format
Every error (validation, auth, security filter, state machine, rate limit, 500) returns:
```json
{
  "error": {
    "code": "INVALID_STATE_TRANSITION",
    "message": "Cannot transition order from PLACED to READY",
    "timestamp": "2026-12-21T10:30:00Z",
    "path": "/api/orders/123/status",
    "details": []
  }
}
```

---

## Testing & Load Simulator

### Unit Tests (no Docker required)
```bash
mvn test
```

### Concurrency Integration Tests (Testcontainers: Postgres 16 + Redis 7)
Tests 20 concurrent accepts on the same offer, capacity races (8 offers vs capacity 2), 30s timeout expiry & reassignment, and 8 parallel dispatch workers:
```bash
mvn test -Dtest=DispatchConcurrencyIT
```

### Load Simulator (100 moving riders, 300 orders in 2 minutes)
Uses Python 3 standard library only (zero `pip install` needed):
```bash
python3 scripts/simulator.py \
  --base-url http://localhost:8080 \
  --riders 100 \
  --orders 300 \
  --duration 120
```

---

## Deploying to Render

1. Push this repo to GitHub (confirm `.env` is ignored).
2. In Render, choose **New → Blueprint** and select this repo (reads `render.yaml`).
3. Set the prompted secrets in the Render dashboard:
   - `DATABASE_URL` (Render Postgres or Neon — `postgres://...` is **auto-normalized to JDBC** by `RenderDatabaseUrlPostProcessor`) **or** `SPRING_DATASOURCE_URL` / `USERNAME` / `PASSWORD`
   - `SPRING_DATA_REDIS_URL` (`redis://` or `rediss://` from Render Redis / Upstash)
   - `AI_API_KEY` (your Groq API key)
4. Verify `EVAL_HOOKS_ENABLED=true` and `PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test`.
5. Health check path is `/actuator/health`. *(Tip: free Render instances spin down after inactivity—ping `/actuator/health` once before running automated evaluation tests.)*

---

## Walkthrough Answers

1. **How do you prevent double assignment?**
   - **Async queue claiming:** `dispatch_jobs` is polled using `SELECT ... FOR UPDATE SKIP LOCKED` so parallel workers never claim the same job.
   - **DB-level invariants:** Partial unique indexes enforce at most one `PENDING` offer per order (`uq_dispatch_offers_pending_order`) and at most one `ACCEPTED` offer per order (`uq_dispatch_offers_accepted_order`). `CHECK (active_order_count >= 0 AND active_order_count <= capacity)` guarantees capacity at the storage layer.
   - **Consistent lock ordering on accept:** Always locks `dispatch_offers` → `riders` → `orders` (`FOR UPDATE`), eliminating deadlocks while validating offer status, timeout, rider capacity, and order availability atomically.

2. **What happens when a rider accepts after the 30-second timeout?**
   - Even before the timeout sweeper runs, `acceptOffer` checks `expires_at > now()` inside the locked transaction and rejects with `409 Conflict` (`OFFER_EXPIRED`).
   - `DispatchTimeoutSweeper` runs every 1s using `FOR UPDATE SKIP LOCKED`, marks expired `PENDING` offers as `EXPIRED`, and re-enqueues the unassigned `READY` order (`ON CONFLICT DO NOTHING`) so `DispatchWorker` skips previously offered riders and offers it to the next nearest available rider.

3. **How do location writes scale?**
   - `POST /api/riders/:id/location` performs **zero PostgreSQL reads or writes** per 5-second ping (ownership is verified from the JWT `rider_id` claim).
   - Writes execute as a **single Redis pipeline round-trip**: `GEOADD riders:geo` + `ZADD riders:last_seen` + `HSET rider:state:{id}` + `EXPIRE`.
   - Silent riders (>60s) are filtered on read via batch `ZMSCORE` and evicted by `RiderOfflineSweeper`.
   - Tracking events fan out via Redis Pub/Sub (`order:track:*`), allowing SSE gateways to scale horizontally across instances.
