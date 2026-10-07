ALTER TABLE IF EXISTS refresh_tokens
  ADD COLUMN IF NOT EXISTS family_id TEXT;
ALTER TABLE IF EXISTS refresh_tokens
  ADD COLUMN IF NOT EXISTS used_at TIMESTAMPTZ;
ALTER TABLE IF EXISTS refresh_tokens
  ADD COLUMN IF NOT EXISTS replaced_by TEXT;

CREATE TABLE IF NOT EXISTS refresh_token_reuse (
  token_hash TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  consumed_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_reuse_user_time
  ON refresh_token_reuse(user_id, consumed_at DESC);
CREATE INDEX IF NOT EXISTS idx_reuse_consumed
  ON refresh_token_reuse(consumed_at);

UPDATE refresh_tokens
SET family_id = LEFT(token_hash, 32)
WHERE family_id IS NULL;

CREATE OR REPLACE FUNCTION cleanup_expired_refresh_tokens() RETURNS bigint AS $$
DECLARE
  n1 bigint := 0;
  n2 bigint := 0;
BEGIN
  DELETE FROM refresh_tokens WHERE expires_at < NOW() - INTERVAL '30 days';
  GET DIAGNOSTICS n1 = ROW_COUNT;
  DELETE FROM refresh_token_reuse WHERE consumed_at < NOW() - INTERVAL '30 days';
  GET DIAGNOSTICS n2 = ROW_COUNT;
  RETURN n1 + n2;
END;
$$ LANGUAGE plpgsql;

DO $$ BEGIN
  RAISE NOTICE '13_refresh_family applied: family_id + reuse tombstones ready';
END $$;
