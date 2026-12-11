ALTER TABLE products ALTER COLUMN rating SET DEFAULT 0;
UPDATE products SET rating = 0 WHERE rating = 4.8 AND likes = 0;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (52)
ON CONFLICT (version) DO NOTHING;
