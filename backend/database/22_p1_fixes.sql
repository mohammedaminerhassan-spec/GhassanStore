-- Migration 22: P2-2.13 missed-call expiry + P2-2.15 duplicate index cleanup
-- Run once against production. Safe to re-run (IF NOT EXISTS / IF EXISTS guards).

-- P2-2.13: Add ring_expires_at so the backend can mark stale ringing calls as
-- 'missed' without a cron job. The expiry time is set by CallController on
-- INSERT (NOW() + INTERVAL '60 seconds').  An index speeds up the UPDATE query
-- that checks for expired rows on every new call.
ALTER TABLE calls
    ADD COLUMN IF NOT EXISTS ring_expires_at TIMESTAMPTZ;

CREATE INDEX IF NOT EXISTS idx_calls_ring_expires_at
    ON calls (ring_expires_at)
    WHERE status = 'ringing';

-- P2-2.15: Remove the redundant combined GIN index on (title, description).
-- idx_products_title_trgm  covers title   searches (created by 14_fts_backfill).
-- idx_products_desc_trgm   covers description searches (created by 14_fts_backfill).
-- idx_products_title_desc_trgm duplicates both at extra write+storage cost.
-- VERIFY before dropping in production:
--   SELECT indexname, pg_size_pretty(pg_relation_size(indexrelid))
--   FROM pg_indexes JOIN pg_class ON relname = indexname
--   WHERE indexname IN ('idx_products_title_trgm',
--                       'idx_products_desc_trgm',
--                       'idx_products_title_desc_trgm');
DROP INDEX CONCURRENTLY IF EXISTS idx_products_title_desc_trgm;

-- P1-1.6: Add moderation_status to reels for durable moderation tracking
ALTER TABLE reels
    ADD COLUMN IF NOT EXISTS moderation_status TEXT NOT NULL DEFAULT 'approved';

CREATE INDEX IF NOT EXISTS idx_reels_moderation_status
    ON reels (moderation_status)
    WHERE is_deleted = false;
