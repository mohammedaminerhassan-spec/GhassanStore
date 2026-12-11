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
