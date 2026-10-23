-- =============================================================================
-- 11_analytics_dashboard.sql
--
-- Indexes to speed up timeline event analytics queries and merchant order queries.
-- =============================================================================

CREATE INDEX IF NOT EXISTS idx_analytics_events_time 
    ON analytics_events(event_at DESC);

CREATE INDEX IF NOT EXISTS idx_orders_merchant_time 
    ON orders(merchant_id, created_at DESC);

INSERT INTO schema_migrations (version) VALUES (11)
ON CONFLICT (version) DO NOTHING;
