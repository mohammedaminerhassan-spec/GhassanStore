-- Persist a small, owner-uploaded sample of frames for async Reel visual moderation.
-- The public video stays hidden until text and sampled-frame checks pass.
ALTER TABLE reels
    ADD COLUMN IF NOT EXISTS moderation_frame_urls JSONB NOT NULL DEFAULT '[]'::jsonb;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_moderation_frames_array') THEN
        ALTER TABLE reels ADD CONSTRAINT chk_reels_moderation_frames_array
            CHECK (jsonb_typeof(moderation_frame_urls) = 'array');
    END IF;
END $$;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (42)
ON CONFLICT (version) DO NOTHING;
