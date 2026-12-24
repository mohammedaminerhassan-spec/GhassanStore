-- =============================================================================
-- 0005_commerce_analytics.sql
-- Orders, subscriptions, payments, and analytics events.
-- =============================================================================

-- Note: unit_price/total_price are DOUBLE PRECISION to match Rust sqlx f64 binds.
CREATE TABLE orders (
    id              TEXT PRIMARY KEY,
    buyer_id        TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    merchant_id     TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    product_id      TEXT NOT NULL REFERENCES products(id) ON DELETE RESTRICT,
    quantity        INTEGER NOT NULL CHECK (quantity BETWEEN 1 AND 999),
    unit_price      DOUBLE PRECISION NOT NULL CHECK (unit_price >= 0),
    total_price     DOUBLE PRECISION NOT NULL CHECK (total_price >= 0),
    currency        TEXT NOT NULL DEFAULT 'MAD',
    status          TEXT NOT NULL DEFAULT 'pending'
        CHECK (status IN ('pending', 'confirmed', 'shipped', 'delivered', 'cancelled')),
    idempotency_key TEXT NOT NULL DEFAULT '',
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX ux_orders_idempotency
    ON orders (buyer_id, idempotency_key) WHERE idempotency_key <> '';
CREATE INDEX idx_orders_buyer_cursor ON orders (buyer_id, created_at DESC, id DESC);
CREATE INDEX idx_orders_merchant_cursor ON orders (merchant_id, created_at DESC, id DESC);
CREATE INDEX idx_orders_product ON orders (product_id);
CREATE INDEX idx_orders_status_active ON orders (status, created_at DESC)
    WHERE status IN ('pending', 'confirmed', 'shipped');

CREATE TRIGGER trg_orders_updated
    BEFORE UPDATE ON orders FOR EACH ROW EXECUTE FUNCTION update_updated_at();

-- No UNIQUE(user_id, plan_id, status): dropped in legacy migration 36 so users
-- can cancel and re-subscribe to the same plan.
CREATE TABLE subscriptions (
    id              TEXT PRIMARY KEY,
    user_id         TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    plan_id         TEXT NOT NULL,
    paypal_order_id TEXT,
    status          TEXT NOT NULL DEFAULT 'pending'
        CHECK (status IN ('pending', 'active', 'cancelled', 'expired')),
    started_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at      TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX ux_one_active_subscription_per_user
    ON subscriptions (user_id) WHERE status = 'active';
CREATE UNIQUE INDEX ux_subscriptions_one_pending
    ON subscriptions (user_id) WHERE status = 'pending';
CREATE UNIQUE INDEX ux_subscriptions_paypal_order
    ON subscriptions (paypal_order_id) WHERE paypal_order_id IS NOT NULL;

CREATE TABLE payments (
    id              TEXT PRIMARY KEY,
    user_id         TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    subscription_id TEXT REFERENCES subscriptions(id) ON DELETE SET NULL,
    amount          NUMERIC(12,2) NOT NULL CHECK (amount >= 0),
    currency        TEXT NOT NULL DEFAULT 'USD',
    provider        TEXT NOT NULL DEFAULT 'paypal',
    status          TEXT NOT NULL DEFAULT 'pending'
        CHECK (status IN ('pending', 'completed', 'refunded', 'failed', 'cancelled', 'expired')),
    paypal_event_id TEXT UNIQUE,
    paypal_order_id TEXT UNIQUE,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_payments_user_created ON payments (user_id, created_at DESC);
CREATE INDEX idx_payments_subscription ON payments (subscription_id) WHERE subscription_id IS NOT NULL;
CREATE INDEX idx_payments_completed_revenue
    ON payments (created_at DESC, id) INCLUDE (amount, currency, user_id)
    WHERE status = 'completed';

CREATE TABLE analytics_events (
    id            TEXT PRIMARY KEY,
    event_type    TEXT NOT NULL,
    product_id    TEXT REFERENCES products(id) ON DELETE SET NULL,
    user_id       TEXT REFERENCES merchants(id) ON DELETE SET NULL,
    query         TEXT NOT NULL DEFAULT '',
    results_count INTEGER NOT NULL DEFAULT 0,
    session_id    TEXT NOT NULL DEFAULT '',
    event_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_analytics_events_user_time ON analytics_events (user_id, event_at DESC);
CREATE INDEX idx_analytics_events_type_time ON analytics_events (event_type, event_at DESC);
