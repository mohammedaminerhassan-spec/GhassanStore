-- Lease each pending Reel moderation job so periodic recovery can safely
-- work through backlogs without invoking the moderation provider multiple times.
ALTER TABLE reels
    ADD COLUMN IF NOT EXISTS moderation_claimed_at TIMESTAMPTZ;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (44)
ON CONFLICT (version) DO NOTHING;
