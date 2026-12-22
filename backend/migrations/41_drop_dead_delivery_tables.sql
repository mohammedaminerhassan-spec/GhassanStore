DROP TABLE IF EXISTS product_deliveries CASCADE;
DROP TABLE IF EXISTS delivery_companies CASCADE;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

INSERT INTO schema_migrations (version) VALUES (41)
ON CONFLICT (version) DO NOTHING;
