-- =============================================================================
-- 0004_messaging_calls.sql
-- Conversations, read receipts, messages, and WebRTC call logs.
-- =============================================================================

CREATE TABLE conversations (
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

CREATE UNIQUE INDEX ux_conversations_pair
    ON conversations (LEAST(user1_id, user2_id), GREATEST(user1_id, user2_id));
CREATE INDEX idx_conversations_user1_cursor ON conversations (user1_id, last_message_at DESC, id DESC);
CREATE INDEX idx_conversations_user2_cursor ON conversations (user2_id, last_message_at DESC, id DESC);

CREATE TABLE conversation_reads (
    conversation_id TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    user_id         TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    last_read_seq   BIGINT NOT NULL DEFAULT 0 CHECK (last_read_seq >= 0),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (conversation_id, user_id)
);

CREATE TABLE messages (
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

CREATE UNIQUE INDEX ux_messages_conversation_idempotency
    ON messages (conversation_id, sender_id, idempotency_key)
    WHERE idempotency_key <> '';
CREATE UNIQUE INDEX ux_messages_conv_seq_unique
    ON messages (conversation_id, conversation_seq)
    WHERE conversation_seq > 0;
CREATE INDEX idx_messages_conv_seq_desc ON messages (conversation_id, conversation_seq DESC);
CREATE INDEX idx_messages_media_url ON messages (media_url) WHERE media_url <> '';

CREATE TABLE calls (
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

CREATE INDEX idx_calls_caller_created ON calls (caller_id, created_at DESC);
CREATE INDEX idx_calls_callee_created ON calls (callee_id, created_at DESC);
CREATE INDEX idx_calls_ring_expires ON calls (ring_expires_at) WHERE status = 'ringing';

CREATE TRIGGER trg_conversations_updated
    BEFORE UPDATE ON conversations FOR EACH ROW EXECUTE FUNCTION update_updated_at();
