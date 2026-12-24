-- 0066_identity_auth.sql
-- Consolidated forward-only schema. Safe on fresh databases and legacy SQLx 1..65 deployments.
-- =============================================================================
-- 0001_identity_auth.sql
-- Identity, authentication, tokens, and push registration.
-- =============================================================================

CREATE EXTENSION IF NOT EXISTS "pgcrypto";
CREATE EXTENSION IF NOT EXISTS "pg_trgm";

CREATE TABLE IF NOT EXISTS merchants (
    id                        TEXT PRIMARY KEY,
    name                      TEXT NOT NULL,
    phone                     TEXT NOT NULL DEFAULT '',
    phone_normalized          TEXT GENERATED ALWAYS AS (
        CASE
            WHEN regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') = '' THEN ''
            WHEN regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') LIKE '+212%' THEN regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g')
            WHEN regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') LIKE '00212%' THEN '+' || substr(regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g'), 3)
            WHEN regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') LIKE '212%' AND length(regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g')) BETWEEN 12 AND 13 THEN '+' || regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g')
            WHEN (regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') LIKE '06%' OR regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') LIKE '07%') AND length(regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g')) = 10 THEN '+212' || substr(regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g'), 2)
            WHEN length(regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g')) = 9 AND (regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') LIKE '6%' OR regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g') LIKE '7%') THEN '+212' || regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g')
            ELSE regexp_replace(COALESCE(phone, ''), '[\s\-()]', '', 'g')
        END
    ) STORED,
    email                     TEXT NOT NULL,
    avatar_uri                TEXT NOT NULL DEFAULT '',
    cover_uri                 TEXT NOT NULL DEFAULT '',
    followers_count           INTEGER NOT NULL DEFAULT 0,
    products_count            INTEGER NOT NULL DEFAULT 0,
    reels_count               INTEGER NOT NULL DEFAULT 0,
    is_google_account         BOOLEAN NOT NULL DEFAULT FALSE,
    is_banned                 BOOLEAN NOT NULL DEFAULT FALSE,
    is_verified               BOOLEAN NOT NULL DEFAULT FALSE,
    has_subscription          BOOLEAN NOT NULL DEFAULT FALSE,
    is_admin                  BOOLEAN NOT NULL DEFAULT FALSE,
    account_type              TEXT NOT NULL DEFAULT 'personal'
        CHECK (account_type IN ('personal', 'professional')),
    store_description         TEXT NOT NULL DEFAULT '',
    store_address             TEXT NOT NULL DEFAULT '',
    store_response_time       TEXT NOT NULL DEFAULT '',
    store_payment_info        TEXT NOT NULL DEFAULT '',
    professional_activated_at TIMESTAMPTZ,
    password_hash             TEXT,
    created_at                BIGINT NOT NULL DEFAULT (EXTRACT(EPOCH FROM NOW()) * 1000)::bigint,
    updated_at                BIGINT NOT NULL DEFAULT (EXTRACT(EPOCH FROM NOW()) * 1000)::bigint,
    CONSTRAINT chk_merchants_counters_non_negative
        CHECK (followers_count >= 0 AND products_count >= 0 AND reels_count >= 0)
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_merchants_email_ci ON merchants (lower(email)) WHERE email <> '';
CREATE UNIQUE INDEX IF NOT EXISTS ux_merchants_phone_normalized ON merchants (phone_normalized) WHERE phone_normalized <> '';
CREATE INDEX IF NOT EXISTS idx_merchants_phone ON merchants (phone) WHERE phone <> '';
CREATE INDEX IF NOT EXISTS idx_merchants_created_id ON merchants (created_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_merchants_pro_active_created ON merchants (created_at DESC)
    WHERE account_type = 'professional' AND NOT is_banned;

CREATE TABLE IF NOT EXISTS auth_identities (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id          TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    provider         TEXT NOT NULL CHECK (provider IN ('email', 'google', 'firebase', 'facebook')),
    provider_subject TEXT NOT NULL,
    email            TEXT,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_auth_identities_provider_subject_ci
    ON auth_identities (provider, lower(provider_subject));
CREATE INDEX IF NOT EXISTS idx_auth_identities_user ON auth_identities (user_id);

CREATE TABLE IF NOT EXISTS refresh_tokens (
    id         TEXT PRIMARY KEY,
    user_id    TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    token_hash TEXT NOT NULL UNIQUE,
    family_id  TEXT,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_refresh_user ON refresh_tokens (user_id);
CREATE INDEX IF NOT EXISTS idx_refresh_family ON refresh_tokens (family_id) WHERE family_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS refresh_token_reuse (
    token_hash  TEXT PRIMARY KEY,
    user_id     TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    family_id   TEXT,
    consumed_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS email_verification_tokens (
    id         TEXT PRIMARY KEY DEFAULT gen_random_uuid()::text,
    user_id    TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    email      TEXT NOT NULL,
    code_hash  TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    attempts   INTEGER NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 5),
    used_at    TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_email_verification_lookup
    ON email_verification_tokens (lower(email), code_hash, expires_at);

CREATE TABLE IF NOT EXISTS password_reset_tokens (
    id         TEXT PRIMARY KEY DEFAULT gen_random_uuid()::text,
    user_id    TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    email      TEXT NOT NULL,
    code_hash  TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    attempts   INTEGER NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 5),
    used_at    TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_password_reset_lookup
    ON password_reset_tokens (lower(email), code_hash, expires_at);

CREATE TABLE IF NOT EXISTS push_tokens (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id      TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    token        TEXT NOT NULL UNIQUE,
    platform     TEXT NOT NULL DEFAULT 'android',
    app_version  TEXT NOT NULL DEFAULT '',
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (user_id, token)
);

CREATE INDEX IF NOT EXISTS idx_push_tokens_user_last_seen ON push_tokens (user_id, last_seen_at DESC);

CREATE OR REPLACE FUNCTION update_updated_at() RETURNS trigger AS $$
BEGIN NEW.updated_at = NOW(); RETURN NEW; END;
$$ LANGUAGE plpgsql;

ALTER TABLE merchants ADD COLUMN IF NOT EXISTS account_type TEXT NOT NULL DEFAULT 'personal';
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS store_description TEXT NOT NULL DEFAULT '';
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS store_address TEXT NOT NULL DEFAULT '';
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS store_response_time TEXT NOT NULL DEFAULT '';
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS store_payment_info TEXT NOT NULL DEFAULT '';
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS professional_activated_at TIMESTAMPTZ;
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS followers_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS products_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS reels_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS is_banned BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS is_verified BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS has_subscription BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS is_admin BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS password_hash TEXT;
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS avatar_uri TEXT NOT NULL DEFAULT '';
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS cover_uri TEXT NOT NULL DEFAULT '';
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS updated_at BIGINT NOT NULL DEFAULT (EXTRACT(EPOCH FROM NOW()) * 1000)::bigint;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_merchants_account_type') THEN
        ALTER TABLE merchants ADD CONSTRAINT chk_merchants_account_type
            CHECK (account_type IN ('personal','professional')) NOT VALID;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_merchants_counters_non_negative') THEN
        ALTER TABLE merchants ADD CONSTRAINT chk_merchants_counters_non_negative
            CHECK (followers_count >= 0 AND products_count >= 0 AND reels_count >= 0) NOT VALID;
    END IF;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS ux_merchants_email_ci
    ON merchants (lower(email)) WHERE COALESCE(email, '') <> '';
CREATE INDEX IF NOT EXISTS idx_merchants_created_id ON merchants (created_at DESC, id DESC);
