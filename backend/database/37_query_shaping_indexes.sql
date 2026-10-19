-- 37_query_shaping_indexes.sql
--
-- Indexes that make the hot read paths use the index they are supposed to
-- use. Each one below was a sequential scan or a full sort at the data
-- volumes this project is expected to reach.

-- 1) "Popular products" (AI recommendations / trending).
--
--    The query is
--       SELECT ... FROM products
--        WHERE is_deleted=false AND is_visible=true AND moderation_status='approved'
--        ORDER BY likes DESC, date_added DESC LIMIT 100
--
--    The pre-existing index idx_products_likes_rank is
--       (likes DESC, rating DESC, date_added DESC, id) WHERE is_deleted=false
--    The requested ordering skips `rating`, so that index cannot provide the
--    order and PostgreSQL had to read every qualifying row and sort it
--    (top-N heapsort) on every single request.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_popular
    ON products(likes DESC, date_added DESC, id)
    WHERE is_deleted = false AND is_visible = true AND moderation_status = 'approved';

-- 2) Moderation queue (admin pending products / pending reels).
--
--    `moderation_status <> 'approved'` is not an equality predicate, so the
--    existing (moderation_status) index can only be used as a filter and the
--    ORDER BY created_at DESC still needs a sort. A tiny partial index that
--    already excludes the approved rows satisfies the query directly.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_pending_review
    ON products(created_at DESC)
    WHERE is_deleted = false AND moderation_status <> 'approved';

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_reels_pending_review
    ON reels(created_at DESC)
    WHERE is_deleted = false AND moderation_status <> 'approved';

-- 3) Merchant "my products" list.
--
--    GET /api/v1/products?merchant_id=<me> is a keyset paginated query on
--    (merchant_id, date_added DESC, id DESC). The existing
--    idx_products_merchant_active_date is (merchant_id, date_added DESC)
--    WHERE is_deleted=false - it cannot break ties on id, so the ORDER BY
--    (date_added DESC, id DESC) required an extra sort step.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_merchant_owner_cursor
    ON products(merchant_id, date_added DESC, id DESC)
    WHERE is_deleted = false;

-- 4) Analytics event stream for the merchant dashboard.
--
--    The dashboard joins analytics_events to products and filters on
--    p.merchant_id plus a time range. With a composite index on
--    (product_id, event_at DESC) the planner can use an index-only scan on
--    the event side instead of a heap fetch per event row.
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
