# Architecture

Tomato is a **modular monolith** built with Java 21, Spring Boot 3.5, PostgreSQL 16 (Flyway), and Redis 7. It is designed around strict database-level invariants for order correctness, zero-Postgres-write location ingestion, horizontal SSE tracking fan-out via Redis Pub/Sub, and grounded tool-calling AI support with deterministic fallback.

---

## 1. System Diagram

```mermaid
flowchart LR
    C[Customer / Test Harness] -->|REST + SSE| API[Spring Boot API]
    R[Rider / Simulator] -->|5s Location Pings| API
    REST[Restaurant] -->|Order Status Updates| API
    PAY[Payment Provider] -->|HMAC Webhook| API
    API -->|OpenAI-Compatible Tool Calls| GROQ[Groq LLM API]

    subgraph App["Tomato Backend (Modular Monolith)"]
        API --> RL[bonus: RateLimitFilter]
        RL --> AUTH[auth: JWT HS256 + RBAC]
        AUTH --> ORD[order: State Machine + Idempotency]
        AUTH --> LOC[location: Redis GEO + 60s Sweeper]
        AUTH --> PAYM[payment: Raw-Body HMAC Verification]
        AUTH --> SUP[support: Groq Tool Calling + Fallback]
        AUTH --> TRK[tracking: SSE Gateway]
        AUTH --> BON[bonus: Surge + 2-Order Batching]
        AUTH --> EVAL[eval: Flag-Gated Test Hooks]
        DISP[dispatch: SKIP LOCKED Worker + 30s Timeout Sweeper]
    end

    ORD -->|TX + Outbox Row| PG[(PostgreSQL 16)]
    PAYM -->|Idempotent Event| PG
    DISP -->|FOR UPDATE SKIP LOCKED| PG
    LOC -->|Pipeline GEOADD + ZADD + HSET| RD[(Redis 7)]
    DISP -->|GEOSEARCH + ZMSCORE| RD
    TRK <-->|Pub/Sub order:track:*| RD
    RL -->|Lua Fixed Window| RD
    SUP -->|Read-Only Tools| PG
    SUP -->|Live Rider Loc| RD
```

### Dispatch & Acceptance Flow

```mermaid
sequenceDiagram
    participant Rest as Restaurant
    participant Ord as OrderService
    participant PG as PostgreSQL
    participant W as DispatchWorker / Sweeper
    participant RD as Redis (GEO/ZSET)
    participant R as Rider

    Rest->>Ord: POST /api/orders/:id/status (READY)
    Ord->>PG: TX: update order READY + insert dispatch_jobs (PENDING)
    loop Every 1s
        W->>PG: SELECT ... FOR UPDATE SKIP LOCKED (dispatch_jobs)
        W->>RD: GEOSEARCH riders:geo + ZMSCORE riders:last_seen
        W->>PG: Insert dispatch_offers (PENDING, expires_at = +30s)
    end
    R->>PG: POST /api/riders/:id/offers/:offerId/accept
    Note over R,PG: Lock order: dispatch_offers -> riders -> orders
    PG-->>R: Atomic accept (updates active_order_count & assigned_rider_id)
    Note over W,PG: If 30s passes, TimeoutSweeper marks EXPIRED & re-enqueues job
```

---

## 2. Data Model

### PostgreSQL Schema (`V1__init.sql`)

```mermaid
erDiagram
    users ||--o{ restaurants : owns
    users ||--o| riders : has_profile
    users ||--o{ orders : places
    users ||--o{ idempotency_keys : owns
    users ||--o{ order_status_history : acts_on
    restaurants ||--o{ orders : fulfills
    riders ||--o{ orders : assigned_to
    riders ||--o{ dispatch_offers : receives
    orders ||--o{ order_items : contains
    orders ||--o{ order_status_history : logs
    orders ||--o{ dispatch_jobs : enqueues
    orders ||--o{ dispatch_offers : generates
    orders ||--o{ payment_events : receives

    users {
        uuid id PK
        varchar email UK
        varchar password_hash
        varchar role "CUSTOMER|RESTAURANT|RIDER|ADMIN"
        timestamptz created_at
    }
    restaurants {
        uuid id PK
        uuid owner_user_id FK
        varchar name
        double lat
        double lng
    }
    riders {
        uuid id PK
        uuid user_id UK,FK
        int capacity "CHECK > 0"
        int active_order_count "CHECK 0..capacity"
        varchar status "ONLINE|OFFLINE"
        double last_lat
        double last_lng
        timestamptz last_seen_at
    }
    orders {
        uuid id PK
        uuid customer_id FK
        uuid restaurant_id FK
        uuid assigned_rider_id FK
        varchar status "PLACED..DELIVERED|CANCELLED"
        varchar payment_status "PENDING|SUCCEEDED|FAILED"
        numeric total
        double pickup_lat
        double pickup_lng
        double delivery_lat
        double delivery_lng
        timestamptz estimated_delivery_at
        bigint version
    }
    order_items {
        uuid id PK
        uuid order_id FK
        varchar name
        int quantity
        numeric unit_price
    }
    order_status_history {
        uuid id PK
        uuid order_id FK
        varchar from_status
        varchar to_status
        uuid actor_user_id FK
        varchar reason
        timestamptz created_at
    }
    idempotency_keys {
        uuid user_id PK,FK
        varchar idempotency_key PK
        varchar request_hash
        uuid order_id FK
        int status_code
        text response_json
    }
    dispatch_jobs {
        uuid id PK
        uuid order_id FK
        varchar status "PENDING|PROCESSING|DONE|EXHAUSTED|CANCELLED"
        int attempt_count
        timestamptz next_run_at
        timestamptz locked_at
    }
    dispatch_offers {
        uuid id PK
        uuid order_id FK
        uuid rider_id FK
        varchar status "PENDING|ACCEPTED|EXPIRED|REJECTED|CANCELLED"
        double distance_meters
        timestamptz expires_at
        timestamptz responded_at
    }
    payment_events {
        varchar event_id PK
        uuid order_id FK
        varchar event_type
        numeric amount
        text payload_json
        bigint signature_timestamp
    }
```

### Database-Level Invariants

| Invariant | Enforcement Mechanism |
|---|---|
| At most one active dispatch job per order | Partial unique index `uq_dispatch_jobs_active_order` on `dispatch_jobs (order_id) WHERE status IN ('PENDING', 'PROCESSING')` |
| At most one pending offer per order | Partial unique index `uq_dispatch_offers_pending_order` on `dispatch_offers (order_id) WHERE status = 'PENDING'` |
| Never assign two riders to the same order | Partial unique index `uq_dispatch_offers_accepted_order` on `dispatch_offers (order_id) WHERE status = 'ACCEPTED'` |
| Never exceed rider capacity | `CHECK (active_order_count >= 0 AND active_order_count <= capacity)` on `riders` |
| Idempotent order creation | Composite primary key `(user_id, idempotency_key)` + `request_hash` check on `idempotency_keys` |
| Idempotent payment webhooks | Primary key `event_id` on `payment_events` with `INSERT ... ON CONFLICT DO NOTHING` |
| Deadlock-free offer acceptance | Strict lock ordering inside transaction: `dispatch_offers` → `riders` → `orders` (`FOR UPDATE`) |

### Redis Data Structures

| Key / Channel | Type | Purpose |
|---|---|---|
| `riders:geo` | `GEO` | Live coordinates (`lng`, `lat`) of online riders for `GEOSEARCH` within dispatch radius |
| `riders:last_seen` | `ZSET` | Maps `riderId` → epoch millis of last ping; batch-checked with `ZMSCORE` and pruned after 60s by `RiderOfflineSweeper` |
| `rider:state:{riderId}` | `HASH` | Latest `lat`, `lng`, `speed_kmh`, `heading`, `updated_at` with TTL ≥ 120s (`max(120, 2 * offlineAfterSeconds)`) |
| `order:track:{orderId}` | `Pub/Sub` | Broadcasts `status`, `assignment`, and `location` + ETA events to all SSE gateway instances |
| `ratelimit:{bucket}:{subject}` | `STRING` | Atomic Lua `INCR` + `EXPIRE` 60s fixed-window counter (`api` = 300 RPM, `support` = 20 RPM by default) |

---

## 3. Security & Access Control

- **Authentication:** Stateless HS256 JWTs (`JwtService`, Spring Security OAuth2 Resource Server). Self-registration as `ADMIN` is blocked.
- **Public allowlist (`SecurityConfig`):** `/actuator/health/**`, `/actuator/info`, `/docs/**`, `/swagger-ui/**`, `/v3/api-docs/**`, `/api/auth/register`, `/api/auth/login`, `/api/payments/webhook`, and `/api/eval/actors` (only when `EVAL_HOOKS_ENABLED=true`). Everything else — including `/` — returns `401`.
- **Role / ownership enforcement:**
  - Order transitions (`POST /api/orders/:id/status`) strictly check role + ownership (`RESTAURANT` for `ACCEPTED`/`READY`, assigned `RIDER` for `PICKED_UP`/`DELIVERED`).
  - Rider location writes/reads (`POST`/`GET /api/riders/:id/location`) verify the JWT `rider_id` claim matches `:id` (or `ADMIN`).
  - SSE tracking (`GET /api/orders/:id/track`) accepts `?token=<jwt>` strictly for browser `EventSource` compatibility and enforces customer/restaurant/assigned-rider ownership.
  - AI support tools (`SupportTools`) enforce ownership on every tool invocation, preventing cross-customer data leaks even if the LLM hallucinates another order ID.
- **Webhook verification:** Constant-time HMAC-SHA256 (`MessageDigest.isEqual`) over the exact raw request bytes (`@RequestBody byte[]`) with a ±300s timestamp replay window.

---

## 4. Key Trade-Offs

| Decision | Benefit | Trade-Off / Mitigation |
|---|---|---|
| **Modular monolith** instead of microservices | Zero inter-service latency, atomic DB transactions across orders/dispatch/payments, simple single-container Render deploy | Modules share one JVM and DB pool; clean package boundaries allow splitting `dispatch` or `tracking` later if needed |
| **PostgreSQL `FOR UPDATE SKIP LOCKED` outbox** instead of Kafka/RabbitMQ | Zero extra infrastructure cost, transactional consistency between order state changes and job enqueue, durable retries | Polling every 1s adds minor latency (≤1s) and DB load at very high throughput; acceptable for target scale |
| **Redis-only 5s location pings** instead of writing to Postgres | Eliminates write amplification (100 riders = 20 writes/s in a single Redis pipeline, zero Postgres writes per ping) | No historical GPS breadcrumb trail in Postgres; if Redis restarts without persistence, riders appear offline until their next ping (~5s) |
| **SSE + Redis Pub/Sub** instead of WebSockets | Simpler unidirectional push over standard HTTP, works through reverse proxies (`X-Accel-Buffering: no`), trivial horizontal fan-out | Client cannot send upstream frames over the same socket (not needed here since riders ping via REST); browser `EventSource` requires `?token=` query param |
| **Deterministic `DelayReasonClassifier` + Groq tool calling + fallback** | Zero hallucinated statuses, guaranteed baseline response even if `AI_API_KEY` is missing, rate-limited, or Groq is down | Adds a baseline DB/Redis read before calling the LLM; fallback text is less conversational than the LLM response |
| **Lua fixed-window rate limiter (fail-open)** | Atomic in Redis with 1 round-trip; protects Groq quota (`20 RPM` on `/api/support/ask`) without breaking traffic during transient Redis blips | Fixed window allows up to 2× burst across minute boundary; acceptable for quota protection |
| **Single-region Render free tier (`singapore`)** | Zero hosting cost, private-network Internal URLs to Postgres and Redis in the same region | Free web service spins down after ~15 min of inactivity (~30–60s cold start on first request) |
| **Eval hook flag (`EVAL_HOOKS_ENABLED`)** | Lets automated grading scripts and `scripts/simulator.py` provision actors in one call without seeded passwords | Must be set to `false` in any real production environment to prevent unauthenticated account creation |
