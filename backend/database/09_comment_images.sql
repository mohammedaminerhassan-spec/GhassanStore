ALTER TABLE IF EXISTS comments 
    ADD COLUMN IF NOT EXISTS image_url TEXT NOT NULL DEFAULT '';

CREATE INDEX IF NOT EXISTS idx_comments_reel_ts 
    ON comments(reel_id, timestamp ASC);

INSERT INTO schema_migrations (version) VALUES (9)
ON CONFLICT (version) DO NOTHING;
