CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_reels_created
    ON reels(created_at) WHERE is_deleted = false;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_analytics_events_product_type_time
    ON analytics_events(product_id, lower(event_type), event_at DESC)
    WHERE product_id IS NOT NULL;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_refresh_family
    ON refresh_tokens(family_id) WHERE family_id IS NOT NULL;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_password_reset_pending
    ON password_reset_tokens(user_id, created_at DESC) WHERE used_at IS NULL;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_email_verification_pending
    ON email_verification_tokens(user_id, created_at DESC) WHERE used_at IS NULL;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_category_likes
    ON products(category, likes DESC, date_added DESC)
    WHERE is_deleted = false AND is_visible = true AND moderation_status = 'approved';
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_subscriptions_status_plan
    ON subscriptions(status, plan_id);

DO $$
DECLARE
    r RECORD;
    v_missing TEXT := '';
BEGIN
    FOR r IN
        SELECT unnest(ARRAY[
            'idx_reels_created',
            'idx_analytics_events_product_type_time',
            'idx_refresh_family',
            'idx_password_reset_pending',
            'idx_email_verification_pending',
            'idx_products_category_likes',
            'idx_subscriptions_status_plan'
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
        RAISE EXCEPTION '32_missing_indexes: these indexes are missing or invalid: %', v_missing;
    END IF;
END $$;

INSERT INTO schema_migrations (version) VALUES (32)
ON CONFLICT (version) DO NOTHING;