CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_likes_rank
    ON products(likes DESC, rating DESC, date_added DESC, id)
    WHERE is_deleted = false;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_reels_merchant_cursor
    ON reels(merchant_id, date_added DESC, id DESC)
    WHERE is_deleted = false AND is_visible = true;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_reels_views
    ON reels(views_count) WHERE views_count > 0;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_followers_follower_date
    ON followers(follower_id, created_at DESC, following_id);
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_notifications_unread
    ON notifications(user_id, created_at DESC) WHERE is_read = false;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_analytics_events_time_type
    ON analytics_events(event_at DESC, event_type) INCLUDE (product_id)
    WHERE user_id IS NOT NULL;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_payments_status
    ON payments(status);
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_subscriptions_status
    ON subscriptions(status);
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_subscriptions_pending
    ON subscriptions(user_id) WHERE status = 'pending';
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_merchants_created
    ON merchants(created_at DESC);
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_calls_status
    ON calls(status, created_at);
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_push_tokens_user_seen
    ON push_tokens(user_id, last_seen_at DESC);
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_orders_buyer_status
    ON orders(buyer_id, status, created_at DESC);
DO $$
DECLARE
    current_type TEXT;
    v_bad BIGINT := 0;
    r RECORD;
    v_parsed JSONB;
BEGIN
    SELECT data_type INTO current_type
    FROM information_schema.columns
    WHERE table_schema = 'public'
      AND table_name = 'notifications'
      AND column_name = 'metadata_json';

    IF current_type IS DISTINCT FROM 'jsonb' THEN
        -- Do not cast the entire column until every legacy value has been
        -- checked safely. Bad JSON and valid JSON scalars are left as TEXT
        -- for migration 25 to quarantine and repair.
        FOR r IN
            SELECT metadata_json
            FROM notifications
            WHERE metadata_json IS NOT NULL
              AND metadata_json <> ''
        LOOP
            BEGIN
                v_parsed := r.metadata_json::jsonb;
                IF jsonb_typeof(v_parsed) NOT IN ('object', 'array') THEN
                    v_bad := v_bad + 1;
                END IF;
            EXCEPTION WHEN others THEN
                v_bad := v_bad + 1;
            END;
        END LOOP;

        IF v_bad = 0 THEN
            ALTER TABLE notifications ALTER COLUMN metadata_json DROP DEFAULT;
            ALTER TABLE notifications ALTER COLUMN metadata_json TYPE jsonb
                USING COALESCE(NULLIF(metadata_json, ''), '{}')::jsonb;
            ALTER TABLE notifications ALTER COLUMN metadata_json SET DEFAULT '{}'::jsonb;
        ELSE
            RAISE NOTICE
                'notifications.metadata_json has % invalid/non-object row(s); leaving TEXT for 25_notifications_jsonb_safety.sql',
                v_bad;
        END IF;
    ELSE
        -- Re-running this migration against an already-jsonb column must not
        -- compare jsonb values to a TEXT empty-string literal.
        SELECT count(*) INTO v_bad
        FROM notifications
        WHERE metadata_json IS NOT NULL
          AND jsonb_typeof(metadata_json) NOT IN ('object', 'array');
        IF v_bad > 0 THEN
            RAISE NOTICE
                'notifications.metadata_json has % scalar row(s); migration 25 will quarantine them',
                v_bad;
        END IF;
    END IF;
END $$;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_messages_conversation_unread
    ON messages(conversation_id, conversation_seq)
    WHERE sender_id IS NOT NULL;
-- idx_notifications_actor is created by migration 25 after metadata_json
-- has been safely converted to jsonb (whether or not legacy rows need repair).
CREATE OR REPLACE FUNCTION sync_reel_comments_count() RETURNS TRIGGER AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        UPDATE reels SET comments_count = comments_count + 1 WHERE id = NEW.reel_id;
    ELSE
        UPDATE reels SET comments_count = GREATEST(comments_count - 1, 0) WHERE id = OLD.reel_id;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;
CREATE OR REPLACE FUNCTION sync_merchant_followers_count() RETURNS TRIGGER AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        UPDATE merchants SET followers_count = followers_count + 1 WHERE id = NEW.following_id;
    ELSE
        UPDATE merchants SET followers_count = GREATEST(followers_count - 1, 0) WHERE id = OLD.following_id;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;
CREATE TABLE IF NOT EXISTS analytics_events_daily (
    day DATE NOT NULL,
    merchant_id TEXT NOT NULL,
    event_type TEXT NOT NULL,
    n BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (day, merchant_id, event_type)
);
CREATE INDEX IF NOT EXISTS idx_analytics_daily_merchant
    ON analytics_events_daily(merchant_id, day DESC, event_type);
INSERT INTO analytics_events_daily (day, merchant_id, event_type, n)
SELECT
    (e.event_at AT TIME ZONE 'UTC')::date,
    p.merchant_id,
    e.event_type,
    COUNT(*)
FROM analytics_events e
JOIN products p ON p.id = e.product_id
WHERE e.product_id IS NOT NULL
  AND e.event_at >= NOW() - INTERVAL '90 days'
GROUP BY 1, 2, 3
ON CONFLICT (day, merchant_id, event_type) DO UPDATE
SET n = EXCLUDED.n;
ALTER TABLE media_assets ADD COLUMN IF NOT EXISTS purge_attempts INTEGER NOT NULL DEFAULT 0;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_media_assets_sweep_attempts
    ON media_assets(deleted_at, purge_attempts) WHERE purged_at IS NULL;
UPDATE reels r SET comments_count = COALESCE(c.n, 0)
FROM (SELECT reel_id, COUNT(*) AS n FROM comments GROUP BY reel_id) c
WHERE c.reel_id = r.id AND r.comments_count <> COALESCE(c.n, 0);
UPDATE reels r SET comments_count = 0
WHERE r.comments_count <> 0
  AND NOT EXISTS (SELECT 1 FROM comments c2 WHERE c2.reel_id = r.id);
UPDATE merchants m SET followers_count = COALESCE(c.n, 0)
FROM (SELECT following_id, COUNT(*) AS n FROM followers GROUP BY following_id) c
WHERE c.following_id = m.id AND m.followers_count <> COALESCE(c.n, 0);
UPDATE merchants m SET followers_count = 0
WHERE m.followers_count <> 0
  AND NOT EXISTS (SELECT 1 FROM followers f2 WHERE f2.following_id = m.id);
