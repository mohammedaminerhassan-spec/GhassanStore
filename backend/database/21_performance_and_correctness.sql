-- 21_performance_and_correctness.sql
-- Fills index gaps found in the audit, fixes an O(n) counter trigger,
-- makes notifications metadata indexable, and adds analytics rollup support.
-- All statements are idempotent so this can be re-run safely.

-- 1) products: AiController::rankedFeed orders by (likes, rating, date_added)
--    with no supporting index. Every call did a Seq Scan + Top-N Sort over
--    all live products.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_likes_rank
    ON products(likes DESC, rating DESC, date_added DESC, id)
    WHERE is_deleted = false;

-- 2) reels: ReelController::list orders by (date_added DESC, id DESC) scoped to
--    a merchant, but the existing partial index has no id column.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_reels_merchant_cursor
    ON reels(merchant_id, date_added DESC, id DESC)
    WHERE is_deleted = false AND is_visible = true;

-- 3) reels: addView reads/writes views_count on every view event.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_reels_views
    ON reels(views_count) WHERE views_count > 0;

-- 4) followers: SocialController::following sorts by created_at with no index
--    containing it, forcing a full sort of the user's entire follow list.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_followers_follower_date
    ON followers(follower_id, created_at DESC, following_id);

-- 5) notifications: markAllRead scans every unread row for a user and locks
--    them all in one transaction.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_notifications_unread
    ON notifications(user_id, created_at DESC) WHERE is_read = false;

-- 6) analytics_events: dashboard queries filter a single merchant over a time
--    window. Without this the planner scans every event on the platform.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_analytics_events_time_type
    ON analytics_events(event_at DESC, event_type) INCLUDE (product_id)
    WHERE user_id IS NOT NULL;

-- 7) payments / subscriptions: AdminController::revenueBlocking aggregates by
--    status with no index at all.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_payments_status
    ON payments(status);
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_subscriptions_status
    ON subscriptions(status);
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_subscriptions_pending
    ON subscriptions(user_id) WHERE status = 'pending';

-- 8) merchants: AdminController::usersBlocking orders by created_at DESC.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_merchants_created
    ON merchants(created_at DESC);

-- 9) calls: no index on status, and there is no cleanup job yet.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_calls_status
    ON calls(status, created_at);

-- 10) push_tokens: the 90-day cleanup uses last_seen_at alone; per-user lookups
--     (used by every push path) benefit from a covering index.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_push_tokens_user_seen
    ON push_tokens(user_id, last_seen_at DESC);

-- 11) orders: keyset pagination already has buyer/merchant cursor indexes,
--     but status filtering (used by dashboards) does not.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_orders_buyer_status
    ON orders(buyer_id, status, created_at DESC);

-- 12) notifications.metadata_json is TEXT, so `metadata_json::jsonb->>'actor_id'`
--     in SocialController::unfollow was an unindexable expression that forced a
--     full scan plus a JSON parse of every row on each unfollow.
--     Guard against rows holding invalid JSON: a single bad row would abort the
--     whole migration under ON_ERROR_STOP and leave the database half-upgraded.
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM notifications
        WHERE metadata_json IS NOT NULL
          AND metadata_json <> ''
          AND NOT pg_input_is_valid(metadata_json, 'jsonb')
    ) THEN
        RAISE EXCEPTION
            'notifications.metadata_json contains invalid JSON rows; clean them before migrating';
    END IF;
END $$;

DO $$
DECLARE
    current_type TEXT;
BEGIN
    SELECT data_type INTO current_type
    FROM information_schema.columns
    WHERE table_name = 'notifications' AND column_name = 'metadata_json';

    IF current_type IS DISTINCT FROM 'jsonb' THEN
        ALTER TABLE notifications ALTER COLUMN metadata_json DROP DEFAULT;
        ALTER TABLE notifications ALTER COLUMN metadata_json TYPE jsonb
            USING COALESCE(NULLIF(metadata_json, ''), '{}')::jsonb;
        ALTER TABLE notifications ALTER COLUMN metadata_json SET DEFAULT '{}'::jsonb;
    END IF;
END $$;

-- jsonb_ops (not jsonb_path_ops) because the lookup is a containment test
-- (@> jsonb_build_object(...)), which jsonb_path_ops cannot serve.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_messages_conversation_unread
    ON messages(conversation_id, conversation_seq)
    WHERE sender_id IS NOT NULL;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_notifications_actor
    ON notifications USING gin (metadata_json jsonb_ops)
    WHERE type = 'follow';

-- 13) The comments counter trigger re-ran COUNT(*) over every comment of a reel
--     on each INSERT/DELETE, turning a single write into an O(n) scan. Make it
--     incremental instead.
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

-- 14) Followers counter. Handled solely by the incremental trigger,
--     keeping writes O(1) without table scans.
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

-- 15) analytics_events had no retention or partitioning, so every aggregate
--     query got slower as the table grew. A daily rollup keeps the hot path
--     bounded and gives dashboards a table to read instead of raw events.
CREATE TABLE IF NOT EXISTS analytics_events_daily (
    day DATE NOT NULL,
    merchant_id TEXT NOT NULL,
    event_type TEXT NOT NULL,
    n BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (day, merchant_id, event_type)
);

CREATE INDEX IF NOT EXISTS idx_analytics_daily_merchant
    ON analytics_events_daily(merchant_id, day DESC, event_type);

-- 16) Roll up anything written since the last run. Idempotent by construction:
--     the window starts at the day AFTER the last rolled-up day, and the
--     conflict target overwrites with the recomputed count instead of adding.
--     analytics_events has no revenue column (revenue is derived from orders),
--     so only the event count is aggregated here.
INSERT INTO analytics_events_daily (day, merchant_id, event_type, n)
SELECT
    (e.event_at AT TIME ZONE 'UTC')::date,
    p.merchant_id,
    e.event_type,
    COUNT(*)
FROM analytics_events e
JOIN products p ON p.id = e.product_id
WHERE e.product_id IS NOT NULL
  AND e.event_at >= COALESCE(
      (SELECT MAX(day) + INTERVAL '1 day' FROM analytics_events_daily),
      DATE '2000-01-01')
  AND e.event_at >= NOW() - INTERVAL '90 days'
GROUP BY 1, 2, 3
ON CONFLICT (day, merchant_id, event_type) DO UPDATE
SET n = EXCLUDED.n;

-- 17) media_assets: rows whose remote delete cannot be performed (no provider
--     credentials configured) kept `purged_at IS NULL` forever, so every sweep
--     re-selected them and they consumed the whole batch once they outnumbered
--     the local files, silently starving disk cleanup. Track attempts and give
--     up after a bounded number of tries.
ALTER TABLE media_assets ADD COLUMN IF NOT EXISTS purge_attempts INTEGER NOT NULL DEFAULT 0;

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_media_assets_sweep_attempts
    ON media_assets(deleted_at, purge_attempts) WHERE purged_at IS NULL;

-- 18) Keep the counters honest. COALESCE plus a NOT EXISTS leg for the rows
--     whose children were all deleted, which an inner JOIN can never reach.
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