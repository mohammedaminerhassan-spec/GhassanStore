-- 59_chat_drop_conversation_presence_columns.sql
--
-- conversations.is_online was never written by any code path (presence
-- comes from the live WebSocket registry), and other_user_name /
-- other_user_avatar were written at insert but never read (the list query
-- joins merchants for the peer's current name/avatar). The backend no
-- longer selects or writes these columns. Drop them.
-- Idempotent: DROP COLUMN IF EXISTS.

ALTER TABLE conversations
    DROP COLUMN IF EXISTS is_online,
    DROP COLUMN IF EXISTS other_user_name,
    DROP COLUMN IF EXISTS other_user_avatar;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_name = 'conversations'
                  AND column_name IN ('is_online','other_user_name','other_user_avatar')) THEN
        RAISE EXCEPTION '59_chat_drop_conversation_presence_columns: a targeted column still exists';
    END IF;
    RAISE NOTICE '59_chat_drop_conversation_presence_columns: presence columns removed';
END $$;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (59)
ON CONFLICT (version) DO NOTHING;
