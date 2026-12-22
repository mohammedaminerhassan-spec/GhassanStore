ALTER TABLE products
    ADD COLUMN IF NOT EXISTS moderation_claimed_at TIMESTAMPTZ;
CREATE INDEX IF NOT EXISTS idx_products_pending_moderation_lease
    ON products (moderation_claimed_at, created_at, id)
    WHERE is_deleted = false AND is_visible = false AND moderation_status = 'pending';

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (51)
ON CONFLICT (version) DO NOTHING;
