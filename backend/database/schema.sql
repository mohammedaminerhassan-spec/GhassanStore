-- ============================================================================
-- FOSSIL WARNING (audit F-01) — READ BEFORE USING THIS FILE
-- This file alone does NOT match the current backend code and must NEVER be
-- used to initialize a database by itself. It is the historical starting
-- point of the chain; the numbered migrations through the latest one
-- (currently 56_*) are mandatory and change/add/remove a large part of it.
-- Running only this file leaves a database the current backend cannot use.
--
-- Main objects the migrations add BEYOND this file:
--   * merchants.account_type / store_description / store_address /
--     professional_activated_at                       (49_professional_mode)
--   * orders table + indexes                          (05, 08, 17, 21)
--   * user_upload_bytes + quota functions             (07)
--   * refresh_tokens.family_id (+ reuse table/family) (13, 19, 53 hash unique)
--   * reels.moderation_publish_intent (43), moderation_claimed_at/token (44),
--     views_last_batch_seq (45); products.moderation_claimed_at (51) and
--     moderation_claim_token (53)
--   * media_assets.bucket/object_key/public_url/etag (38), purge_attempts (21)
--   * maintenance_jobs + dispatcher functions         (26)
--   * notifications.metadata_json is TEXT here but JSONB in the final schema
--     (21, 25); subscriptions one-pending unique       (53)
-- Objects this file still creates that later migrations DROP as dead:
--   delivery_companies, product_deliveries (41), ai_cache, chat_history,
--   analytics_events_daily is migration-only (21 -> 31), view v_products_full
--   (31), push_devices is migration-only (03 -> 06).
-- Apply the FULL chain in order (see migrate-prod.sh); a fresh-install
-- squashed baseline is planned as a later wave and will replace this file.
-- ============================================================================
CREATE EXTENSION IF NOT EXISTS "pgcrypto";
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

-- The numbered migrations record applied versions from migration 6 onward.
-- Create the ledger in the base schema so a fresh database can apply the
-- migrations in order (06_cleanup.sql writes version=6, before migration 43).
CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE TABLE IF NOT EXISTS merchants (
    id TEXT PRIMARY KEY,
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
    password_hash TEXT,
    fcm_token TEXT,
    fcm_platform TEXT DEFAULT 'android',
    created_at BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000,
    updated_at BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000
);
CREATE INDEX IF NOT EXISTS idx_merchants_email ON merchants(email);
CREATE UNIQUE INDEX IF NOT EXISTS ux_merchants_email_ci ON merchants (lower(email)) WHERE email IS NOT NULL AND email <> '';
CREATE INDEX IF NOT EXISTS idx_merchants_phone ON merchants(phone);
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='merchants' AND column_name='is_admin') THEN
    ALTER TABLE merchants ADD COLUMN is_admin BOOLEAN NOT NULL DEFAULT FALSE;
  END IF;
END $$;
CREATE TABLE IF NOT EXISTS products (
    id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    category TEXT NOT NULL,
    quantity INTEGER NOT NULL DEFAULT 0,
    price NUMERIC(12,2) NOT NULL,
    currency TEXT NOT NULL DEFAULT 'MAD',
    logo_uri TEXT NOT NULL DEFAULT '',
    images_uris TEXT NOT NULL DEFAULT '',
    images_uris_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    reels_uri TEXT NOT NULL DEFAULT '',
    merchant_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    merchant_name TEXT NOT NULL,
    merchant_phone TEXT NOT NULL DEFAULT '',
    likes INTEGER NOT NULL DEFAULT 0,
    rating REAL NOT NULL DEFAULT 0,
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
    search_vector TSVECTOR,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    is_visible BOOLEAN NOT NULL DEFAULT TRUE,
    moderation_status TEXT NOT NULL DEFAULT 'approved'
);
CREATE INDEX IF NOT EXISTS idx_products_merchant ON products(merchant_id);
CREATE INDEX IF NOT EXISTS idx_products_category ON products(category);
CREATE INDEX IF NOT EXISTS idx_products_date ON products(date_added DESC);
CREATE INDEX IF NOT EXISTS idx_products_search ON products USING GIN(search_vector);
CREATE INDEX IF NOT EXISTS idx_products_location ON products(latitude, longitude) WHERE latitude != 0;
CREATE INDEX IF NOT EXISTS idx_products_merchant_active_date ON products(merchant_id, date_added DESC) WHERE is_deleted=false;
CREATE INDEX IF NOT EXISTS idx_products_category_active_date ON products(category, date_added DESC) WHERE is_deleted=false;
CREATE INDEX IF NOT EXISTS idx_products_active_cursor ON products(date_added DESC, id DESC) WHERE is_deleted=false;
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_public_feed_cursor ON products(date_added DESC, id DESC)
    WHERE is_deleted=false AND is_visible=true AND moderation_status='approved';
CREATE INDEX IF NOT EXISTS idx_products_created ON products(created_at) WHERE is_deleted=false;
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='products' AND column_name='is_visible') THEN
    ALTER TABLE products ADD COLUMN is_visible BOOLEAN NOT NULL DEFAULT TRUE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='products' AND column_name='moderation_status') THEN
    ALTER TABLE products ADD COLUMN moderation_status TEXT NOT NULL DEFAULT 'approved';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='products' AND column_name='barcode_value') THEN
    ALTER TABLE products ADD COLUMN barcode_value TEXT NOT NULL DEFAULT '';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='products' AND column_name='barcode_image_uri') THEN
    ALTER TABLE products ADD COLUMN barcode_image_uri TEXT NOT NULL DEFAULT '';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='products' AND column_name='barcode_type') THEN
    ALTER TABLE products ADD COLUMN barcode_type TEXT NOT NULL DEFAULT '';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='products' AND column_name='images_uris_json') THEN
    ALTER TABLE products ADD COLUMN images_uris_json JSONB NOT NULL DEFAULT '[]'::jsonb;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='products' AND column_name='merchant_phone') THEN
    ALTER TABLE products ADD COLUMN merchant_phone TEXT NOT NULL DEFAULT '';
  END IF;
END $$;
CREATE INDEX IF NOT EXISTS idx_products_visible ON products(is_deleted, is_visible, date_added DESC);
CREATE INDEX IF NOT EXISTS idx_products_moderation_status ON products(moderation_status) WHERE is_deleted=false;
CREATE OR REPLACE FUNCTION products_search_trigger() RETURNS trigger AS $$
BEGIN
  NEW.search_vector := to_tsvector('simple', COALESCE(NEW.title,'') || ' ' || COALESCE(NEW.description,'') || ' ' || COALESCE(NEW.category,''));
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_products_search ON products;
CREATE TRIGGER trg_products_search BEFORE INSERT OR UPDATE ON products
  FOR EACH ROW EXECUTE FUNCTION products_search_trigger();
CREATE OR REPLACE FUNCTION sync_product_merchant_name() RETURNS trigger AS $$
BEGIN
  IF NEW.name IS DISTINCT FROM OLD.name THEN
    UPDATE products SET merchant_name = NEW.name WHERE merchant_id = NEW.id;
  END IF;
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_sync_product_merchant_name ON merchants;
CREATE TRIGGER trg_sync_product_merchant_name AFTER UPDATE OF name ON merchants
  FOR EACH ROW EXECUTE FUNCTION sync_product_merchant_name();
CREATE TABLE IF NOT EXISTS reels (
    id TEXT PRIMARY KEY,
    product_id TEXT REFERENCES products(id) ON DELETE SET NULL,
    video_uri TEXT NOT NULL,
    thumbnail_uri TEXT NOT NULL DEFAULT '',
    moderation_frame_urls JSONB NOT NULL DEFAULT '[]'::jsonb,
    audio_uri TEXT NOT NULL DEFAULT '',
    description TEXT NOT NULL DEFAULT '',
    title TEXT NOT NULL DEFAULT '',
    category TEXT NOT NULL DEFAULT '',
    language TEXT NOT NULL DEFAULT '',
    media_type TEXT NOT NULL DEFAULT '',
    mime_type TEXT NOT NULL DEFAULT '',
    file_size BIGINT NOT NULL DEFAULT 0,
    duration_seconds INTEGER NOT NULL DEFAULT 0,
    width INTEGER NOT NULL DEFAULT 0,
    height INTEGER NOT NULL DEFAULT 0,
    views_count INTEGER NOT NULL DEFAULT 0,
    likes_count INTEGER NOT NULL DEFAULT 0,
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
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS comments_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS title TEXT NOT NULL DEFAULT '';
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS category TEXT NOT NULL DEFAULT '';
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS language TEXT NOT NULL DEFAULT '';
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS media_type TEXT NOT NULL DEFAULT '';
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS mime_type TEXT NOT NULL DEFAULT '';
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS file_size BIGINT NOT NULL DEFAULT 0;
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS duration_seconds INTEGER NOT NULL DEFAULT 0;
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS width INTEGER NOT NULL DEFAULT 0;
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS height INTEGER NOT NULL DEFAULT 0;
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS moderation_status TEXT NOT NULL DEFAULT 'approved';
ALTER TABLE IF EXISTS reels ADD COLUMN IF NOT EXISTS moderation_frame_urls JSONB NOT NULL DEFAULT '[]'::jsonb;
CREATE INDEX IF NOT EXISTS idx_reels_media_metadata ON reels(media_type, duration_seconds) WHERE is_deleted=false AND is_visible=true;
CREATE INDEX IF NOT EXISTS idx_reels_moderation_status ON reels(moderation_status) WHERE is_deleted=false;
CREATE TABLE IF NOT EXISTS followers (
    id TEXT PRIMARY KEY,
    follower_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    following_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    created_at BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000,
    UNIQUE(follower_id, following_id)
);
CREATE INDEX IF NOT EXISTS idx_followers_follower ON followers(follower_id);
CREATE TABLE IF NOT EXISTS conversations (
    id TEXT PRIMARY KEY,
    user1_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    user2_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    other_user_name TEXT NOT NULL DEFAULT '',
    other_user_avatar TEXT NOT NULL DEFAULT '',
    last_message TEXT NOT NULL DEFAULT '',
    last_message_at BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000,
    is_online BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_seq BIGINT NOT NULL DEFAULT 0,
    UNIQUE(user1_id, user2_id)
);
CREATE INDEX IF NOT EXISTS idx_conversations_user1 ON conversations(user1_id);
CREATE INDEX IF NOT EXISTS idx_conversations_user2 ON conversations(user2_id);
CREATE INDEX IF NOT EXISTS idx_conversations_last ON conversations(last_message_at DESC);
CREATE INDEX IF NOT EXISTS idx_conversations_pair ON conversations(user1_id, user2_id);
CREATE TABLE IF NOT EXISTS messages (
    id TEXT PRIMARY KEY,
    conversation_id TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    sender_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    message_text TEXT NOT NULL DEFAULT '',
    message_type TEXT NOT NULL DEFAULT 'text',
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
CREATE UNIQUE INDEX IF NOT EXISTS ux_messages_conversation_idempotency ON messages(conversation_id, sender_id, idempotency_key) WHERE idempotency_key <> '';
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
CREATE TABLE IF NOT EXISTS reel_likes (
    id TEXT PRIMARY KEY,
    reel_id TEXT NOT NULL REFERENCES reels(id) ON DELETE CASCADE,
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    created_at BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000,
    UNIQUE(reel_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_reel_likes_reel ON reel_likes(reel_id);
CREATE INDEX IF NOT EXISTS idx_reel_likes_user ON reel_likes(user_id);
CREATE TABLE IF NOT EXISTS notifications (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    title TEXT NOT NULL,
    body TEXT NOT NULL,
    type TEXT NOT NULL DEFAULT 'INFO',
    is_read BOOLEAN NOT NULL DEFAULT FALSE,
    metadata_json TEXT NOT NULL DEFAULT '{}',
    created_at BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000
);
CREATE INDEX IF NOT EXISTS idx_notifications_user ON notifications(user_id, created_at DESC);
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
    duration_seconds INTEGER,
    ring_expires_at TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS idx_calls_caller ON calls(caller_id);
CREATE INDEX IF NOT EXISTS idx_calls_callee ON calls(callee_id);
CREATE INDEX IF NOT EXISTS idx_calls_channel ON calls(channel);
CREATE INDEX IF NOT EXISTS idx_calls_ring_expires ON calls(ring_expires_at) WHERE status = 'ringing';
ALTER TABLE IF EXISTS calls ADD COLUMN IF NOT EXISTS ring_expires_at TIMESTAMPTZ;
CREATE INDEX IF NOT EXISTS idx_calls_caller_created ON calls(caller_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_calls_callee_created ON calls(callee_id, created_at DESC);
CREATE TABLE IF NOT EXISTS subscriptions (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    plan_id TEXT NOT NULL,
    paypal_order_id TEXT,
    paypal_subscription_id TEXT,
    status TEXT NOT NULL DEFAULT 'pending',
    started_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE(user_id, plan_id, status)
);
CREATE INDEX IF NOT EXISTS idx_subs_user ON subscriptions(user_id);
CREATE UNIQUE INDEX IF NOT EXISTS ux_one_active_subscription_per_user ON subscriptions(user_id) WHERE status = 'active';
CREATE TABLE IF NOT EXISTS payments (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    subscription_id TEXT REFERENCES subscriptions(id) ON DELETE SET NULL,
    amount NUMERIC(12,2) NOT NULL,
    currency TEXT NOT NULL DEFAULT 'USD',
    provider TEXT NOT NULL DEFAULT 'paypal',
    status TEXT NOT NULL DEFAULT 'pending',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    paypal_event_id TEXT UNIQUE,
    paypal_order_id TEXT UNIQUE
);
CREATE INDEX IF NOT EXISTS idx_payments_user_created ON payments(user_id, created_at DESC);
CREATE UNIQUE INDEX IF NOT EXISTS ux_payments_paypal_event ON payments(paypal_event_id) WHERE paypal_event_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_payments_order ON payments(paypal_order_id) WHERE paypal_order_id IS NOT NULL;
CREATE TABLE IF NOT EXISTS delivery_companies (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    name_ar TEXT NOT NULL,
    logo_uri TEXT NOT NULL DEFAULT '',
    phone TEXT NOT NULL DEFAULT '',
    regions TEXT NOT NULL DEFAULT '[]',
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
CREATE TABLE IF NOT EXISTS ai_cache (
    cache_key TEXT PRIMARY KEY,
    cache_type TEXT NOT NULL,
    json_payload TEXT NOT NULL,
    created_at BIGINT NOT NULL,
    expires_at BIGINT NOT NULL,
    version INTEGER NOT NULL DEFAULT 1
);
CREATE INDEX IF NOT EXISTS idx_ai_cache_type ON ai_cache(cache_type, expires_at);
CREATE TABLE IF NOT EXISTS chat_history (
    id SERIAL PRIMARY KEY,
    user_id TEXT REFERENCES merchants(id) ON DELETE CASCADE,
    sender TEXT NOT NULL,
    message TEXT NOT NULL,
    timestamp BIGINT NOT NULL DEFAULT EXTRACT(EPOCH FROM NOW()) * 1000
);
CREATE INDEX IF NOT EXISTS idx_chat_history_user ON chat_history(user_id, timestamp ASC);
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
CREATE TABLE IF NOT EXISTS auth_identities (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    provider TEXT NOT NULL CHECK (provider IN ('email','google','firebase','facebook')),
    provider_subject TEXT NOT NULL,
    email TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE(provider, provider_subject)
);
CREATE INDEX IF NOT EXISTS idx_auth_identities_user ON auth_identities(user_id);
CREATE INDEX IF NOT EXISTS idx_auth_identities_provider ON auth_identities(provider, provider_subject);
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
CREATE INDEX IF NOT EXISTS idx_merchants_active_created ON merchants(is_banned, created_at DESC) WHERE is_banned=false;
CREATE INDEX IF NOT EXISTS idx_merchants_created ON merchants(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_reels_merchant_visible ON reels(merchant_id, is_deleted, is_visible, date_added DESC);
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE INDEX IF NOT EXISTS idx_products_title_trgm ON products USING gin (title gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_products_desc_trgm ON products USING gin (description gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_products_title_desc_trgm ON products USING gin (title gin_trgm_ops, description gin_trgm_ops);
INSERT INTO delivery_companies (id, name, name_ar, phone, regions) VALUES
('catm', 'CATM', 'كاتم', '212522000000', '["الدار البيضاء","الرباط","مراكش"]'),
('amana', 'Amana', 'أمانة', '212522111111', '["فاس","طنجة","أكادير"]')
ON CONFLICT (id) DO NOTHING;
CREATE OR REPLACE FUNCTION update_updated_at() RETURNS TRIGGER AS $$
BEGIN NEW.updated_at = NOW(); RETURN NEW; END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_products_updated ON products;
CREATE TRIGGER trg_products_updated BEFORE UPDATE ON products FOR EACH ROW EXECUTE FUNCTION update_updated_at();
DROP TRIGGER IF EXISTS trg_conversations_updated ON conversations;
CREATE TRIGGER trg_conversations_updated BEFORE UPDATE ON conversations FOR EACH ROW EXECUTE FUNCTION update_updated_at();
DROP VIEW IF EXISTS v_products_full;
CREATE OR REPLACE VIEW v_products_full AS
SELECT p.*, m.name AS merchant_verified_name, m.is_verified, m.has_subscription
FROM products p JOIN merchants m ON m.id = p.merchant_id
WHERE p.is_deleted = FALSE;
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
CREATE TABLE IF NOT EXISTS conversation_reads (
    conversation_id TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    last_read_seq BIGINT NOT NULL DEFAULT 0 CHECK (last_read_seq >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (conversation_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_conversation_reads_user ON conversation_reads(user_id, updated_at DESC);
CREATE TABLE IF NOT EXISTS media_assets (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    storage_kind TEXT NOT NULL DEFAULT 'local',
    local_path TEXT NOT NULL DEFAULT '',
    remote_public_id TEXT NOT NULL DEFAULT '',
    owner_id TEXT REFERENCES merchants(id) ON DELETE SET NULL,
    kind TEXT NOT NULL DEFAULT 'private',
    ref_table TEXT NOT NULL DEFAULT '',
    ref_id TEXT NOT NULL DEFAULT '',
    byte_size BIGINT NOT NULL DEFAULT 0,
    mime_type TEXT NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    deleted_at TIMESTAMPTZ,
    purged_at TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS idx_media_assets_alive ON media_assets(deleted_at) WHERE deleted_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_media_assets_ref ON media_assets(ref_table, ref_id);
CREATE INDEX IF NOT EXISTS idx_media_assets_owner ON media_assets(owner_id) WHERE deleted_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_media_assets_sweep ON media_assets(deleted_at) WHERE purged_at IS NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_media_assets_identity ON media_assets(storage_kind, local_path, remote_public_id, ref_table, ref_id);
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
CREATE OR REPLACE FUNCTION cascade_media_assets_on_owner_delete() RETURNS trigger AS $$
BEGIN
    UPDATE media_assets SET deleted_at = NOW(), purged_at = NULL
     WHERE owner_id = OLD.id AND deleted_at IS NULL;
    RETURN OLD;
END;
$$ LANGUAGE plpgsql;
CREATE OR REPLACE FUNCTION cascade_media_assets_on_ref_delete() RETURNS trigger AS $$
BEGIN
    UPDATE media_assets SET deleted_at = NOW(), purged_at = NULL
     WHERE ref_table = TG_ARGV[0] AND ref_id = OLD.id AND deleted_at IS NULL;
    RETURN OLD;
END;
$$ LANGUAGE plpgsql;
CREATE OR REPLACE FUNCTION cascade_media_assets_on_ref_soft_delete() RETURNS trigger AS $$
BEGIN
    UPDATE media_assets SET deleted_at = NOW(), purged_at = NULL
     WHERE ref_table = TG_ARGV[0] AND ref_id = NEW.id AND deleted_at IS NULL;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_media_assets_merchant_delete ON merchants;
CREATE TRIGGER trg_media_assets_merchant_delete AFTER DELETE ON merchants
FOR EACH ROW EXECUTE FUNCTION cascade_media_assets_on_owner_delete();
DROP TRIGGER IF EXISTS trg_media_assets_reel_delete ON reels;
CREATE TRIGGER trg_media_assets_reel_delete AFTER DELETE ON reels
FOR EACH ROW EXECUTE FUNCTION cascade_media_assets_on_ref_delete('reels');
DROP TRIGGER IF EXISTS trg_media_assets_product_delete ON products;
CREATE TRIGGER trg_media_assets_product_delete AFTER DELETE ON products
FOR EACH ROW EXECUTE FUNCTION cascade_media_assets_on_ref_delete('products');
DROP TRIGGER IF EXISTS trg_media_assets_reel_soft_delete ON reels;
CREATE TRIGGER trg_media_assets_reel_soft_delete
AFTER UPDATE OF is_deleted ON reels
FOR EACH ROW WHEN (NEW.is_deleted = true AND OLD.is_deleted = false)
EXECUTE FUNCTION cascade_media_assets_on_ref_soft_delete('reels');
DROP TRIGGER IF EXISTS trg_media_assets_product_soft_delete ON products;
CREATE TRIGGER trg_media_assets_product_soft_delete
AFTER UPDATE OF is_deleted ON products
FOR EACH ROW WHEN (NEW.is_deleted = true AND OLD.is_deleted = false)
EXECUTE FUNCTION cascade_media_assets_on_ref_soft_delete('products');
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_media_assets_storage_kind') THEN
        ALTER TABLE media_assets
            ADD CONSTRAINT chk_media_assets_storage_kind
            CHECK (storage_kind IN ('local','cloudinary','object'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_media_assets_kind') THEN
        ALTER TABLE media_assets
            ADD CONSTRAINT chk_media_assets_kind
            CHECK (kind IN ('product','reel','private','comment','avatar','chat'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_media_assets_byte_size') THEN
        ALTER TABLE media_assets
            ADD CONSTRAINT chk_media_assets_byte_size
            CHECK (byte_size >= 0 AND byte_size <= 67108864);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_duration_seconds') THEN
        ALTER TABLE reels
            ADD CONSTRAINT chk_reels_duration_seconds
            CHECK (duration_seconds >= 0 AND duration_seconds <= 180);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_dimensions') THEN
        ALTER TABLE reels
            ADD CONSTRAINT chk_reels_dimensions
            CHECK (width >= 0 AND width <= 8192 AND height >= 0 AND height <= 8192);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_file_size') THEN
        ALTER TABLE reels
            ADD CONSTRAINT chk_reels_file_size
            CHECK (file_size >= 0 AND file_size <= 67108864);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_media_type') THEN
        ALTER TABLE reels
            ADD CONSTRAINT chk_reels_media_type
            CHECK (media_type = '' OR media_type IN ('video','image','audio'));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_video_uri_len') THEN
        ALTER TABLE reels
            ADD CONSTRAINT chk_reels_video_uri_len CHECK (length(video_uri) <= 2048);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_thumbnail_uri_len') THEN
        ALTER TABLE reels
            ADD CONSTRAINT chk_reels_thumbnail_uri_len CHECK (length(thumbnail_uri) <= 2048);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_audio_uri_len') THEN
        ALTER TABLE reels
            ADD CONSTRAINT chk_reels_audio_uri_len CHECK (length(audio_uri) <= 2048);
    END IF;
END
$$;
