-- Lease each pending Product moderation job so periodic recovery can safely
-- re-queue products whose async moderation was interrupted (restart, pool
-- saturation, provider outage) without invoking the provider multiple times.
-- Mirrors migration 44 for reels; products previously had no recovery sweep
-- and could stay hidden in 'pending' forever.
ALTER TABLE products
    ADD COLUMN IF NOT EXISTS moderation_claimed_at TIMESTAMPTZ;

-- Keep periodic recovery bounded as the pending queue grows.
CREATE INDEX IF NOT EXISTS idx_products_pending_moderation_lease
    ON products (moderation_claimed_at, created_at, id)
    WHERE is_deleted = false AND is_visible = false AND moderation_status = 'pending';

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (51)
ON CONFLICT (version) DO NOTHING;
