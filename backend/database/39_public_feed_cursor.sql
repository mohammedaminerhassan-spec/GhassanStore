-- =============================================================================
-- 39_public_feed_cursor.sql
--
-- Partial covering index for the public product feed cursor-based pagination.
--
-- The public feed query pattern:
--   SELECT ... FROM products
--    WHERE is_deleted=false AND is_visible=true AND moderation_status='approved'
--    ORDER BY date_added DESC, id DESC LIMIT :n
--
-- This index matches the predicate exactly so Postgres can use an index-only
-- scan with no extra sort step. Built CONCURRENTLY to avoid write-locking
-- Neon / production Postgres during the build.
-- =============================================================================

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_public_feed_cursor
    ON products (date_added DESC, id DESC)
    WHERE is_deleted=false AND is_visible=true AND moderation_status='approved';

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_class c
          JOIN pg_index i ON i.indexrelid = c.oid
         WHERE c.relname = 'idx_products_public_feed_cursor' AND i.indisvalid
    ) THEN
        RAISE EXCEPTION '39_public_feed_cursor: index missing or invalid — check pg_stat_activity for a concurrent build still running';
    END IF;
    RAISE NOTICE '39_public_feed_cursor: idx_products_public_feed_cursor OK';
END $$;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (39)
ON CONFLICT (version) DO NOTHING;
