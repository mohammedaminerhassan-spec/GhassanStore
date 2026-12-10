-- 54_perf_indexes_cleanup.sql
-- Append-only follow-up to 33/34/37/40 and the cursor-paginated feed and
-- conversation-list queries in ProductController / ReelController /
-- ConversationController:
--   * drop two indexes that duplicate surviving ones column-for-column
--     (every duplicate is paid for on every write);
--   * add the missing (category, date_added, id) public-feed cursor index
--     (32's idx_products_category_likes leads with likes, so category feeds
--     sort per page);
--   * add conversation-list cursor indexes matching
--     ORDER BY COALESCE(last_message_at,0) DESC, id DESC filtered by
--     either participant (17's user-recent indexes lack the id tiebreak).
-- All statements are idempotent and lock-light (CONCURRENTLY); safe to
-- re-run and safe on partially-migrated databases.

-- NOTE (audit correction): idx_reels_public_feed_cursor is NOT dropped here.
-- Migration 40's index carries the exact moderation_status='approved'
-- predicate the feed queries filter on (ReelController.cc), while 33's
-- surviving index only INCLUDEs the column — the earlier "duplicate" claim
-- was wrong.

DROP INDEX CONCURRENTLY IF EXISTS idx_analytics_events_product_time;

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_category_feed_cursor
    ON products(category, date_added DESC, id DESC)
    WHERE is_deleted = false AND is_visible = true AND moderation_status = 'approved';

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_conversations_user1_cursor
    ON conversations(user1_id, (COALESCE(last_message_at, 0)) DESC, id DESC);

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_conversations_user2_cursor
    ON conversations(user2_id, (COALESCE(last_message_at, 0)) DESC, id DESC);

-- NOTE (audit correction): no likes-ordered index is added here.
-- idx_products_popular (37) already covers (likes DESC, date_added DESC)
-- with the same predicate, and nothing in the backend ever writes
-- products.likes (column is constant 0) — see the DB audit F-05. Decide
-- the product-likes feature (writer + counter) before adding any index.
