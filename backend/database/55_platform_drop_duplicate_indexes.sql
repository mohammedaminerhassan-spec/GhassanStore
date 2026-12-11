DROP INDEX CONCURRENTLY IF EXISTS idx_products_likes_feed;
DROP INDEX CONCURRENTLY IF EXISTS idx_messages_conv_seq;
DROP INDEX CONCURRENTLY IF EXISTS idx_messages_conv;
DROP INDEX CONCURRENTLY IF EXISTS idx_messages_conv_created;
DROP INDEX CONCURRENTLY IF EXISTS idx_conversations_user1_recent;
DROP INDEX CONCURRENTLY IF EXISTS idx_conversations_user2_recent;
DROP INDEX CONCURRENTLY IF EXISTS idx_refresh_hash_expires;
DROP INDEX CONCURRENTLY IF EXISTS idx_analytics_events_product_type_time;
DROP INDEX CONCURRENTLY IF EXISTS idx_media_assets_owner;

DO $$
DECLARE
    r RECORD;
    v_left TEXT := '';
BEGIN
    FOR r IN
        SELECT unnest(ARRAY[
            'idx_products_likes_feed','idx_messages_conv_seq','idx_messages_conv',
            'idx_messages_conv_created','idx_conversations_user1_recent','idx_conversations_user2_recent',
            'idx_refresh_hash_expires','idx_analytics_events_product_type_time','idx_media_assets_owner'
        ]) AS idx
    LOOP
        IF EXISTS (SELECT 1 FROM pg_class c WHERE c.relname = r.idx AND c.relkind = 'i') THEN
            v_left := v_left || r.idx || ' ';
        END IF;
    END LOOP;
    IF v_left <> '' THEN
        RAISE EXCEPTION '55_platform_drop_duplicate_indexes: these duplicate indexes are still present: %', v_left;
    END IF;
    RAISE NOTICE '55_platform_drop_duplicate_indexes: duplicate index set removed';
END $$;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (55)
ON CONFLICT (version) DO NOTHING;
