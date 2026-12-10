-- 55_platform_drop_duplicate_indexes.sql
--
-- Drops provably redundant indexes (DB audit §3.2A). Every duplicate is paid
-- for on every write, and Neon compute/storage is metered. No transaction
-- block: DROP INDEX CONCURRENTLY cannot run inside one.
--
-- Evidence per index (surviving replacement):
--   idx_products_likes_feed        -> idx_products_popular (37: likes DESC,
--     date_added DESC, same predicate). 54's "no surviving likes index"
--     premise was wrong (audit F-05).
--   idx_messages_conv_seq          -> ordering served by
--     ux_messages_conv_seq_unique (24); unread counts served by
--     idx_messages_unread INCLUDE(sender_id) (48). Message lists order by
--     conversation_seq only (ConversationController).
--   idx_messages_conv              -> same survivors; lists never order by
--     messages.timestamp.
--   idx_messages_conv_created      -> same survivors; the only created_at
--     range read over messages is the admin count, served by
--     idx_messages_created (schema.sql), which is retained.
--   idx_conversations_user1_recent -> idx_conversations_user1_cursor (54):
--     same leading column, and the list query orders by
--     COALESCE(last_message_at,0) DESC, id DESC which only the cursor
--     expression index matches.
--   idx_conversations_user2_recent -> idx_conversations_user2_cursor (54),
--     same reasoning for participant 2.
--   idx_refresh_hash_expires       -> ux_refresh_tokens_token_hash (53):
--     prefix-duplicate; token lookups filter expires_at on the heap row
--     (AuthService). Expiry cleanup uses idx_refresh_tokens_expires.
--   idx_analytics_events_product_type_time -> idx_analytics_events_product_time_desc
--     (37): dashboard joins product_id + event_at range; the dropped index's
--     middle lower(event_type) key breaks range use on event_at anyway.
--   idx_media_assets_owner         -> idx_media_assets_owner_all (50):
--     plain owner_id index covers the partial one (FK SET NULL scan and
--     alive-owner lookups both work through it).
--
-- products.likes caveat: the COLUMN is intentionally kept in this migration.
-- Nothing in the backend writes it today (constant 0), so idx_products_popular
-- ordering is effectively date-ordered — but a product-likes feature decision
-- (writer/counter, or drop column) is pending with the product owners. Until
-- then idx_products_popular remains the likes-ordering index; no new likes
-- index may be added without a writer.
--
-- Idempotent: DROP INDEX CONCURRENTLY IF EXISTS throughout; safe to re-run
-- and safe on databases where some indexes never existed.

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
