CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_popular
    ON products(likes DESC, date_added DESC, id)
    WHERE is_deleted = false AND is_visible = true AND moderation_status = 'approved';
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_pending_review
    ON products(created_at DESC)
    WHERE is_deleted = false AND moderation_status <> 'approved';

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_reels_pending_review
    ON reels(created_at DESC)
    WHERE is_deleted = false AND moderation_status <> 'approved';
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_merchant_owner_cursor
    ON products(merchant_id, date_added DESC, id DESC)
    WHERE is_deleted = false;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_analytics_events_product_time_desc
    ON analytics_events(product_id, event_at DESC)
    WHERE product_id IS NOT NULL;

DO $$
DECLARE
    r RECORD;
    v_missing TEXT := '';
BEGIN
    FOR r IN
        SELECT unnest(ARRAY[
            'idx_products_popular',
            'idx_products_pending_review',
            'idx_reels_pending_review',
            'idx_products_merchant_owner_cursor',
            'idx_analytics_events_product_time_desc'
        ]) AS idx
    LOOP
        IF NOT EXISTS (
            SELECT 1 FROM pg_class c
              JOIN pg_index i ON i.indexrelid = c.oid
             WHERE c.relname = r.idx AND i.indisvalid
        ) THEN
            v_missing := v_missing || r.idx || ' ';
        END IF;
    END LOOP;
    IF v_missing <> '' THEN
        RAISE EXCEPTION '37_query_shaping_indexes: these indexes are missing or invalid: %', v_missing;
    END IF;
END $$;

INSERT INTO schema_migrations (version) VALUES (37)
ON CONFLICT (version) DO NOTHING;
