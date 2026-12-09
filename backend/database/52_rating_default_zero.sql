-- Remove the fabricated 4.8 default rating. Products inserted without an
-- explicit rating inherited 4.8 from the column default (schema.sql) even
-- though the INSERT omits the column, so every new product rendered with a
-- fake 4.8-star rating. Unrated is 0 (matches the API/Android DTO defaults).
ALTER TABLE products ALTER COLUMN rating SET DEFAULT 0;
UPDATE products SET rating = 0 WHERE rating = 4.8 AND likes = 0;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (52)
ON CONFLICT (version) DO NOTHING;
