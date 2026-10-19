DROP INDEX CONCURRENTLY IF EXISTS idx_merchants_email;
DROP INDEX CONCURRENTLY IF EXISTS idx_products_merchant;
DROP INDEX CONCURRENTLY IF EXISTS idx_products_category;
DROP INDEX CONCURRENTLY IF EXISTS idx_products_date;
DROP INDEX CONCURRENTLY IF EXISTS idx_products_feed_cover;
DROP INDEX CONCURRENTLY IF EXISTS idx_products_visible;
DROP INDEX CONCURRENTLY IF EXISTS idx_products_title_desc_trgm;
DROP INDEX CONCURRENTLY IF EXISTS idx_reels_merchant;
DROP INDEX CONCURRENTLY IF EXISTS idx_reels_active_cursor;
DROP INDEX CONCURRENTLY IF EXISTS idx_reels_feed_cover;
DROP INDEX CONCURRENTLY IF EXISTS idx_followers_follower;
DROP INDEX CONCURRENTLY IF EXISTS idx_followers_pair_cover;
DROP INDEX CONCURRENTLY IF EXISTS idx_conversations_user1;
DROP INDEX CONCURRENTLY IF EXISTS idx_conversations_user2;
DROP INDEX CONCURRENTLY IF EXISTS idx_messages_idempotency_lookup;
DROP INDEX CONCURRENTLY IF EXISTS idx_messages_conversation_unread;
DROP INDEX CONCURRENTLY IF EXISTS idx_comments_reel;
DROP INDEX CONCURRENTLY IF EXISTS idx_reel_likes_reel;
-- idx_reel_likes_user is NOT a duplicate: it is the only index leading with
-- user_id, and reel_likes.user_id is an ON DELETE CASCADE FK to merchants.
-- Dropping it made every merchant deletion sequentially scan the table.
DROP INDEX CONCURRENTLY IF EXISTS idx_push_tokens_user_id;
DROP INDEX CONCURRENTLY IF EXISTS idx_push_tokens_token;
DROP INDEX CONCURRENTLY IF EXISTS idx_auth_identities_provider;
DROP INDEX CONCURRENTLY IF EXISTS idx_refresh_token_hash;
DROP INDEX CONCURRENTLY IF EXISTS idx_calls_channel;
DROP INDEX CONCURRENTLY IF EXISTS idx_calls_caller_created;
DROP INDEX CONCURRENTLY IF EXISTS idx_calls_callee_created;
DROP INDEX CONCURRENTLY IF EXISTS idx_calls_ring_expires;
DROP INDEX CONCURRENTLY IF EXISTS ux_payments_paypal_event;
DROP INDEX CONCURRENTLY IF EXISTS ux_payments_order;
DROP INDEX CONCURRENTLY IF EXISTS idx_subs_user;
DROP INDEX CONCURRENTLY IF EXISTS idx_subscriptions_pending;
DROP INDEX CONCURRENTLY IF EXISTS idx_orders_buyer;
DROP INDEX CONCURRENTLY IF EXISTS idx_orders_merchant;
DROP INDEX CONCURRENTLY IF EXISTS idx_orders_merchant_time;
DROP INDEX CONCURRENTLY IF EXISTS idx_orders_status;
-- idx_analytics_events_user_time is NOT a duplicate either: it is the only index
-- leading with user_id, and analytics_events.user_id is an ON DELETE SET NULL FK
-- to merchants. Without it, deleting a merchant sequentially scans the single
-- largest table in the schema from inside the delete transaction.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_analytics_events_user_time ON analytics_events(user_id, event_at DESC) WHERE user_id IS NOT NULL;
DROP INDEX CONCURRENTLY IF EXISTS idx_analytics_events_time_type;
DROP INDEX CONCURRENTLY IF EXISTS idx_media_assets_alive;
DROP INDEX CONCURRENTLY IF EXISTS idx_media_assets_sweep;
DROP INDEX CONCURRENTLY IF EXISTS idx_conversation_reads_conv_user;
DROP INDEX CONCURRENTLY IF EXISTS idx_password_reset_lookup;

-- Restore the reel_likes FK index dropped by an earlier run of this file.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_reel_likes_user ON reel_likes(user_id);

DO $$
DECLARE
    r RECORD;
    v_left TEXT := '';
BEGIN
    FOR r IN
        SELECT unnest(ARRAY[
            'idx_merchants_email','idx_products_merchant','idx_products_category','idx_products_date',
            'idx_products_feed_cover','idx_products_visible','idx_products_title_desc_trgm',
            'idx_reels_merchant','idx_reels_active_cursor','idx_reels_feed_cover',
            'idx_followers_follower','idx_followers_pair_cover',
            'idx_conversations_user1','idx_conversations_user2',
            'idx_messages_idempotency_lookup','idx_messages_conversation_unread',
            'idx_comments_reel','idx_reel_likes_reel',
            'idx_push_tokens_user_id','idx_push_tokens_token','idx_auth_identities_provider',
            'idx_refresh_token_hash','idx_calls_channel','idx_calls_caller_created',
            'idx_calls_callee_created','idx_calls_ring_expires',
            'ux_payments_paypal_event','ux_payments_order',
            'idx_subs_user','idx_subscriptions_pending',
            'idx_orders_buyer','idx_orders_merchant','idx_orders_merchant_time','idx_orders_status',
            'idx_analytics_events_time_type',
            'idx_media_assets_alive','idx_media_assets_sweep',
            'idx_conversation_reads_conv_user','idx_password_reset_lookup'
        ]) AS idx
    LOOP
        IF EXISTS (SELECT 1 FROM pg_class c WHERE c.relname = r.idx AND c.relkind = 'i') THEN
            v_left := v_left || r.idx || ' ';
        END IF;
    END LOOP;
    IF v_left <> '' THEN
        RAISE EXCEPTION '34_drop_duplicate_indexes: these duplicate indexes are still present: %', v_left;
    END IF;
    RAISE NOTICE '34_drop_duplicate_indexes: duplicate index set removed';
END $$;

INSERT INTO schema_migrations (version) VALUES (34)
ON CONFLICT (version) DO NOTHING;