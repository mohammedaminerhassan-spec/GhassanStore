-- =============================================================================
-- 40_reels_feed_cursor.sql
--
-- Partial covering index for the public Reels feed cursor-based pagination.
--
-- The public reels feed query pattern:
--   SELECT ... FROM reels
--    WHERE is_deleted=false AND is_visible=true AND moderation_status='approved'
--    ORDER BY date_added DESC, id DESC LIMIT :n
--
-- A partial index on exactly this predicate lets Postgres satisfy the ORDER BY
-- with a pure index scan — no heap sort needed. Without it the planner falls
-- back to a sequential scan + top-N sort on every reels page request.
--
-- NOTE: reels.moderation_status was added by migration 22 and must exist
-- before this index can be built. The dependency is enforced by run order.
--
-- CONCURRENTLY avoids holding a write lock during the build.
-- =============================================================================

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_reels_public_feed_cursor
    ON reels (date_added DESC, id DESC)
    WHERE is_deleted=false AND is_visible=true AND moderation_status='approved';

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_class c
          JOIN pg_index i ON i.indexrelid = c.oid
         WHERE c.relname = 'idx_reels_public_feed_cursor' AND i.indisvalid
    ) THEN
        RAISE EXCEPTION '40_reels_feed_cursor: index missing or invalid — check pg_stat_activity for a concurrent build still running';
    END IF;
    RAISE NOTICE '40_reels_feed_cursor: idx_reels_public_feed_cursor OK';
END $$;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (40)
ON CONFLICT (version) DO NOTHING;
