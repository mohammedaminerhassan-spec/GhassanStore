-- GhassanStore — 04_repair.sql (production repair migration, idempotent)
-- Applies audit-repair findings. All statements are IF NOT EXISTS-guarded and
-- safe to re-run. Run order: 01-schema, 02-hardening, 03-audit, 04-repair.

-- 1. Subscriptions: drop the wrong UNIQUE(user_id,plan_id,status) which allows
--    two different active plans and blocks a second pending order for the same
--    plan (createOrder → 500). The correct guard is the partial unique index
--    for a single active subscription per user (created in 03; re-ensured here).
ALTER TABLE IF EXISTS subscriptions
    DROP CONSTRAINT IF EXISTS subscriptions_user_id_plan_id_status_key;
DROP INDEX IF EXISTS ux_one_active_subscription_per_user;
CREATE UNIQUE INDEX IF NOT EXISTS ux_one_active_subscription_per_user
    ON subscriptions (user_id) WHERE status = 'active';

-- 2. Comment length bound (DoS guard, matches API 2000-char validation).
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_comment_text_len') THEN
        ALTER TABLE comments ADD CONSTRAINT chk_comment_text_len
            CHECK (char_length(comment_text) BETWEEN 1 AND 2000);
    END IF;
END $$;

-- 3. Call duration sanity.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_calls_duration') THEN
        ALTER TABLE calls ADD CONSTRAINT chk_calls_duration
            CHECK (duration_seconds IS NULL OR duration_seconds >= 0);
    END IF;
END $$;

-- 4. Refresh-token hygiene: index for expiry sweeps + a reusable cleanup
--    function operators can schedule (pg_cron or external scheduler).
CREATE INDEX IF NOT EXISTS idx_refresh_tokens_expires ON refresh_tokens (expires_at);
CREATE OR REPLACE FUNCTION cleanup_expired_refresh_tokens() RETURNS bigint AS $$
DECLARE n bigint;
BEGIN
    DELETE FROM refresh_tokens WHERE expires_at < NOW() - INTERVAL '30 days';
    GET DIAGNOSTICS n = ROW_COUNT;
    RETURN n;
END $$ LANGUAGE plpgsql;

-- 5. Verification/reset code attempts are already bounded by
--    CHECK (attempts >= 0 AND attempts <= 5) in schema.sql — no change needed.

-- 6. Product discovery view must not surface banned merchants' products.
--    Column list mirrors schema.sql exactly (OR REPLACE forbids changing it).
CREATE OR REPLACE VIEW v_products_full AS
SELECT p.*, m.name AS merchant_verified_name, m.is_verified, m.has_subscription
FROM products p JOIN merchants m ON m.id = p.merchant_id
WHERE p.is_deleted = false AND m.is_banned = false;
