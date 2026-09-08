-- ══════════════════════════════════════════════════════════════════════════════════════════════════════════--|
-- GhassanStore — PostgreSQL schema for oracle or neon db and testing befor deployment (api.ghassanstore.ma)-- |
-- Compatible with Room entities + backend extras (calls, subscriptions, FCM)                                  |
-- Deploy: psql $DATABASE_URL -f schema.sql  OR  Render Dashboard > PostgreSQL > Query                      ---|
-- ══════════════════════════════════════════════════════════════════════════════════════════════════════════--|

-- Enable UUID generation
CREATE EXTENSION IF NOT EXISTS "pgcrypto";
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

-- ── 1. Users / Merchants (matches MerchantEntity + LocalCredentialEntity) ──
CREATE TABLE IF NOT EXISTS merchants (
    id TEXT PRIMARY KEY,                    -- canonical application user UUID
    name TEXT NOT NULL,
    phone TEXT NOT NULL,
    email TEXT NOT NULL UNIQUE,
    avatar_uri TEXT NOT NULL DEFAULT '',
    cover_uri TEXT NOT NULL DEFAULT '',
    followers_count INTEGER NOT NULL DEFAULT 0,
    products_count INTEGER NOT NULL DEFAULT 0,
    reels_count INTEGER NOT NULL DEFAULT 0,
    is_google_account BOOLEAN NOT NULL DEFAULT FALSE,
    is_banned BOOLEAN NOT NULL DEFAULT FALSE,
    is_verified BOOLEAN NOT NULL DEFAULT FALSE,
    has_subscription BOOLEAN NOT NULL DEFAULT FALSE,
    is_admin BOOLEAN NOT NULL DEFAULT FALSE,
    -- auth
    password_hash TEXT,                     -- PBKDF2 600k iterations (mobile) or bcrypt (backend)
    fcm_token TEXT,
    fcm_platform TEXT DEFAULT 'android',
    created_at BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000,
    updated_at BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000
);
CREATE INDEX IF NOT EXISTS idx_merchants_email ON merchants(email);
CREATE UNIQUE INDEX IF NOT EXISTS ux_merchants_email_ci ON merchants (lower(email)) WHERE email IS NOT NULL AND email <> '';
CREATE INDEX IF NOT EXISTS idx_merchants_phone ON merchants(phone);
-- Migration for existing DBs: add is_admin if not exists
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='merchants' AND column_name='is_admin') THEN
    ALTER TABLE merchants ADD COLUMN is_admin BOOLEAN NOT NULL DEFAULT FALSE;
  END IF;
END $$;

-- ── 2. Products (matches ProductEntity + geo + social) ──
CREATE TABLE IF NOT EXISTS products (
    id TEXT PRIMARY KEY,                    -- uuid
    title TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    category TEXT NOT NULL,
    quantity INTEGER NOT NULL DEFAULT 0,
    price DOUBLE PRECISION NOT NULL,
    currency TEXT NOT NULL DEFAULT 'MAD',
    logo_uri TEXT NOT NULL DEFAULT '',
    images_uris TEXT NOT NULL DEFAULT '',   -- comma-joined URIs (or JSON array in future)
    reels_uri TEXT NOT NULL DEFAULT '',
    merchant_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    merchant_name TEXT NOT NULL,
    merchant_phone TEXT NOT NULL DEFAULT '',
    likes INTEGER NOT NULL DEFAULT 0,
    rating REAL NOT NULL DEFAULT 4.8,
    date_added BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000,
    latitude DOUBLE PRECISION NOT NULL DEFAULT 0,
    longitude DOUBLE PRECISION NOT NULL DEFAULT 0,
    address TEXT NOT NULL DEFAULT '',
    commercial_zone TEXT NOT NULL DEFAULT '',
    facebook_link TEXT NOT NULL DEFAULT '',
    instagram_link TEXT NOT NULL DEFAULT '',
    whatsapp_number TEXT NOT NULL DEFAULT '',
    is_deleted BOOLEAN NOT NULL DEFAULT FALSE,
    barcode_value TEXT NOT NULL DEFAULT '',
    barcode_image_uri TEXT NOT NULL DEFAULT '',
    barcode_type TEXT NOT NULL DEFAULT '',
    search_vector TSVECTOR,                 -- for semantic search
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_products_merchant ON products(merchant_id);
CREATE INDEX IF NOT EXISTS idx_products_category ON products(category);
CREATE INDEX IF NOT EXISTS idx_products_date ON products(date_added DESC);
CREATE INDEX IF NOT EXISTS idx_products_search ON products USING GIN(search_vector);
CREATE INDEX IF NOT EXISTS idx_products_location ON products(latitude, longitude) WHERE latitude != 0;
-- Optimized composite partial indexes — خفاف و سريع بزاف عند 100K (يخففو 90% من ال scan)
CREATE INDEX IF NOT EXISTS idx_products_merchant_active_date ON products(merchant_id, date_added DESC) WHERE is_deleted=false;
CREATE INDEX IF NOT EXISTS idx_products_category_active_date ON products(category, date_added DESC) WHERE is_deleted=false;
CREATE INDEX IF NOT EXISTS idx_products_active_cursor ON products(date_added DESC, id DESC) WHERE is_deleted=false;
CREATE INDEX IF NOT EXISTS idx_products_created ON products(created_at) WHERE is_deleted=false;
-- Migration for existing DBs: add barcode columns
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='products' AND column_name='barcode_value') THEN
    ALTER TABLE products ADD COLUMN barcode_value TEXT NOT NULL DEFAULT '';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='products' AND column_name='barcode_image_uri') THEN
    ALTER TABLE products ADD COLUMN barcode_image_uri TEXT NOT NULL DEFAULT '';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='products' AND column_name='barcode_type') THEN
    ALTER TABLE products ADD COLUMN barcode_type TEXT NOT NULL DEFAULT '';
  END IF;
END $$;

-- Auto-update search_vector
CREATE OR REPLACE FUNCTION products_search_trigger() RETURNS trigger AS $$
BEGIN
  NEW.search_vector := to_tsvector('simple', COALESCE(NEW.title,'') || ' ' || COALESCE(NEW.description,'') || ' ' || COALESCE(NEW.category,''));
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_products_search ON products;
CREATE TRIGGER trg_products_search BEFORE INSERT OR UPDATE ON products
  FOR EACH ROW EXECUTE FUNCTION products_search_trigger();

-- ── 3. Reels ──
CREATE TABLE IF NOT EXISTS reels (
    id TEXT PRIMARY KEY,
    product_id TEXT REFERENCES products(id) ON DELETE SET NULL,
    video_uri TEXT NOT NULL,
    thumbnail_uri TEXT NOT NULL DEFAULT '',
    audio_uri TEXT NOT NULL DEFAULT '',
    description TEXT NOT NULL DEFAULT '',
    views_count INTEGER NOT NULL DEFAULT 0,
    likes_count INTEGER NOT NULL DEFAULT 0,
    -- P1 TODO: comments_count denormalized counter (likes/views pattern).
    -- Added with DEFAULT 0 so existing rows backfill cleanly; the increment
    -- path (comment create -> UPDATE reels SET comments_count=...) still needs
    -- wiring — until then clients must treat a missing/stale value as 0.
    -- views_count increments belong on the analyticsPool (coalesced), never on
    -- the request-critical DB path.
    comments_count INTEGER NOT NULL DEFAULT 0,
    merchant_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    merchant_name TEXT NOT NULL,
    merchant_avatar TEXT NOT NULL DEFAULT '',
    is_deleted BOOLEAN NOT NULL DEFAULT FALSE,
    is_visible BOOLEAN NOT NULL DEFAULT TRUE,
    date_added BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_reels_merchant ON reels(merchant_id);
CREATE INDEX IF NOT EXISTS idx_reels_product ON reels(product_id);
CREATE INDEX IF NOT EXISTS idx_reels_visible ON reels(is_deleted, is_visible, date_added DESC);
CREATE INDEX IF NOT EXISTS idx_reels_active_cursor ON reels(date_added DESC, id DESC) WHERE is_deleted=false AND is_visible=true;
-- P1: backfill for databases created before comments_count existed (idempotent).
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS comments_count INTEGER NOT NULL DEFAULT 0;

-- ── 4. Followers (FollowerEntity) ──
CREATE TABLE IF NOT EXISTS followers (
    id TEXT PRIMARY KEY,                    -- followerId_followingId
    follower_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    following_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    created_at BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000,
    UNIQUE(follower_id, following_id)
);
CREATE INDEX IF NOT EXISTS idx_followers_follower ON followers(follower_id);

-- ── 5. Conversations ──
CREATE TABLE IF NOT EXISTS conversations (
    id TEXT PRIMARY KEY,
    user1_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    user2_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    other_user_name TEXT NOT NULL DEFAULT '',
    other_user_avatar TEXT NOT NULL DEFAULT '',
    last_message TEXT NOT NULL DEFAULT '',
    last_message_at BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000,
    unread_count INTEGER NOT NULL DEFAULT 0,
    is_online BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_seq BIGINT NOT NULL DEFAULT 0,
    UNIQUE(user1_id, user2_id)
);
CREATE INDEX IF NOT EXISTS idx_conversations_user1 ON conversations(user1_id);
CREATE INDEX IF NOT EXISTS idx_conversations_user2 ON conversations(user2_id);
CREATE INDEX IF NOT EXISTS idx_conversations_last ON conversations(last_message_at DESC);
-- Composite for OR queries (caller OR callee) — يخلي history سريع
CREATE INDEX IF NOT EXISTS idx_conversations_pair ON conversations(user1_id, user2_id);

-- ── 6. Messages ──
CREATE TABLE IF NOT EXISTS messages (
    id TEXT PRIMARY KEY,
    conversation_id TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    sender_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    message_text TEXT NOT NULL DEFAULT '',
    message_type TEXT NOT NULL DEFAULT 'text', -- text|voice|file|product
    media_url TEXT NOT NULL DEFAULT '',
    is_read BOOLEAN NOT NULL DEFAULT FALSE,
    timestamp BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    idempotency_key TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'SENT',
    conversation_seq BIGINT NOT NULL DEFAULT 0,
    duration_seconds INTEGER NOT NULL DEFAULT 0 CHECK (duration_seconds >= 0 AND duration_seconds <= 86400),
    file_name TEXT NOT NULL DEFAULT '',
    file_size BIGINT NOT NULL DEFAULT 0 CHECK (file_size >= 0 AND file_size <= 16777216),
    mime_type TEXT NOT NULL DEFAULT '',
    thumbnail_url TEXT NOT NULL DEFAULT '',
    product_json TEXT NOT NULL DEFAULT ''
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_messages_idempotency ON messages(idempotency_key) WHERE idempotency_key <> '';
CREATE INDEX IF NOT EXISTS idx_messages_conv_seq ON messages(conversation_id, conversation_seq ASC);
CREATE INDEX IF NOT EXISTS idx_messages_conv ON messages(conversation_id, timestamp ASC);
CREATE INDEX IF NOT EXISTS idx_messages_sender ON messages(sender_id);
CREATE INDEX IF NOT EXISTS idx_messages_created ON messages(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_messages_conv_created ON messages(conversation_id, created_at DESC);
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='duration_seconds') THEN ALTER TABLE messages ADD COLUMN duration_seconds INTEGER NOT NULL DEFAULT 0; END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='file_name') THEN ALTER TABLE messages ADD COLUMN file_name TEXT NOT NULL DEFAULT ''; END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='file_size') THEN ALTER TABLE messages ADD COLUMN file_size BIGINT NOT NULL DEFAULT 0; END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='mime_type') THEN ALTER TABLE messages ADD COLUMN mime_type TEXT NOT NULL DEFAULT ''; END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='thumbnail_url') THEN ALTER TABLE messages ADD COLUMN thumbnail_url TEXT NOT NULL DEFAULT ''; END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='product_json') THEN ALTER TABLE messages ADD COLUMN product_json TEXT NOT NULL DEFAULT ''; END IF;
END $$;
CREATE INDEX IF NOT EXISTS idx_messages_media_url ON messages(media_url) WHERE media_url <> '';

-- Compatibility migrations for databases created from an earlier schema.
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='conversations' AND column_name='last_seq') THEN
    ALTER TABLE conversations ADD COLUMN last_seq BIGINT NOT NULL DEFAULT 0;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='idempotency_key') THEN
    ALTER TABLE messages ADD COLUMN idempotency_key TEXT NOT NULL DEFAULT '';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='status') THEN
    ALTER TABLE messages ADD COLUMN status TEXT NOT NULL DEFAULT 'SENT';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='messages' AND column_name='conversation_seq') THEN
    ALTER TABLE messages ADD COLUMN conversation_seq BIGINT NOT NULL DEFAULT 0;
  END IF;
END $$;
CREATE UNIQUE INDEX IF NOT EXISTS ux_messages_idempotency ON messages(idempotency_key) WHERE idempotency_key <> '';
CREATE INDEX IF NOT EXISTS idx_messages_conv_seq ON messages(conversation_id, conversation_seq ASC);

-- ── 7. Comments (on reels) ──
CREATE TABLE IF NOT EXISTS comments (
    id TEXT PRIMARY KEY,
    reel_id TEXT NOT NULL REFERENCES reels(id) ON DELETE CASCADE,
    merchant_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    merchant_name TEXT NOT NULL,
    merchant_avatar TEXT NOT NULL DEFAULT '',
    comment_text TEXT NOT NULL,
    image_url TEXT NOT NULL DEFAULT '',
    timestamp BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_comments_reel ON comments(reel_id, timestamp ASC);

-- ── 7b. Reel Likes (fix: was missing — SocialController relies on this) ──
CREATE TABLE IF NOT EXISTS reel_likes (
    id TEXT PRIMARY KEY,
    reel_id TEXT NOT NULL REFERENCES reels(id) ON DELETE CASCADE,
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    created_at BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000,
    UNIQUE(reel_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_reel_likes_reel ON reel_likes(reel_id);
CREATE INDEX IF NOT EXISTS idx_reel_likes_user ON reel_likes(user_id);

-- ── 8. Notifications (FCM + local) ──
CREATE TABLE IF NOT EXISTS notifications (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    title TEXT NOT NULL,
    body TEXT NOT NULL,
    type TEXT NOT NULL DEFAULT 'INFO', -- INFO|FOLLOW|CALL|ORDER|SYSTEM
    is_read BOOLEAN NOT NULL DEFAULT FALSE,
    metadata_json TEXT NOT NULL DEFAULT '{}',
    created_at BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000
);
CREATE INDEX IF NOT EXISTS idx_notifications_user ON notifications(user_id, created_at DESC);

-- ── 9. Calls (Agora + signaling) ──
CREATE TABLE IF NOT EXISTS calls (
    id BIGSERIAL PRIMARY KEY,
    channel TEXT NOT NULL UNIQUE,
    caller_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    callee_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    call_type TEXT NOT NULL DEFAULT 'voice' CHECK (call_type IN ('voice','video')),
    status TEXT NOT NULL DEFAULT 'ringing' CHECK (status IN ('ringing','accepted','declined','ended','failed','missed')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    accepted_at TIMESTAMPTZ,
    ended_at TIMESTAMPTZ,
    duration_seconds INTEGER
);
CREATE INDEX IF NOT EXISTS idx_calls_caller ON calls(caller_id);
CREATE INDEX IF NOT EXISTS idx_calls_callee ON calls(callee_id);
CREATE INDEX IF NOT EXISTS idx_calls_channel ON calls(channel);
-- Composite for OR history + ORDER BY — خفيف و يمنع Seq Scan عند 100K مكالمة
CREATE INDEX IF NOT EXISTS idx_calls_caller_created ON calls(caller_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_calls_callee_created ON calls(callee_id, created_at DESC);

-- ── 10. Subscriptions / Payments (PayPal) ──
CREATE TABLE IF NOT EXISTS subscriptions (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    plan_id TEXT NOT NULL,                  -- premium_monthly|gold_yearly
    paypal_order_id TEXT,
    paypal_subscription_id TEXT,
    status TEXT NOT NULL DEFAULT 'pending', -- pending|active|cancelled|expired
    started_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE(user_id, plan_id, status) -- but allow multiple cancelled
);
CREATE INDEX IF NOT EXISTS idx_subs_user ON subscriptions(user_id);
CREATE UNIQUE INDEX IF NOT EXISTS ux_one_active_subscription_per_user ON subscriptions(user_id) WHERE status = 'active';

CREATE TABLE IF NOT EXISTS payments (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    subscription_id TEXT REFERENCES subscriptions(id) ON DELETE SET NULL,
    amount DOUBLE PRECISION NOT NULL,
    currency TEXT NOT NULL DEFAULT 'USD',
    provider TEXT NOT NULL DEFAULT 'paypal', -- paypal|manual
    status TEXT NOT NULL DEFAULT 'pending',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    paypal_event_id TEXT UNIQUE,
    paypal_order_id TEXT UNIQUE
);
CREATE INDEX IF NOT EXISTS idx_payments_user_created ON payments(user_id, created_at DESC);
CREATE UNIQUE INDEX IF NOT EXISTS ux_payments_paypal_event ON payments(paypal_event_id) WHERE paypal_event_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_payments_order ON payments(paypal_order_id) WHERE paypal_order_id IS NOT NULL;

-- ── 11. Delivery Companies (feature AddProductScreen) ──
CREATE TABLE IF NOT EXISTS delivery_companies (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    name_ar TEXT NOT NULL,
    logo_uri TEXT NOT NULL DEFAULT '',
    phone TEXT NOT NULL DEFAULT '',
    regions TEXT NOT NULL DEFAULT '[]',     -- JSON array of region names
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE TABLE IF NOT EXISTS product_deliveries (
    id TEXT PRIMARY KEY,
    product_id TEXT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    company_id TEXT NOT NULL REFERENCES delivery_companies(id) ON DELETE CASCADE,
    status TEXT NOT NULL DEFAULT 'pending',
    UNIQUE(product_id, company_id)
);

-- ── 12. AI Cache (mirrors AiCacheEntity, optional server-side) ──
CREATE TABLE IF NOT EXISTS ai_cache (
    cache_key TEXT PRIMARY KEY,
    cache_type TEXT NOT NULL,               -- PRODUCT_ANALYSIS|RANKING|SEARCH|...
    json_payload TEXT NOT NULL,
    created_at BIGINT NOT NULL,
    expires_at BIGINT NOT NULL,
    version INTEGER NOT NULL DEFAULT 1
);
CREATE INDEX IF NOT EXISTS idx_ai_cache_type ON ai_cache(cache_type, expires_at);

-- ── 13. Chat history (AI sales coach) ──
CREATE TABLE IF NOT EXISTS chat_history (
    id SERIAL PRIMARY KEY,
    user_id TEXT REFERENCES merchants(id) ON DELETE CASCADE,
    sender TEXT NOT NULL,                   -- user|model
    message TEXT NOT NULL,
    timestamp BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000
);
CREATE INDEX IF NOT EXISTS idx_chat_history_user ON chat_history(user_id, timestamp ASC);

-- ── 14. FCM Push tokens (multi-device) ──
CREATE TABLE IF NOT EXISTS push_tokens (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    token TEXT NOT NULL UNIQUE,
    platform TEXT NOT NULL DEFAULT 'android',
    app_version TEXT NOT NULL DEFAULT '',
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE(user_id, token)
);
CREATE INDEX IF NOT EXISTS idx_push_tokens_user ON push_tokens(user_id);
CREATE INDEX IF NOT EXISTS idx_push_tokens_token ON push_tokens(token);

-- ── 14b. Auth Identities (Canonical provider mapping: email, google, facebook) ──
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


DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='payments' AND column_name='paypal_event_id') THEN
    ALTER TABLE payments ADD COLUMN paypal_event_id TEXT;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='payments' AND column_name='paypal_order_id') THEN
    ALTER TABLE payments ADD COLUMN paypal_order_id TEXT;
  END IF;
END $$;
CREATE UNIQUE INDEX IF NOT EXISTS ux_payments_paypal_event ON payments(paypal_event_id) WHERE paypal_event_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_payments_order ON payments(paypal_order_id) WHERE paypal_order_id IS NOT NULL;

-- ── 15. Auth refresh tokens ──
CREATE TABLE IF NOT EXISTS refresh_tokens (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    token_hash TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_refresh_user ON refresh_tokens(user_id);
CREATE INDEX IF NOT EXISTS idx_refresh_token_hash ON refresh_tokens(token_hash);
CREATE INDEX IF NOT EXISTS idx_refresh_hash_expires ON refresh_tokens(token_hash, expires_at);
CREATE INDEX IF NOT EXISTS idx_merchants_banned_created ON merchants(is_banned, created_at DESC) WHERE is_banned=false;
CREATE INDEX IF NOT EXISTS idx_merchants_created ON merchants(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_reels_merchant_visible ON reels(merchant_id, is_deleted, is_visible, date_added DESC);
-- P1 perf: trigram for ILIKE search (requires pg_trgm)
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE INDEX IF NOT EXISTS idx_products_title_trgm ON products USING gin (title gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_products_desc_trgm ON products USING gin (description gin_trgm_ops);

-- ── Seed: Demo data (optional — comment out for production) ──
-- INSERT INTO merchants (id, name, phone, email, avatar_uri, cover_uri) VALUES
-- ('demo-merchant-1', 'متجر غسان', '212600000001', 'demo@ghassanstore.ma', '', '');

-- Seed delivery companies example (inactive until you add real ones)
INSERT INTO delivery_companies (id, name, name_ar, phone, regions) VALUES
('catm', 'CATM', 'كاتم', '212522000000', '["الدار البيضاء","الرباط","مراكش"]'),
('amana', 'Amana', 'أمانة', '212522111111', '["فاس","طنجة","أكادير"]')
ON CONFLICT (id) DO NOTHING;

-- ── Functions: updated_at trigger ──
CREATE OR REPLACE FUNCTION update_updated_at() RETURNS TRIGGER AS $$
BEGIN NEW.updated_at = NOW(); RETURN NEW; END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_products_updated ON products;
CREATE TRIGGER trg_products_updated BEFORE UPDATE ON products FOR EACH ROW EXECUTE FUNCTION update_updated_at();
DROP TRIGGER IF EXISTS trg_conversations_updated ON conversations;
CREATE TRIGGER trg_conversations_updated BEFORE UPDATE ON conversations FOR EACH ROW EXECUTE FUNCTION update_updated_at();

-- ── View: product with merchant info (for API) ──
CREATE OR REPLACE VIEW v_products_full AS
SELECT p.*, m.name AS merchant_verified_name, m.is_verified, m.has_subscription
FROM products p JOIN merchants m ON m.id = p.merchant_id
WHERE p.is_deleted = FALSE;

-- End--

-- ── 16. One-time email verification/password reset codes ──
CREATE TABLE IF NOT EXISTS email_verification_tokens (
    id TEXT PRIMARY KEY DEFAULT gen_random_uuid()::text,
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    email TEXT NOT NULL,
    code_hash TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0 AND attempts <= 5),
    used_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_email_verification_lookup ON email_verification_tokens(lower(email), code_hash, expires_at);
CREATE INDEX IF NOT EXISTS idx_email_verification_user ON email_verification_tokens(user_id, created_at DESC);

CREATE TABLE IF NOT EXISTS password_reset_tokens (
    id TEXT PRIMARY KEY DEFAULT gen_random_uuid()::text,
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    email TEXT NOT NULL,
    code_hash TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0 AND attempts <= 5),
    used_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_password_reset_lookup ON password_reset_tokens(lower(email), code_hash, expires_at);
CREATE INDEX IF NOT EXISTS idx_password_reset_user ON password_reset_tokens(user_id, created_at DESC);

-- Per-user read cursor. This replaces the old single conversation unread_count as the authoritative read state.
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
