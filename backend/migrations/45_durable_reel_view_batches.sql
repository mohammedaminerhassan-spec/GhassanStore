ALTER TABLE reels
    ADD COLUMN IF NOT EXISTS views_last_batch_seq BIGINT NOT NULL DEFAULT 0;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

INSERT INTO schema_migrations (version) VALUES (45)
ON CONFLICT (version) DO NOTHING;
