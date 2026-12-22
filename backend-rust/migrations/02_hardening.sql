ALTER TABLE followers DROP CONSTRAINT IF EXISTS chk_no_self_follow;
ALTER TABLE followers ADD CONSTRAINT chk_no_self_follow CHECK (follower_id <> following_id);
CREATE INDEX IF NOT EXISTS idx_followers_following ON followers(following_id);
CREATE INDEX IF NOT EXISTS idx_followers_pair_cover ON followers(follower_id, following_id);
ALTER TABLE conversations DROP CONSTRAINT IF EXISTS chk_no_self_conversation;
ALTER TABLE conversations ADD CONSTRAINT chk_no_self_conversation CHECK (user1_id <> user2_id);
DO $$ BEGIN
  CREATE UNIQUE INDEX IF NOT EXISTS ux_conversations_pair ON conversations (LEAST(user1_id, user2_id), GREATEST(user1_id, user2_id));
EXCEPTION WHEN unique_violation THEN
  RAISE NOTICE '02_hardening: deferring ux_conversations_pair until 06_cleanup dedup';
END $$;
CREATE INDEX IF NOT EXISTS idx_conversations_user2 ON conversations(user2_id);
CREATE INDEX IF NOT EXISTS idx_conversations_user1 ON conversations(user1_id);
ALTER TABLE products DROP CONSTRAINT IF EXISTS chk_price_non_negative;
ALTER TABLE products ADD CONSTRAINT chk_price_non_negative CHECK (price >= 0);
ALTER TABLE products DROP CONSTRAINT IF EXISTS chk_quantity_non_negative;
ALTER TABLE products ADD CONSTRAINT chk_quantity_non_negative CHECK (quantity >= 0);
CREATE INDEX IF NOT EXISTS idx_products_price ON products(price) WHERE is_deleted = false;
CREATE INDEX IF NOT EXISTS idx_products_merchant_price ON products(merchant_id, price) WHERE is_deleted = false;
ALTER TABLE payments DROP CONSTRAINT IF EXISTS chk_amount_non_negative;
ALTER TABLE payments ADD CONSTRAINT chk_amount_non_negative CHECK (amount >= 0);
CREATE INDEX IF NOT EXISTS idx_push_tokens_token ON push_tokens(token);
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE INDEX IF NOT EXISTS idx_products_title_trgm2 ON products USING gin (title gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_products_desc_trgm2 ON products USING gin (description gin_trgm_ops);
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='conversation_seq') THEN
    WITH base AS (
      SELECT conversation_id, max(conversation_seq) AS max_seq
        FROM messages
       WHERE conversation_seq > 0
       GROUP BY conversation_id
    ), ranked AS (
      SELECT m.id,
             ROW_NUMBER() OVER (PARTITION BY m.conversation_id ORDER BY m.timestamp, m.id)
               + COALESCE(base.max_seq, 0) AS new_seq
        FROM messages m
        LEFT JOIN base ON base.conversation_id = m.conversation_id
       WHERE m.conversation_seq IS NULL OR m.conversation_seq <= 0
    )
    UPDATE messages m SET conversation_seq = r.new_seq
      FROM ranked r
     WHERE m.id = r.id
       AND m.conversation_seq IS DISTINCT FROM r.new_seq;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='conversations' AND column_name='last_seq') THEN
      UPDATE conversations c
         SET last_seq = COALESCE(mx.max_seq, 0)
        FROM conversations c2
        LEFT JOIN LATERAL (
              SELECT max(m.conversation_seq) AS max_seq
                FROM messages m
               WHERE m.conversation_id = c2.id
        ) mx ON TRUE
       WHERE c.id = c2.id
         AND c.last_seq IS DISTINCT FROM COALESCE(mx.max_seq, 0);
    END IF;
  END IF;
END $$;
DO $$ BEGIN
  CREATE UNIQUE INDEX IF NOT EXISTS ux_messages_conv_seq_unique ON messages(conversation_id, conversation_seq) WHERE conversation_seq IS NOT NULL AND conversation_seq <> 0;
EXCEPTION WHEN unique_violation THEN
  RAISE NOTICE '02_hardening: deferring ux_messages_conv_seq_unique until 24_conversation_seq_backfill';
END $$;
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
DROP INDEX IF EXISTS idx_subs_user_plan_status_unique;
DROP INDEX IF EXISTS ux_subs_active;
DO $$ BEGIN
  CREATE UNIQUE INDEX IF NOT EXISTS ux_subs_active_user ON subscriptions(user_id) WHERE status = 'active';
EXCEPTION WHEN unique_violation THEN
  RAISE NOTICE '02_hardening: deferring ux_subs_active_user until 03_audit_hardening';
END $$;
DROP INDEX IF EXISTS idx_calls_caller;
DROP INDEX IF EXISTS idx_calls_callee;
CREATE EXTENSION IF NOT EXISTS "pgcrypto";
-- uuid-ossp removed: unused (gen_random_uuid() is core since PG13)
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
