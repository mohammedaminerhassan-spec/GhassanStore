-- Compact partial index for the high-volume public product feed.
-- CONCURRENTLY avoids blocking live writes while production rows are indexed.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_public_feed_cursor
    ON products (date_added DESC, id DESC)
    WHERE is_deleted=false AND is_visible=true AND moderation_status='approved';
