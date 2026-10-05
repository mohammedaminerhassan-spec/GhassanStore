-- 12_backend_p0_indexes.sql
-- P0 load fixes from backend audit:
-- 1) push_tokens 90-day sweep (main.cc, every 300s) seq-scanned without index.
-- 2) analytics dashboard filters lower(event_type) which kills the plain
--    (event_type, event_at) index — functional index restores index scans.

CREATE INDEX IF NOT EXISTS idx_push_tokens_last_seen ON push_tokens(last_seen_at);

CREATE INDEX IF NOT EXISTS idx_analytics_events_lower_type_time
    ON analytics_events(lower(event_type), event_at DESC);
