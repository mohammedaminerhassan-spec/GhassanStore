-- =============================================================================
-- 12_backend_p0_indexes.sql
--
-- Performance indexes:
-- 1) Push tokens cleanup / stale sweep query by last_seen_at.
-- 2) Lower-case normalized event type searches on analytics.
-- =============================================================================

CREATE INDEX IF NOT EXISTS idx_push_tokens_last_seen 
    ON push_tokens(last_seen_at);

CREATE INDEX IF NOT EXISTS idx_analytics_events_lower_type_time
    ON analytics_events(lower(event_type), event_at DESC);

INSERT INTO schema_migrations (version) VALUES (12)
ON CONFLICT (version) DO NOTHING;
