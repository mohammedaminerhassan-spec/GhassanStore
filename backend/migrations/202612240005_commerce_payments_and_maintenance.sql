-- 0070_commerce_maintenance.sql
-- Consolidated forward-only schema. Safe on fresh databases and legacy SQLx 1..65 deployments.
-- =============================================================================
-- 0005_commerce_analytics.sql
-- Orders, subscriptions, payments, and analytics events.
-- =============================================================================

-- Note: unit_price/total_price are DOUBLE PRECISION to match Rust sqlx f64 binds.
CREATE TABLE IF NOT EXISTS orders (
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

CREATE UNIQUE INDEX IF NOT EXISTS ux_orders_idempotency
    ON orders (buyer_id, idempotency_key) WHERE idempotency_key <> '';
CREATE INDEX IF NOT EXISTS idx_orders_buyer_cursor ON orders (buyer_id, created_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_orders_merchant_cursor ON orders (merchant_id, created_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_orders_product ON orders (product_id);
CREATE INDEX IF NOT EXISTS idx_orders_status_active ON orders (status, created_at DESC)
    WHERE status IN ('pending', 'confirmed', 'shipped');

DROP TRIGGER IF EXISTS trg_orders_updated ON orders;
CREATE TRIGGER trg_orders_updated BEFORE UPDATE ON orders FOR EACH ROW EXECUTE FUNCTION update_updated_at();

-- No UNIQUE(user_id, plan_id, status): dropped in legacy migration 36 so users
-- can cancel and re-subscribe to the same plan.
CREATE TABLE IF NOT EXISTS subscriptions (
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

CREATE UNIQUE INDEX IF NOT EXISTS ux_one_active_subscription_per_user
    ON subscriptions (user_id) WHERE status = 'active';
CREATE UNIQUE INDEX IF NOT EXISTS ux_subscriptions_one_pending
    ON subscriptions (user_id) WHERE status = 'pending';
CREATE UNIQUE INDEX IF NOT EXISTS ux_subscriptions_paypal_order
    ON subscriptions (paypal_order_id) WHERE paypal_order_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS payments (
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

CREATE INDEX IF NOT EXISTS idx_payments_user_created ON payments (user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_payments_subscription ON payments (subscription_id) WHERE subscription_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_payments_completed_revenue
    ON payments (created_at DESC, id) INCLUDE (amount, currency, user_id)
    WHERE status = 'completed';

CREATE TABLE IF NOT EXISTS analytics_events (
    id            TEXT PRIMARY KEY,
    event_type    TEXT NOT NULL,
    product_id    TEXT REFERENCES products(id) ON DELETE SET NULL,
    user_id       TEXT REFERENCES merchants(id) ON DELETE SET NULL,
    query         TEXT NOT NULL DEFAULT '',
    results_count INTEGER NOT NULL DEFAULT 0,
    session_id    TEXT NOT NULL DEFAULT '',
    event_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_analytics_events_user_time ON analytics_events (user_id, event_at DESC);
CREATE INDEX IF NOT EXISTS idx_analytics_events_type_time ON analytics_events (event_type, event_at DESC);

ALTER TABLE orders ADD COLUMN IF NOT EXISTS idempotency_key TEXT NOT NULL DEFAULT '';
ALTER TABLE orders ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW();
ALTER TABLE subscriptions ADD COLUMN IF NOT EXISTS paypal_order_id TEXT;
ALTER TABLE subscriptions ADD COLUMN IF NOT EXISTS expires_at TIMESTAMPTZ;
ALTER TABLE payments ADD COLUMN IF NOT EXISTS subscription_id TEXT;
ALTER TABLE payments ADD COLUMN IF NOT EXISTS paypal_event_id TEXT;
ALTER TABLE payments ADD COLUMN IF NOT EXISTS paypal_order_id TEXT;
ALTER TABLE payments ADD COLUMN IF NOT EXISTS provider TEXT NOT NULL DEFAULT 'paypal';
ALTER TABLE payments ADD COLUMN IF NOT EXISTS status TEXT NOT NULL DEFAULT 'pending';
CREATE INDEX IF NOT EXISTS idx_payments_subscription
    ON payments(subscription_id) WHERE subscription_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_subscriptions_one_pending
    ON subscriptions(user_id) WHERE status='pending';
CREATE UNIQUE INDEX IF NOT EXISTS ux_subscriptions_paypal_order
    ON subscriptions(paypal_order_id) WHERE paypal_order_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_one_active_subscription_per_user
    ON subscriptions(user_id) WHERE status='active';
CREATE UNIQUE INDEX IF NOT EXISTS ux_payments_paypal_order_id
    ON payments(paypal_order_id) WHERE paypal_order_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_payments_paypal_event_id
    ON payments(paypal_event_id) WHERE paypal_event_id IS NOT NULL;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname='chk_orders_status') THEN
        ALTER TABLE orders ADD CONSTRAINT chk_orders_status
            CHECK(status IN ('pending','confirmed','shipped','delivered','cancelled')) NOT VALID;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname='chk_subscriptions_status') THEN
        ALTER TABLE subscriptions ADD CONSTRAINT chk_subscriptions_status
            CHECK(status IN ('pending','active','cancelled','expired')) NOT VALID;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname='chk_payments_status') THEN
        ALTER TABLE payments ADD CONSTRAINT chk_payments_status
            CHECK(status IN ('pending','completed','refunded','failed','cancelled','expired')) NOT VALID;
    END IF;
END $$;

-- Legacy DBs may already have these helpers with different signatures/return
-- types; drop by name (any signature) so the functions below can be created.
DO $$
DECLARE r RECORD;
BEGIN
    FOR r IN SELECT p.oid::regprocedure::text AS sig
               FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
              WHERE n.nspname = 'public'
                AND p.proname IN ('expire_stale_subscriptions', 'maintenance_job_claim',
                                  'maintenance_job_finish', 'cleanup_expired_refresh_tokens',
                                  'run_due_maintenance_jobs')
    LOOP
        EXECUTE 'DROP FUNCTION IF EXISTS ' || r.sig;
    END LOOP;
END $$;

CREATE OR REPLACE FUNCTION expire_stale_subscriptions(p_batch_size INTEGER DEFAULT 1000)
RETURNS BIGINT AS $$
DECLARE v_batch INTEGER:=GREATEST(COALESCE(p_batch_size,1000),1); v_rows BIGINT; v_total BIGINT:=0;
BEGIN
    LOOP
        WITH expired AS (
            UPDATE subscriptions SET status='expired'
             WHERE id IN (
                SELECT id FROM subscriptions
                 WHERE status='active' AND expires_at IS NOT NULL AND expires_at<=NOW()
                 ORDER BY expires_at LIMIT v_batch
             ) RETURNING 1
        ) SELECT COUNT(*) INTO v_rows FROM expired;
        v_total:=v_total+v_rows;
        EXIT WHEN v_rows<v_batch;
    END LOOP;
    UPDATE merchants m SET
        has_subscription=EXISTS(
            SELECT 1 FROM subscriptions s WHERE s.user_id=m.id AND s.status='active'
              AND (s.expires_at IS NULL OR s.expires_at>NOW())
        ),
        updated_at=(EXTRACT(EPOCH FROM NOW())*1000)::bigint
    WHERE m.has_subscription IS DISTINCT FROM EXISTS(
        SELECT 1 FROM subscriptions s WHERE s.user_id=m.id AND s.status='active'
          AND (s.expires_at IS NULL OR s.expires_at>NOW())
    );
    RETURN v_total;
END;
$$ LANGUAGE plpgsql;

CREATE TABLE IF NOT EXISTS maintenance_jobs (
    job_name TEXT PRIMARY KEY,
    interval_seconds INTEGER NOT NULL CHECK(interval_seconds>=60),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    last_started_at TIMESTAMPTZ,
    last_finished_at TIMESTAMPTZ,
    last_rows_affected BIGINT NOT NULL DEFAULT 0,
    consecutive_failures INTEGER NOT NULL DEFAULT 0,
    last_error TEXT NOT NULL DEFAULT ''
);
CREATE OR REPLACE FUNCTION maintenance_job_claim(p_name TEXT) RETURNS BOOLEAN AS $$
DECLARE v_claimed BOOLEAN;
BEGIN
    UPDATE maintenance_jobs
       SET last_started_at=NOW()
     WHERE job_name=p_name AND enabled
       AND (last_started_at IS NULL OR last_started_at<NOW()-make_interval(secs=>interval_seconds))
    RETURNING TRUE INTO v_claimed;
    RETURN COALESCE(v_claimed,FALSE);
END;
$$ LANGUAGE plpgsql;
CREATE OR REPLACE FUNCTION maintenance_job_finish(p_name TEXT,p_rows BIGINT DEFAULT 0,p_error TEXT DEFAULT '') RETURNS VOID AS $$
BEGIN
    UPDATE maintenance_jobs SET last_finished_at=NOW(),last_rows_affected=COALESCE(p_rows,0),
        last_error=COALESCE(p_error,''),
        consecutive_failures=CASE WHEN COALESCE(p_error,'')='' THEN 0 ELSE consecutive_failures+1 END
    WHERE job_name=p_name;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION cleanup_expired_refresh_tokens(p_batch_size INTEGER DEFAULT 5000)
RETURNS BIGINT AS $$
DECLARE v_batch INTEGER:=GREATEST(COALESCE(p_batch_size,5000),1); v_rows BIGINT; v_total BIGINT:=0;
BEGIN
    LOOP
        WITH removed AS (
            DELETE FROM refresh_tokens WHERE id IN (
                SELECT id FROM refresh_tokens WHERE expires_at<NOW()-INTERVAL '30 days' LIMIT v_batch
            ) RETURNING 1
        ) SELECT COUNT(*) INTO v_rows FROM removed;
        v_total:=v_total+v_rows;
        EXIT WHEN v_rows<v_batch;
    END LOOP;
    DELETE FROM refresh_token_reuse WHERE consumed_at<NOW()-INTERVAL '30 days';
    RETURN v_total;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION run_due_maintenance_jobs()
RETURNS TABLE(job TEXT,rows_affected BIGINT,outcome TEXT) AS $$
DECLARE r RECORD; v_rows BIGINT; v_error TEXT;
BEGIN
    FOR r IN SELECT job_name FROM maintenance_jobs
              WHERE enabled AND (last_started_at IS NULL OR last_started_at<NOW()-make_interval(secs=>interval_seconds))
              ORDER BY job_name
    LOOP
        IF NOT maintenance_job_claim(r.job_name) THEN CONTINUE; END IF;
        v_rows:=0; v_error:='';
        BEGIN
            CASE r.job_name
                WHEN 'expire_stale_subscriptions' THEN v_rows:=expire_stale_subscriptions(1000);
                WHEN 'cleanup_expired_refresh_tokens' THEN v_rows:=cleanup_expired_refresh_tokens(5000);
                WHEN 'reconcile_denormalized_counters' THEN v_rows:=reconcile_denormalized_counters(500);
                ELSE v_error:='unknown maintenance handler';
            END CASE;
        EXCEPTION WHEN OTHERS THEN v_error:=SQLERRM;
        END;
        PERFORM maintenance_job_finish(r.job_name,v_rows,v_error);
        job:=r.job_name; rows_affected:=v_rows;
        outcome:=CASE WHEN v_error='' THEN 'ok' ELSE 'error' END;
        RETURN NEXT;
    END LOOP;
END;
$$ LANGUAGE plpgsql;

INSERT INTO maintenance_jobs(job_name,interval_seconds,enabled) VALUES
 ('cleanup_expired_refresh_tokens',900,TRUE),
 ('expire_stale_subscriptions',3600,TRUE),
 ('reconcile_denormalized_counters',3600,TRUE)
ON CONFLICT (job_name) DO UPDATE SET interval_seconds=EXCLUDED.interval_seconds,enabled=TRUE;
SELECT expire_stale_subscriptions(1000);
