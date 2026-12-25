-- 0069_messaging_calls_storage.sql
-- Consolidated forward-only schema. Safe on fresh databases and legacy SQLx 1..65 deployments.
-- =============================================================================
-- 0004_messaging_calls.sql
-- Conversations, read receipts, messages, and WebRTC call logs.
-- =============================================================================

CREATE TABLE IF NOT EXISTS conversations (
    id              TEXT PRIMARY KEY,
    user1_id        TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    user2_id        TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    last_message    TEXT NOT NULL DEFAULT '',
    last_message_at BIGINT NOT NULL DEFAULT (EXTRACT(EPOCH FROM NOW()) * 1000)::bigint,
    last_seq        BIGINT NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_no_self_conversation CHECK (user1_id <> user2_id)
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_conversations_pair
    ON conversations (LEAST(user1_id, user2_id), GREATEST(user1_id, user2_id));
CREATE INDEX IF NOT EXISTS idx_conversations_user1_cursor ON conversations (user1_id, last_message_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_conversations_user2_cursor ON conversations (user2_id, last_message_at DESC, id DESC);

CREATE TABLE IF NOT EXISTS conversation_reads (
    conversation_id TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    user_id         TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    last_read_seq   BIGINT NOT NULL DEFAULT 0 CHECK (last_read_seq >= 0),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (conversation_id, user_id)
);

CREATE TABLE IF NOT EXISTS messages (
    id               TEXT PRIMARY KEY,
    conversation_id  TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    sender_id        TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    message_text     TEXT NOT NULL DEFAULT '',
    message_type     TEXT NOT NULL DEFAULT 'text',
    media_url        TEXT NOT NULL DEFAULT '',
    is_read          BOOLEAN NOT NULL DEFAULT FALSE,
    timestamp        BIGINT NOT NULL DEFAULT (EXTRACT(EPOCH FROM NOW()) * 1000)::bigint,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    idempotency_key  TEXT NOT NULL DEFAULT '',
    status           TEXT NOT NULL DEFAULT 'SENT',
    conversation_seq BIGINT NOT NULL DEFAULT 0,
    duration_seconds INTEGER NOT NULL DEFAULT 0 CHECK (duration_seconds BETWEEN 0 AND 86400),
    file_name        TEXT NOT NULL DEFAULT '',
    file_size        BIGINT NOT NULL DEFAULT 0 CHECK (file_size BETWEEN 0 AND 16777216),
    mime_type        TEXT NOT NULL DEFAULT '',
    thumbnail_url    TEXT NOT NULL DEFAULT '',
    product_json     TEXT NOT NULL DEFAULT ''
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_messages_conversation_idempotency
    ON messages (conversation_id, sender_id, idempotency_key)
    WHERE idempotency_key <> '';
CREATE UNIQUE INDEX IF NOT EXISTS ux_messages_conv_seq_unique
    ON messages (conversation_id, conversation_seq)
    WHERE conversation_seq > 0;
CREATE INDEX IF NOT EXISTS idx_messages_conv_seq_desc ON messages (conversation_id, conversation_seq DESC);
CREATE INDEX IF NOT EXISTS idx_messages_media_url ON messages (media_url) WHERE media_url <> '';

CREATE TABLE IF NOT EXISTS calls (
    id               BIGSERIAL PRIMARY KEY,
    channel          TEXT NOT NULL UNIQUE,
    caller_id        TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    callee_id        TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    call_type        TEXT NOT NULL DEFAULT 'voice' CHECK (call_type IN ('voice', 'video')),
    status           TEXT NOT NULL DEFAULT 'ringing'
        CHECK (status IN ('ringing', 'accepted', 'declined', 'ended', 'failed', 'missed')),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    accepted_at      TIMESTAMPTZ,
    ended_at         TIMESTAMPTZ,
    duration_seconds INTEGER,
    ring_expires_at  TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_calls_caller_created ON calls (caller_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_calls_callee_created ON calls (callee_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_calls_ring_expires ON calls (ring_expires_at) WHERE status = 'ringing';

DROP TRIGGER IF EXISTS trg_conversations_updated ON conversations;
CREATE TRIGGER trg_conversations_updated BEFORE UPDATE ON conversations FOR EACH ROW EXECUTE FUNCTION update_updated_at();

ALTER TABLE conversations ADD COLUMN IF NOT EXISTS last_seq BIGINT NOT NULL DEFAULT 0;
ALTER TABLE messages ADD COLUMN IF NOT EXISTS idempotency_key TEXT NOT NULL DEFAULT '';
ALTER TABLE messages ADD COLUMN IF NOT EXISTS conversation_seq BIGINT NOT NULL DEFAULT 0;
ALTER TABLE messages ADD COLUMN IF NOT EXISTS duration_seconds INTEGER NOT NULL DEFAULT 0;
ALTER TABLE messages ADD COLUMN IF NOT EXISTS file_name TEXT NOT NULL DEFAULT '';
ALTER TABLE messages ADD COLUMN IF NOT EXISTS file_size BIGINT NOT NULL DEFAULT 0;
ALTER TABLE messages ADD COLUMN IF NOT EXISTS mime_type TEXT NOT NULL DEFAULT '';
ALTER TABLE messages ADD COLUMN IF NOT EXISTS thumbnail_url TEXT NOT NULL DEFAULT '';
ALTER TABLE messages ADD COLUMN IF NOT EXISTS product_json TEXT NOT NULL DEFAULT '';
ALTER TABLE messages ADD COLUMN IF NOT EXISTS status TEXT NOT NULL DEFAULT 'SENT';
CREATE UNIQUE INDEX IF NOT EXISTS ux_messages_conversation_idempotency
    ON messages(conversation_id,sender_id,idempotency_key) WHERE idempotency_key<>'';
CREATE UNIQUE INDEX IF NOT EXISTS ux_messages_conv_seq_unique
    ON messages(conversation_id,conversation_seq) WHERE conversation_seq>0;
CREATE INDEX IF NOT EXISTS idx_messages_conv_seq_desc ON messages(conversation_id,conversation_seq DESC);

CREATE OR REPLACE FUNCTION conversations_last_seq_after_delete() RETURNS trigger AS $$
BEGIN
    UPDATE conversations
       SET last_seq=COALESCE((SELECT MAX(conversation_seq) FROM messages WHERE conversation_id=OLD.conversation_id),0)
     WHERE id=OLD.conversation_id;
    RETURN OLD;
END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_messages_seq_recalc_after_delete ON messages;
CREATE TRIGGER trg_messages_seq_recalc_after_delete
    AFTER DELETE ON messages FOR EACH ROW EXECUTE FUNCTION conversations_last_seq_after_delete();

CREATE TABLE IF NOT EXISTS media_assets (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    storage_kind TEXT NOT NULL DEFAULT 'local',
    local_path TEXT NOT NULL DEFAULT '',
    remote_public_id TEXT NOT NULL DEFAULT '',
    bucket TEXT NOT NULL DEFAULT '',
    object_key TEXT NOT NULL DEFAULT '',
    public_url TEXT NOT NULL DEFAULT '',
    etag TEXT NOT NULL DEFAULT '',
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
ALTER TABLE media_assets ADD COLUMN IF NOT EXISTS bucket TEXT NOT NULL DEFAULT '';
ALTER TABLE media_assets ADD COLUMN IF NOT EXISTS object_key TEXT NOT NULL DEFAULT '';
ALTER TABLE media_assets ADD COLUMN IF NOT EXISTS public_url TEXT NOT NULL DEFAULT '';
ALTER TABLE media_assets ADD COLUMN IF NOT EXISTS etag TEXT NOT NULL DEFAULT '';
CREATE INDEX IF NOT EXISTS idx_media_assets_ref ON media_assets(ref_table,ref_id);
CREATE INDEX IF NOT EXISTS idx_media_assets_owner ON media_assets(owner_id) WHERE deleted_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_media_assets_sweep ON media_assets(deleted_at) WHERE purged_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_media_assets_object_key ON media_assets(object_key) WHERE object_key<>'';
CREATE UNIQUE INDEX IF NOT EXISTS ux_media_assets_object_key
    ON media_assets(bucket,object_key) WHERE object_key<>'';

CREATE TABLE IF NOT EXISTS user_upload_bytes (
    user_id TEXT PRIMARY KEY REFERENCES merchants(id) ON DELETE CASCADE,
    day DATE NOT NULL,
    bytes BIGINT NOT NULL DEFAULT 0 CHECK(bytes>=0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE TABLE IF NOT EXISTS upload_reservations (
    object_key TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    kind TEXT NOT NULL,
    content_type TEXT NOT NULL,
    byte_size BIGINT NOT NULL CHECK(byte_size>0),
    public_url TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_upload_reservations_user_expiry ON upload_reservations(user_id,expires_at);

-- Legacy DBs may already have these helpers with different signatures/return
-- types; drop by name (any signature) so CREATE OR REPLACE below can proceed.
DO $$
DECLARE r RECORD;
BEGIN
    FOR r IN SELECT p.oid::regprocedure::text AS sig
               FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
              WHERE n.nspname = 'public'
                AND p.proname IN ('reserve_upload_bytes', 'release_upload_bytes')
    LOOP
        EXECUTE 'DROP FUNCTION IF EXISTS ' || r.sig;
    END LOOP;
END $$;

CREATE OR REPLACE FUNCTION reserve_upload_bytes(p_user TEXT,p_bytes BIGINT,p_max_bytes BIGINT)
RETURNS BOOLEAN AS $$
DECLARE v_day DATE:=(NOW() AT TIME ZONE 'UTC')::date; v_reserved BOOLEAN;
BEGIN
    IF p_bytes<=0 OR p_max_bytes<0 THEN RETURN FALSE; END IF;
    INSERT INTO user_upload_bytes(user_id,day,bytes)
    VALUES(p_user,v_day,p_bytes)
    ON CONFLICT(user_id) DO UPDATE SET
        bytes=CASE WHEN user_upload_bytes.day=v_day THEN user_upload_bytes.bytes+EXCLUDED.bytes ELSE EXCLUDED.bytes END,
        day=v_day,updated_at=NOW()
    WHERE (CASE WHEN user_upload_bytes.day=v_day THEN user_upload_bytes.bytes ELSE 0 END)+EXCLUDED.bytes<=p_max_bytes
    RETURNING TRUE INTO v_reserved;
    RETURN COALESCE(v_reserved,FALSE);
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION release_upload_bytes(p_user TEXT,p_bytes BIGINT)
RETURNS VOID AS $$
BEGIN
    UPDATE user_upload_bytes
       SET bytes=GREATEST(bytes-GREATEST(p_bytes,0),0),updated_at=NOW()
     WHERE user_id=p_user AND day=(NOW() AT TIME ZONE 'UTC')::date;
END;
$$ LANGUAGE plpgsql;
