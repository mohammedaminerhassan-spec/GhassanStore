-- =============================================================================
-- 15_reels_feed.sql
--
-- Covering indexes for the reels feed and products feed.
-- Note: later migrations (33, 39, 40) refine these into leaner cursor-only indexes
-- after adding moderation status checks.
-- =============================================================================

CREATE INDEX IF NOT EXISTS idx_reels_feed_cover
    ON reels(date_added DESC, id DESC)
    INCLUDE (video_uri, thumbnail_uri, merchant_id, merchant_name, views_count, likes_count, comments_count)
    WHERE is_deleted = false AND is_visible = true;

CREATE INDEX IF NOT EXISTS idx_products_feed_cover
    ON products(date_added DESC, id DESC)
    INCLUDE (title, price, currency, logo_uri, merchant_id, merchant_name, likes, rating)
    WHERE is_deleted = false;

INSERT INTO schema_migrations (version) VALUES (15)
ON CONFLICT (version) DO NOTHING;
