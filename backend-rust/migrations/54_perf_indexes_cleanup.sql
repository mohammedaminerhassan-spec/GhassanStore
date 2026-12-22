DROP INDEX IF EXISTS idx_analytics_events_product_time;

CREATE INDEX IF NOT EXISTS idx_products_category_feed_cursor
    ON products(category, date_added DESC, id DESC)
    WHERE is_deleted = false AND is_visible = true AND moderation_status = 'approved';

CREATE INDEX IF NOT EXISTS idx_conversations_user1_cursor
    ON conversations(user1_id, (COALESCE(last_message_at, 0)) DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_conversations_user2_cursor
    ON conversations(user2_id, (COALESCE(last_message_at, 0)) DESC, id DESC);
