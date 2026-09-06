-- 02_hardening.sql — Senior hardening pass for GhassanStore
-- Run after schema.sql: psql $DATABASE_URL -f 02_hardening.sql
-- Adds missing indexes, constraints, fixes performance dead indexes

-- 1) Followers: prevent self-follow + add reverse index
ALTER TABLE followers DROP CONSTRAINT IF EXISTS chk_no_self_follow;
ALTER TABLE followers ADD CONSTRAINT chk_no_self_follow CHECK (follower_id <> following_id);
CREATE INDEX IF NOT EXISTS idx_followers_following ON followers(following_id);
CREATE INDEX IF NOT EXISTS idx_followers_pair_cover ON followers(follower_id, following_id);

-- 2) Conversations: P1.31 FIX — prevent (A,B) vs (B,A) duplicate via LEAST/GREATEST
ALTER TABLE conversations DROP CONSTRAINT IF EXISTS chk_no_self_conversation;
ALTER TABLE conversations ADD CONSTRAINT chk_no_self_conversation CHECK (user1_id <> user2_id);
-- Canonical pair unique (handles both orderings)
CREATE UNIQUE INDEX IF NOT EXISTS ux_conversations_pair ON conversations (LEAST(user1_id, user2_id), GREATEST(user1_id, user2_id));
-- Add index for user1+user2 lookups already exists via unique, but add separate for user2
CREATE INDEX IF NOT EXISTS idx_conversations_user2 ON conversations(user2_id);
CREATE INDEX IF NOT EXISTS idx_conversations_user1 ON conversations(user1_id);

-- 3) Products: missing price/numeric fix comment — changing DOUBLE to NUMERIC would require rewrite; we keep but add check constraints
ALTER TABLE products DROP CONSTRAINT IF EXISTS chk_price_non_negative;
ALTER TABLE products ADD CONSTRAINT chk_price_non_negative CHECK (price >= 0);
ALTER TABLE products DROP CONSTRAINT IF EXISTS chk_quantity_non_negative;
ALTER TABLE products ADD CONSTRAINT chk_quantity_non_negative CHECK (quantity >= 0);
-- Add missing indexes for future filters
CREATE INDEX IF NOT EXISTS idx_products_price ON products(price) WHERE is_deleted = false;
CREATE INDEX IF NOT EXISTS idx_products_merchant_price ON products(merchant_id, price) WHERE is_deleted = false;

-- 4) Payments: note double precision for money is imprecise — recommend NUMERIC(12,2) in future major; add check
ALTER TABLE payments DROP CONSTRAINT IF EXISTS chk_amount_non_negative;
ALTER TABLE payments ADD CONSTRAINT chk_amount_non_negative CHECK (amount >= 0);

-- 5) Push tokens: allow multi-device — if current PK is user_id, we keep but add note
-- Original push_tokens PK = id (user_id) limits to 1 token/device. Recommended migration: PRIMARY KEY(token) + UNIQUE(user_id, device_id)
-- For now, add index on token for fast lookup (already UNIQUE, but ensure)
CREATE INDEX IF NOT EXISTS idx_push_tokens_token ON push_tokens(token);

-- 6) Fix dead search index: ensure trigram indexes are used via ILIKE — add comment and ensure pg_trgm extension
CREATE EXTENSION IF NOT EXISTS pg_trgm;
-- The existing GIN(search_vector) is for to_tsvector('simple',...). Backend currently uses ILIKE, so trigram GIN is the effective path.
-- Keep both, but ensure trigram indexes exist
CREATE INDEX IF NOT EXISTS idx_products_title_trgm2 ON products USING gin (title gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_products_desc_trgm2 ON products USING gin (description gin_trgm_ops);

-- P0.6+P0.32 FIX: Identity hardening + conversation_seq backfill (critical migration)
-- Backfill conversation_seq safely before adding unique (old rows have 0)
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='conversation_seq') THEN
    WITH ranked AS (
      SELECT id, ROW_NUMBER() OVER (PARTITION BY conversation_id ORDER BY timestamp, id) AS rn
      FROM messages
    )
    UPDATE messages m SET conversation_seq = r.rn FROM ranked r WHERE m.id = r.id AND (m.conversation_seq IS NULL OR m.conversation_seq = 0);
  END IF;
END $$;

-- 7) Messages: ensure idempotency unique is case-sensitive and covers conversation_seq uniqueness
CREATE UNIQUE INDEX IF NOT EXISTS ux_messages_conv_seq_unique ON messages(conversation_id, conversation_seq) WHERE conversation_seq IS NOT NULL AND conversation_seq <> 0;

-- Add auth_identities table for P0.6 (UUID PK, not email)
CREATE TABLE IF NOT EXISTS auth_identities (
  id TEXT PRIMARY KEY DEFAULT gen_random_uuid()::text,
  user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
  provider TEXT NOT NULL CHECK (provider IN ('email','google','facebook')),
  provider_subject TEXT NOT NULL,
  email TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  UNIQUE(provider, provider_subject)
);
CREATE INDEX IF NOT EXISTS idx_auth_identities_user ON auth_identities(user_id);
CREATE INDEX IF NOT EXISTS idx_auth_identities_provider ON auth_identities(provider, provider_subject);

-- 8) Subscriptions: partial unique for active status (allow multiple cancelled)
DROP INDEX IF EXISTS idx_subs_user_plan_status_unique;
DROP INDEX IF EXISTS ux_subs_active;
CREATE UNIQUE INDEX IF NOT EXISTS ux_subs_active_user ON subscriptions(user_id) WHERE status = 'active';

-- 9) Calls: dedup caller/callee indexes (keep composite created index, drop single if redundant)
DROP INDEX IF EXISTS idx_calls_caller;
DROP INDEX IF EXISTS idx_calls_callee;
-- Keep idx_calls_caller_created and idx_calls_callee_created

-- 10) Cache performance: ensure redis fallback still works, no DB change

-- 11) Ensure pgcrypto and uuid-ossp exist (Neon already has)
CREATE EXTENSION IF NOT EXISTS "pgcrypto";
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";


-- P1 auth completion: one-time verification/reset codes. Codes are stored as HMACs, never plaintext.
CREATE TABLE IF NOT EXISTS email_verification_tokens (
  id TEXT PRIMARY KEY DEFAULT gen_random_uuid()::text,
  user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
  email TEXT NOT NULL, code_hash TEXT NOT NULL,
  expires_at TIMESTAMPTZ NOT NULL, attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0 AND attempts <= 5),
  used_at TIMESTAMPTZ, created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_email_verification_lookup ON email_verification_tokens(lower(email), code_hash, expires_at);
CREATE TABLE IF NOT EXISTS password_reset_tokens (
  id TEXT PRIMARY KEY DEFAULT gen_random_uuid()::text,
  user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
  email TEXT NOT NULL, code_hash TEXT NOT NULL,
  expires_at TIMESTAMPTZ NOT NULL, attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0 AND attempts <= 5),
  used_at TIMESTAMPTZ, created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_password_reset_lookup ON password_reset_tokens(lower(email), code_hash, expires_at);

CREATE TABLE IF NOT EXISTS conversation_reads (
    conversation_id TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    last_read_seq BIGINT NOT NULL DEFAULT 0 CHECK (last_read_seq >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (conversation_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_conversation_reads_user ON conversation_reads(user_id, updated_at DESC);


CREATE TABLE IF NOT EXISTS analytics_events (
    id TEXT PRIMARY KEY,
    event_type TEXT NOT NULL,
    product_id TEXT REFERENCES products(id) ON DELETE SET NULL,
    user_id TEXT REFERENCES merchants(id) ON DELETE SET NULL,
    query TEXT NOT NULL DEFAULT '',
    results_count INTEGER NOT NULL DEFAULT 0,
    session_id TEXT NOT NULL DEFAULT '',
    event_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_analytics_events_product_time ON analytics_events(product_id,event_at DESC);
CREATE INDEX IF NOT EXISTS idx_analytics_events_user_time ON analytics_events(user_id,event_at DESC);
CREATE INDEX IF NOT EXISTS idx_analytics_events_type_time ON analytics_events(event_type,event_at DESC);
