-- Refresh-token reuse tombstones must remember which family they came from.
--
-- Previously, when a replayed refresh token hit its tombstone, the server
-- looked up the family with "SELECT family_id FROM refresh_tokens WHERE
-- user_id=$1 LIMIT 1" and killed whatever family came back first. For a user
-- signed in on two devices that revokes the innocent device's family and lets
-- the attacker's rotated token survive. The tombstone now carries the family
-- it was minted in, so revocation is exact.

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
         WHERE table_name = 'refresh_token_reuse'
           AND column_name = 'family_id'
    ) THEN
        ALTER TABLE refresh_token_reuse ADD COLUMN family_id TEXT;
    END IF;
END
$$;

CREATE INDEX IF NOT EXISTS idx_reuse_family
  ON refresh_token_reuse(family_id)
  WHERE family_id IS NOT NULL;

INSERT INTO schema_migrations (version) VALUES (19) ON CONFLICT (version) DO NOTHING;

DO $$ BEGIN
    RAISE NOTICE '19_refresh_reuse_family applied: reuse tombstones carry family_id';
END $$;