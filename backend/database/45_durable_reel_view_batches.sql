-- Durable, replay-safe Reel view batching.
-- The sequence is global within Redis, and each Reel stores the last applied
-- sequence. Retried or late workers can therefore never double-apply an older
-- batch after a newer batch has committed.
ALTER TABLE reels
    ADD COLUMN IF NOT EXISTS views_last_batch_seq BIGINT NOT NULL DEFAULT 0;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

INSERT INTO schema_migrations (version) VALUES (45)
ON CONFLICT (version) DO NOTHING;
