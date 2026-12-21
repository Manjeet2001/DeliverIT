-- Tomato Food Delivery Backend - Initial Schema (V1)
-- Enforces core invariants at the database level:
--   1. Never two riders for one order (partial unique indexes on dispatch_offers)
--   2. Never exceed rider capacity (CHECK constraint on riders)
--   3. Idempotent order creation (composite PK on idempotency_keys)
--   4. Idempotent payment webhooks (PK on payment_events.event_id)

CREATE TABLE users (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    email         VARCHAR(255) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    role          VARCHAR(20)  NOT NULL CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN')),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE restaurants (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_user_id UUID             NOT NULL REFERENCES users(id),
    name          VARCHAR(255)     NOT NULL,
    lat           DOUBLE PRECISION NOT NULL CHECK (lat BETWEEN -90 AND 90),
    lng           DOUBLE PRECISION NOT NULL CHECK (lng BETWEEN -180 AND 180),
    created_at    TIMESTAMPTZ      NOT NULL DEFAULT now()
);

CREATE INDEX idx_restaurants_owner ON restaurants (owner_user_id);

CREATE TABLE riders (
    id                 UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id            UUID             NOT NULL UNIQUE REFERENCES users(id),
    capacity           INT              NOT NULL DEFAULT 2 CHECK (capacity > 0),
    active_order_count INT              NOT NULL DEFAULT 0,
    status             VARCHAR(20)      NOT NULL DEFAULT 'OFFLINE' CHECK (status IN ('ONLINE', 'OFFLINE')),
    last_lat           DOUBLE PRECISION,
    last_lng           DOUBLE PRECISION,
    last_seen_at       TIMESTAMPTZ,
    created_at         TIMESTAMPTZ      NOT NULL DEFAULT now(),
    CONSTRAINT chk_rider_capacity CHECK (active_order_count >= 0 AND active_order_count <= capacity)
);

CREATE INDEX idx_riders_status_capacity ON riders (status, active_order_count);

CREATE TABLE orders (
    id                    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    customer_id           UUID             NOT NULL REFERENCES users(id),
    restaurant_id         UUID             NOT NULL REFERENCES restaurants(id),
    assigned_rider_id     UUID             REFERENCES riders(id),
    status                VARCHAR(20)      NOT NULL DEFAULT 'PLACED'
                          CHECK (status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    payment_status        VARCHAR(20)      NOT NULL DEFAULT 'PENDING'
                          CHECK (payment_status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    total                 NUMERIC(12, 2)   NOT NULL CHECK (total >= 0),
    pickup_lat            DOUBLE PRECISION NOT NULL CHECK (pickup_lat BETWEEN -90 AND 90),
    pickup_lng            DOUBLE PRECISION NOT NULL CHECK (pickup_lng BETWEEN -180 AND 180),
    delivery_lat          DOUBLE PRECISION NOT NULL CHECK (delivery_lat BETWEEN -90 AND 90),
    delivery_lng          DOUBLE PRECISION NOT NULL CHECK (delivery_lng BETWEEN -180 AND 180),
    estimated_delivery_at TIMESTAMPTZ,
    cancellation_reason   VARCHAR(500),
    version               BIGINT           NOT NULL DEFAULT 0,
    placed_at             TIMESTAMPTZ      NOT NULL DEFAULT now(),
    accepted_at           TIMESTAMPTZ,
    ready_at              TIMESTAMPTZ,
    picked_up_at          TIMESTAMPTZ,
    delivered_at          TIMESTAMPTZ,
    cancelled_at          TIMESTAMPTZ,
    updated_at            TIMESTAMPTZ      NOT NULL DEFAULT now()
);

CREATE INDEX idx_orders_customer ON orders (customer_id, placed_at DESC);
CREATE INDEX idx_orders_restaurant ON orders (restaurant_id, status);
CREATE INDEX idx_orders_rider_status ON orders (assigned_rider_id, status);

CREATE TABLE order_items (
    id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id   UUID           NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    name       VARCHAR(255)   NOT NULL,
    quantity   INT            NOT NULL CHECK (quantity > 0),
    unit_price NUMERIC(12, 2) NOT NULL CHECK (unit_price >= 0)
);

CREATE INDEX idx_order_items_order ON order_items (order_id);

CREATE TABLE order_status_history (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id      UUID         NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    from_status   VARCHAR(20),
    to_status     VARCHAR(20)  NOT NULL,
    actor_user_id UUID         REFERENCES users(id),
    reason        VARCHAR(500),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_order_status_history_order ON order_status_history (order_id, created_at);

CREATE TABLE idempotency_keys (
    user_id         UUID         NOT NULL REFERENCES users(id),
    idempotency_key VARCHAR(255) NOT NULL,
    request_hash    VARCHAR(64)  NOT NULL,
    order_id        UUID         REFERENCES orders(id),
    status_code     INT          NOT NULL,
    response_json   TEXT         NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, idempotency_key)
);

CREATE TABLE dispatch_jobs (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id      UUID         NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    status        VARCHAR(20)  NOT NULL DEFAULT 'PENDING'
                  CHECK (status IN ('PENDING', 'PROCESSING', 'DONE', 'EXHAUSTED', 'CANCELLED')),
    attempt_count INT          NOT NULL DEFAULT 0,
    next_run_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    locked_at     TIMESTAMPTZ,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_dispatch_jobs_active_order
    ON dispatch_jobs (order_id)
    WHERE status IN ('PENDING', 'PROCESSING');

CREATE INDEX idx_dispatch_jobs_poll
    ON dispatch_jobs (status, next_run_at, created_at);

CREATE TABLE dispatch_offers (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id        UUID             NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    rider_id        UUID             NOT NULL REFERENCES riders(id),
    status          VARCHAR(20)      NOT NULL DEFAULT 'PENDING'
                    CHECK (status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'REJECTED', 'CANCELLED')),
    distance_meters DOUBLE PRECISION,
    expires_at      TIMESTAMPTZ      NOT NULL,
    created_at      TIMESTAMPTZ      NOT NULL DEFAULT now(),
    responded_at    TIMESTAMPTZ
);

-- At most one active PENDING offer per order at any time
CREATE UNIQUE INDEX uq_dispatch_offers_pending_order
    ON dispatch_offers (order_id)
    WHERE status = 'PENDING';

-- Never allow two riders to accept the same order
CREATE UNIQUE INDEX uq_dispatch_offers_accepted_order
    ON dispatch_offers (order_id)
    WHERE status = 'ACCEPTED';

CREATE INDEX idx_dispatch_offers_rider_active
    ON dispatch_offers (rider_id, status, expires_at);

CREATE INDEX idx_dispatch_offers_expiring
    ON dispatch_offers (status, expires_at);

CREATE TABLE payment_events (
    event_id            VARCHAR(255)   PRIMARY KEY,
    order_id            UUID           NOT NULL REFERENCES orders(id),
    event_type          VARCHAR(100)   NOT NULL,
    amount              NUMERIC(12, 2),
    payload_json        TEXT           NOT NULL,
    signature_timestamp BIGINT         NOT NULL,
    received_at         TIMESTAMPTZ    NOT NULL DEFAULT now()
);

CREATE INDEX idx_payment_events_order ON payment_events (order_id);
