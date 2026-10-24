-- Lease each pending Reel moderation job so periodic recovery can safely
-- work through backlogs without invoking the moderation provider multiple times.
ALTER TABLE reels
    ADD COLUMN IF NOT EXISTS moderation_claimed_at TIMESTAMPTZ;
ALTER TABLE reels
    ADD COLUMN IF NOT EXISTS moderation_claim_token UUID;

-- Keep periodic recovery bounded as the pending queue grows.
CREATE INDEX IF NOT EXISTS idx_reels_pending_moderation_lease
    ON reels (moderation_claimed_at, created_at, id)
    WHERE is_deleted = false AND is_visible = false AND moderation_status = 'pending';

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (44)
ON CONFLICT (version) DO NOTHING;
