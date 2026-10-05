-- 11_analytics_dashboard.sql
-- Merchant dashboard: time-window aggregation over analytics_events.
-- All existing indexes are keyed by (product_id|user_id|event_type, event_at);
-- dashboard queries scan by event_at range alone, so add a dedicated index.

CREATE INDEX IF NOT EXISTS idx_analytics_events_time ON analytics_events(event_at DESC);

-- Orders series for the dashboard (revenue per period, per merchant).
CREATE INDEX IF NOT EXISTS idx_orders_merchant_time ON orders(merchant_id, created_at DESC);
