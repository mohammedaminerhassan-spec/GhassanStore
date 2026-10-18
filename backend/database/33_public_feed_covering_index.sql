CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_public_cursor
    ON products(date_added DESC, id DESC)
    INCLUDE (title, category, quantity, price, currency, logo_uri, merchant_id, merchant_name, likes, rating)
    WHERE is_deleted = false AND is_visible = true AND moderation_status = 'approved';
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_owner_cursor
    ON products(date_added DESC, id DESC)
    WHERE is_deleted = false;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_reels_public_cursor
    ON reels(date_added DESC, id DESC)
    INCLUDE (video_uri, thumbnail_uri, merchant_id, merchant_name, views_count, likes_count, comments_count, is_visible, moderation_status)
    WHERE is_deleted = false AND is_visible = true;

DO $$
DECLARE
    v_valid BOOLEAN;
BEGIN
    SELECT i.indisvalid INTO v_valid
      FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
     WHERE c.relname = 'idx_products_public_cursor';
    IF v_valid IS NOT TRUE THEN
        RAISE EXCEPTION '33_public_feed_covering_index: idx_products_public_cursor missing or invalid';
    END IF;
    SELECT i.indisvalid INTO v_valid
      FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
     WHERE c.relname = 'idx_reels_public_cursor';
    IF v_valid IS NOT TRUE THEN
        RAISE EXCEPTION '33_public_feed_covering_index: idx_reels_public_cursor missing or invalid';
    END IF;
END $$;

INSERT INTO schema_migrations (version) VALUES (33)
ON CONFLICT (version) DO NOTHING;