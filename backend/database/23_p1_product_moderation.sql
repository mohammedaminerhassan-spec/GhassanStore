-- =============================================================================
-- 23_p1_product_moderation.sql
--
-- Adds is_visible and moderation_status to products for store visibility and AI/admin moderation.
-- =============================================================================

ALTER TABLE IF EXISTS products 
    ADD COLUMN IF NOT EXISTS is_visible BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE IF EXISTS products 
    ADD COLUMN IF NOT EXISTS moderation_status TEXT NOT NULL DEFAULT 'approved';

CREATE INDEX IF NOT EXISTS idx_products_visible 
    ON products(is_deleted, is_visible, date_added DESC);

CREATE INDEX IF NOT EXISTS idx_products_moderation_status 
    ON products(moderation_status) 
    WHERE is_deleted = false;

INSERT INTO schema_migrations (version) VALUES (23)
ON CONFLICT (version) DO NOTHING;
