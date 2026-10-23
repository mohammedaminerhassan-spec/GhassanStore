-- =============================================================================
-- 41_drop_dead_delivery_tables.sql
--
-- Drops obsolete delivery tables (product_deliveries, delivery_companies).
-- These tables were early legacy prototypes not used by any backend controller
-- or application workflow.
-- =============================================================================

DROP TABLE IF EXISTS product_deliveries CASCADE;
DROP TABLE IF EXISTS delivery_companies CASCADE;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

INSERT INTO schema_migrations (version) VALUES (41)
ON CONFLICT (version) DO NOTHING;
