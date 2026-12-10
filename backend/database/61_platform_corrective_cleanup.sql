-- 61_platform_corrective_cleanup.sql
--
-- Corrective cleanup from the full-chain audit (shards 1-3). Every item is
-- idempotent and safe on both freshly-built and long-lived databases:
--
-- 1) Drop indexes with no serving query anywhere in backend/src (grep
--    evidence per index in the audit reports; all are leading-column
--    dead weight paid on every write):
--      idx_products_location            (schema)   lat/lng never filtered
--      idx_products_price               (02)       no ORDER BY price
--      idx_products_merchant_price      (02)       ditto
--      idx_reels_media_metadata         (18)       media_type never filtered
--      idx_analytics_events_lower_type_time (12)   lower() only on INSERT
--      idx_reuse_family                 (19)       reuse read by token_hash
--      idx_messages_thumbnail_url       (17)       only BitmapOr candidate
--      idx_products_category_likes      (32)       category feeds order by date
--      idx_reels_views                  (21)       no ORDER BY views_count
--      idx_payments_refunded            (30)       'refunded' never queried
--      idx_calls_status                 (21)       sweeps use ring partial idx
--      idx_reels_created                (32)       served by 37/44 instead
--      idx_products_moderation_status   (23)       served by 37 partial indexes
--      idx_reels_moderation_status      (22)       ditto
-- 2) Drop the duplicate payments amount CHECK (chk_payments_amount from 03
--    duplicates chk_amount_non_negative from 02).
-- 3) Unconditionally VALIDATE the NOT VALID-era constraints (30/36 pattern
--    could silently stay NOT VALID forever after one failed VALIDATE).
--    chk_merchants_fcm_platform is skipped: its column was dropped in 56.
-- 4) Resync conversations.last_seq forward (24's renumber DO could leave
--    last_seq below already-issued conversation_seq values; the app
--    allocator would then re-issue a taken seq). Only lagging rows move.
-- 5) Float-safe rating sweep for the fabricated 4.8 default (52), using a
--    double-precision comparison so the float4 literal cannot miss.
-- 6) Drop the stale zero-arg cleanup_expired_refresh_tokens() overload from
--    13 (26 added the batched (integer) form; the old body did unbounded
--    DELETEs and was only reachable via 16's pg_cron schedule).
-- 7) Unschedule the pg_cron gs_cleanup_tokens job if pg_cron exists
--    (superseded by the 26 maintenance dispatcher; Neon has no pg_cron).
--
-- No transaction block: DROP INDEX CONCURRENTLY at the top must autocommit.

DROP INDEX CONCURRENTLY IF EXISTS idx_products_location;
DROP INDEX CONCURRENTLY IF EXISTS idx_products_price;
DROP INDEX CONCURRENTLY IF EXISTS idx_products_merchant_price;
DROP INDEX CONCURRENTLY IF EXISTS idx_reels_media_metadata;
DROP INDEX CONCURRENTLY IF EXISTS idx_analytics_events_lower_type_time;
DROP INDEX CONCURRENTLY IF EXISTS idx_reuse_family;
DROP INDEX CONCURRENTLY IF EXISTS idx_messages_thumbnail_url;
DROP INDEX CONCURRENTLY IF EXISTS idx_products_category_likes;
DROP INDEX CONCURRENTLY IF EXISTS idx_reels_views;
DROP INDEX CONCURRENTLY IF EXISTS idx_payments_refunded;
DROP INDEX CONCURRENTLY IF EXISTS idx_calls_status;
DROP INDEX CONCURRENTLY IF EXISTS idx_reels_created;
DROP INDEX CONCURRENTLY IF EXISTS idx_products_moderation_status;
DROP INDEX CONCURRENTLY IF EXISTS idx_reels_moderation_status;

BEGIN;

ALTER TABLE payments DROP CONSTRAINT IF EXISTS chk_payments_amount;

ALTER TABLE products VALIDATE CONSTRAINT chk_products_moderation_status;
ALTER TABLE reels VALIDATE CONSTRAINT chk_reels_moderation_status;
ALTER TABLE orders VALIDATE CONSTRAINT chk_orders_status;
ALTER TABLE subscriptions VALIDATE CONSTRAINT chk_subscriptions_status;
ALTER TABLE payments VALIDATE CONSTRAINT chk_payments_status;

UPDATE conversations c
   SET last_seq = (SELECT COALESCE(MAX(m.conversation_seq), 0)
                     FROM messages m
                    WHERE m.conversation_id = c.id)
 WHERE c.last_seq < COALESCE((SELECT MAX(m.conversation_seq)
                                 FROM messages m
                                WHERE m.conversation_id = c.id), 0);

UPDATE products SET rating = 0
 WHERE rating::double precision = 4.8::double precision AND likes = 0;

DROP FUNCTION IF EXISTS cleanup_expired_refresh_tokens();

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pg_cron') THEN
        BEGIN
            PERFORM cron.unschedule('gs_cleanup_tokens');
        EXCEPTION WHEN OTHERS THEN
            RAISE NOTICE '61: gs_cleanup_tokens unschedule skipped (%)', SQLERRM;
        END;
    END IF;
END $$;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (61)
ON CONFLICT (version) DO NOTHING;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_class WHERE relname IN (
        'idx_products_location','idx_products_price','idx_products_merchant_price',
        'idx_reels_media_metadata','idx_analytics_events_lower_type_time','idx_reuse_family',
        'idx_messages_thumbnail_url','idx_products_category_likes','idx_reels_views',
        'idx_payments_refunded','idx_calls_status','idx_reels_created',
        'idx_products_moderation_status','idx_reels_moderation_status') AND relkind = 'i') THEN
        RAISE EXCEPTION '61_platform_corrective_cleanup: a targeted index still exists';
    END IF;
    IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_payments_amount') THEN
        RAISE EXCEPTION '61_platform_corrective_cleanup: duplicate chk_payments_amount still exists';
    END IF;
    IF EXISTS (SELECT 1 FROM pg_constraint WHERE NOT convalidated AND connamespace = 'public'::regnamespace) THEN
        RAISE EXCEPTION '61_platform_corrective_cleanup: NOT VALID constraints remain';
    END IF;
    RAISE NOTICE '61_platform_corrective_cleanup: corrective cleanup complete';
END $$;

COMMIT;
