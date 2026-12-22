CREATE EXTENSION IF NOT EXISTS "pgcrypto";
-- uuid-ossp removed: unused (gen_random_uuid() is core since PG13)
DO $$
DECLARE
    r RECORD;
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_name = 'push_tokens' AND column_name = 'id'
    ) AND NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_name = 'push_tokens' AND column_name = 'user_id'
    ) THEN
        ALTER TABLE push_tokens RENAME COLUMN id TO user_id;
        ALTER TABLE push_tokens ADD COLUMN IF NOT EXISTS device_id UUID DEFAULT gen_random_uuid();
        FOR r IN
            SELECT con.conname
              FROM pg_constraint con
              JOIN pg_class c ON c.oid = con.conrelid
              JOIN pg_namespace n ON n.oid = c.relnamespace
             WHERE c.relname = 'push_tokens'
               AND n.nspname = current_schema()
               AND con.contype = 'p'
        LOOP
            EXECUTE format('ALTER TABLE push_tokens DROP CONSTRAINT %I', r.conname);
        END LOOP;
        UPDATE push_tokens SET device_id = gen_random_uuid() WHERE device_id IS NULL;
        IF EXISTS (SELECT 1 FROM push_tokens WHERE device_id IS NULL) THEN
            RAISE EXCEPTION '03_audit_hardening: push_tokens.device_id is still NULL, cannot add the primary key';
        END IF;
        ALTER TABLE push_tokens ALTER COLUMN device_id SET NOT NULL;
        ALTER TABLE push_tokens ADD PRIMARY KEY (device_id);
    END IF;
END $$;
CREATE TABLE IF NOT EXISTS push_devices (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    token TEXT NOT NULL UNIQUE,
    platform TEXT NOT NULL DEFAULT 'android',
    app_version TEXT DEFAULT '',
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE(user_id, token)
);
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'push_tokens') THEN
        IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name = 'push_tokens' AND column_name = 'user_id') THEN
            ALTER TABLE push_tokens ADD COLUMN user_id TEXT;
            UPDATE push_tokens SET user_id = id WHERE user_id IS NULL;
        END IF;
        IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name = 'push_tokens' AND column_name = 'last_seen_at') THEN
            ALTER TABLE push_tokens ADD COLUMN last_seen_at TIMESTAMPTZ NOT NULL DEFAULT NOW();
        END IF;
    END IF;
END $$;
CREATE INDEX IF NOT EXISTS idx_push_tokens_user_id ON push_tokens(user_id);
CREATE INDEX IF NOT EXISTS idx_push_tokens_token ON push_tokens(token);
CREATE TABLE IF NOT EXISTS auth_identities (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    provider TEXT NOT NULL CHECK (provider IN ('email','google','facebook')),
    provider_subject TEXT NOT NULL,
    email TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE(provider, provider_subject)
);
CREATE INDEX IF NOT EXISTS idx_auth_identities_user ON auth_identities(user_id);
CREATE INDEX IF NOT EXISTS idx_auth_identities_provider ON auth_identities(provider, provider_subject);
DO $$
BEGIN
    UPDATE subscriptions
    SET status = 'cancelled'
    WHERE status = 'active'
      AND id NOT IN (
          SELECT DISTINCT ON (user_id) id
          FROM subscriptions
          WHERE status = 'active'
          ORDER BY user_id, created_at DESC
      );
END $$;
CREATE UNIQUE INDEX IF NOT EXISTS ux_one_active_subscription_per_user
ON subscriptions(user_id)
WHERE status = 'active';
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'chk_calls_call_type'
    ) THEN
        ALTER TABLE calls ADD CONSTRAINT chk_calls_call_type CHECK (call_type IN ('voice','video'));
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'chk_calls_status'
    ) THEN
        ALTER TABLE calls ADD CONSTRAINT chk_calls_status CHECK (status IN ('ringing','accepted','declined','ended','failed','missed'));
    END IF;
END $$;
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'chk_payments_amount'
    ) THEN
        ALTER TABLE payments ADD CONSTRAINT chk_payments_amount CHECK (amount >= 0);
    END IF;
END $$;
CREATE UNIQUE INDEX IF NOT EXISTS ux_merchants_email_ci ON merchants (lower(email)) WHERE email IS NOT NULL AND email <> '';
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='duration_seconds') THEN ALTER TABLE messages ADD COLUMN duration_seconds INTEGER NOT NULL DEFAULT 0; END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='file_name') THEN ALTER TABLE messages ADD COLUMN file_name TEXT NOT NULL DEFAULT ''; END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='file_size') THEN ALTER TABLE messages ADD COLUMN file_size BIGINT NOT NULL DEFAULT 0; END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='mime_type') THEN ALTER TABLE messages ADD COLUMN mime_type TEXT NOT NULL DEFAULT ''; END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='thumbnail_url') THEN ALTER TABLE messages ADD COLUMN thumbnail_url TEXT NOT NULL DEFAULT ''; END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='product_json') THEN ALTER TABLE messages ADD COLUMN product_json TEXT NOT NULL DEFAULT ''; END IF;
END $$;
CREATE INDEX IF NOT EXISTS idx_messages_media_url ON messages(media_url) WHERE media_url <> '';
