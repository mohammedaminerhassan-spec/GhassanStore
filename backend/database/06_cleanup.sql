-- =============================================================================
-- 06_cleanup.sql
--
-- Drops obsolete duplicate indexes, enforces unique constraint on conversation
-- user pairs using LEAST/GREATEST (symmetric matching), and removes dead tables.
-- =============================================================================

DROP INDEX IF EXISTS idx_products_title_trgm2;
DROP INDEX IF EXISTS idx_products_desc_trgm2;

DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'conversations_user1_id_user2_id_key') THEN
    ALTER TABLE conversations DROP CONSTRAINT conversations_user1_id_user2_id_key;
  END IF;
END $$;

-- Merge unordered duplicate conversations (same two users, both orderings)
-- into the newest row, then build the symmetric unique index. Without this,
-- the CREATE UNIQUE INDEX below aborts on databases that already contain
-- duplicate pairs (which migration 02 tolerates by deferring the index).
DO $$
DECLARE
  dup RECORD;
  keeper_max BIGINT;
  moved_count BIGINT;
BEGIN
  FOR dup IN
    WITH ranked AS (
      SELECT id,
             FIRST_VALUE(id) OVER (
               PARTITION BY LEAST(user1_id, user2_id), GREATEST(user1_id, user2_id)
               ORDER BY last_message_at DESC NULLS LAST, created_at DESC, id DESC
             ) AS keeper
      FROM conversations
    )
    SELECT id AS loser, keeper
    FROM ranked
    WHERE id <> keeper
  LOOP
    SELECT COALESCE(MAX(conversation_seq), 0) INTO keeper_max
    FROM messages WHERE conversation_id = dup.keeper;

    WITH numbered AS (
      SELECT id, ROW_NUMBER() OVER (ORDER BY timestamp, id) AS rn
      FROM messages WHERE conversation_id = dup.loser
    )
    UPDATE messages m
    SET conversation_id = dup.keeper,
        conversation_seq = keeper_max + n.rn
    FROM numbered n
    WHERE m.id = n.id;
    GET DIAGNOSTICS moved_count = ROW_COUNT;

    IF EXISTS (SELECT 1 FROM pg_class WHERE relname = 'conversation_reads' AND relkind = 'r') THEN
      INSERT INTO conversation_reads (conversation_id, user_id, last_read_seq, updated_at)
      SELECT dup.keeper, r.user_id, r.last_read_seq, r.updated_at
      FROM conversation_reads r
      WHERE r.conversation_id = dup.loser
      ON CONFLICT (conversation_id, user_id) DO UPDATE
      SET last_read_seq = GREATEST(conversation_reads.last_read_seq, EXCLUDED.last_read_seq),
          updated_at = GREATEST(conversation_reads.updated_at, EXCLUDED.updated_at);
      DELETE FROM conversation_reads WHERE conversation_id = dup.loser;
    END IF;

    UPDATE conversations k
    SET last_message = COALESCE(
          (SELECT message_text FROM messages WHERE conversation_id = dup.keeper ORDER BY timestamp DESC, id DESC LIMIT 1),
          k.last_message),
        last_message_at = COALESCE(
          (SELECT MAX(timestamp) FROM messages WHERE conversation_id = dup.keeper),
          k.last_message_at),
        last_seq = keeper_max + moved_count,
        updated_at = NOW()
    WHERE k.id = dup.keeper;

    DELETE FROM conversations WHERE id = dup.loser;
  END LOOP;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS ux_conversations_pair
    ON conversations (LEAST(user1_id, user2_id), GREATEST(user1_id, user2_id));

DROP TABLE IF EXISTS push_devices;

INSERT INTO schema_migrations (version) VALUES (6)
ON CONFLICT (version) DO NOTHING;
