-- ══════════════════════════════════════════════════════════════════════════════════--
-- GhassanStore — 03_audit_hardening.sql
-- Addresses P1 & P2 findings from Ghassanstore_Audit.md:
--   - Multi-device push_tokens support (one user can have multiple devices/tokens)
--   - Canonical auth_identities table (provider, provider_subject)
--   - Database-enforced single active subscription per user (partial unique index)
--   - Strict data constraints on calls and payment amounts
-- ══════════════════════════════════════════════════════════════════════════════════--

-- 1. Ensure required extensions
CREATE EXTENSION IF NOT EXISTS "pgcrypto";
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

-- 2. Multi-device push_tokens migration
DO $$
BEGIN
    -- If push_tokens still has 'id' as primary key for user_id (old single-device schema)
    IF EXISTS (
        SELECT 1 FROM information_schema.columns 
        WHERE table_name = 'push_tokens' AND column_name = 'id'
    ) AND NOT EXISTS (
        SELECT 1 FROM information_schema.columns 
        WHERE table_name = 'push_tokens' AND column_name = 'user_id'
    ) THEN
        -- Rename column id to user_id and alter table to allow multi-device
        ALTER TABLE push_tokens RENAME COLUMN id TO user_id;
        ALTER TABLE push_tokens DROP CONSTRAINT IF EXISTS push_tokens_pkey;
        ALTER TABLE push_tokens ADD COLUMN IF NOT EXISTS device_id UUID DEFAULT gen_random_uuid();
        ALTER TABLE push_tokens ADD PRIMARY KEY (device_id);
    END IF;
END $$;

-- Create table if fresh install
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

-- If push_tokens exists and has user_id, ensure correct columns and indexes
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

-- 3. Canonical auth_identities table (provider, provider_subject)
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

-- 4. Database-enforced single active subscription per user
-- Clean up any historical duplicate active subscriptions before index creation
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

-- 5. Hardening CHECK constraints on calls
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

-- 6. Hardening CHECK constraints on payments
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'chk_payments_amount'
    ) THEN
        ALTER TABLE payments ADD CONSTRAINT chk_payments_amount CHECK (amount >= 0);
    END IF;
END $$;

-- Enforce case-insensitive email uniqueness against signup/login normalization.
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
