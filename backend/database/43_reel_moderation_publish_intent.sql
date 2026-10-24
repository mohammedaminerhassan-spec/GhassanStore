-- Persist the owner's intended visibility while a Reel is hidden for moderation.
-- Existing pending rows are backfilled to false (fail closed): their original intent
-- cannot be reconstructed safely. This backfill must run only once because future
-- pending rows may legitimately have publish intent=true.
ALTER TABLE reels
    ADD COLUMN IF NOT EXISTS moderation_publish_intent BOOLEAN NOT NULL DEFAULT TRUE;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM schema_migrations WHERE version = 43) THEN
        UPDATE reels
        SET moderation_publish_intent = FALSE
        WHERE COALESCE(moderation_status, 'approved') = 'pending'
          AND COALESCE(is_visible, FALSE) = FALSE;

        UPDATE reels
        SET moderation_publish_intent = COALESCE(is_visible, FALSE)
        WHERE COALESCE(moderation_status, 'approved') <> 'pending';

        INSERT INTO schema_migrations (version) VALUES (43)
        ON CONFLICT (version) DO NOTHING;
    END IF;
END $$;
