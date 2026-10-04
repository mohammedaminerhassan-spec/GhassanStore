DROP INDEX IF EXISTS idx_products_title_trgm2;
DROP INDEX IF EXISTS idx_products_desc_trgm2;

DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'conversations_user1_id_user2_id_key') THEN
    ALTER TABLE conversations DROP CONSTRAINT conversations_user1_id_user2_id_key;
  END IF;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS ux_conversations_pair ON conversations (LEAST(user1_id, user2_id), GREATEST(user1_id, user2_id));

DROP TABLE IF EXISTS push_devices;
