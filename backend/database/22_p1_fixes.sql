-- =============================================================================
-- 22_p1_fixes.sql
--
-- 1) Call ringing timeout: adds ring_expires_at to detect missed/expired calls.
-- 2) Reel moderation: adds moderation_status column and index to filter unapproved reels.
-- =============================================================================

ALTER TABLE calls
    ADD COLUMN IF NOT EXISTS ring_expires_at TIMESTAMPTZ;

CREATE INDEX IF NOT EXISTS idx_calls_ring_expires_at
    ON calls (ring_expires_at)
    WHERE status = 'ringing';

DROP INDEX CONCURRENTLY IF EXISTS idx_products_title_desc_trgm;

ALTER TABLE reels
    ADD COLUMN IF NOT EXISTS moderation_status TEXT NOT NULL DEFAULT 'approved';

CREATE INDEX IF NOT EXISTS idx_reels_moderation_status
    ON reels (moderation_status)
    WHERE is_deleted = false;

INSERT INTO schema_migrations (version) VALUES (22)
ON CONFLICT (version) DO NOTHING;
