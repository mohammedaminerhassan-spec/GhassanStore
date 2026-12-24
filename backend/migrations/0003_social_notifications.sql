-- =============================================================================
-- 0003_social_notifications.sql
-- Followers, reel likes, comments, notifications, and counter sync triggers.
-- =============================================================================

CREATE TABLE followers (
    id           TEXT PRIMARY KEY,
    follower_id  TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    following_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    created_at   BIGINT NOT NULL DEFAULT (EXTRACT(EPOCH FROM NOW()) * 1000)::bigint,
    UNIQUE (follower_id, following_id),
    CONSTRAINT chk_no_self_follow CHECK (follower_id <> following_id)
);

CREATE INDEX idx_followers_following ON followers (following_id);

CREATE TABLE reel_likes (
    id         TEXT PRIMARY KEY,
    reel_id    TEXT NOT NULL REFERENCES reels(id) ON DELETE CASCADE,
    user_id    TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    created_at BIGINT NOT NULL DEFAULT (EXTRACT(EPOCH FROM NOW()) * 1000)::bigint,
    UNIQUE (reel_id, user_id)
);

CREATE INDEX idx_reel_likes_user ON reel_likes (user_id);

CREATE TABLE comments (
    id                TEXT PRIMARY KEY,
    reel_id           TEXT NOT NULL REFERENCES reels(id) ON DELETE CASCADE,
    merchant_id       TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    merchant_name     TEXT NOT NULL,
    merchant_avatar   TEXT NOT NULL DEFAULT '',
    comment_text      TEXT NOT NULL,
    image_url         TEXT NOT NULL DEFAULT '',
    moderation_status TEXT NOT NULL DEFAULT 'approved'
        CHECK (moderation_status IN ('pending', 'approved', 'rejected')),
    timestamp         BIGINT NOT NULL DEFAULT (EXTRACT(EPOCH FROM NOW()) * 1000)::bigint,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_comments_reel_approved_ts ON comments (reel_id, timestamp ASC)
    WHERE moderation_status = 'approved';

CREATE TABLE notifications (
    id            TEXT PRIMARY KEY,
    user_id       TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    title         TEXT NOT NULL,
    body          TEXT NOT NULL,
    type          TEXT NOT NULL DEFAULT 'INFO',
    is_read       BOOLEAN NOT NULL DEFAULT FALSE,
    metadata_json TEXT NOT NULL DEFAULT '{}',
    created_at    BIGINT NOT NULL DEFAULT (EXTRACT(EPOCH FROM NOW()) * 1000)::bigint
);

CREATE INDEX idx_notifications_user_created_id ON notifications (user_id, created_at DESC, id DESC);

CREATE OR REPLACE FUNCTION sync_merchant_comments_denorm() RETURNS trigger AS $$
BEGIN
    IF NEW.name IS DISTINCT FROM OLD.name OR NEW.avatar_uri IS DISTINCT FROM OLD.avatar_uri THEN
        UPDATE comments
           SET merchant_name = NEW.name,
               merchant_avatar = COALESCE(NEW.avatar_uri, '')
         WHERE merchant_id = NEW.id;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_sync_merchant_comments_denorm
    AFTER UPDATE OF name, avatar_uri ON merchants
    FOR EACH ROW EXECUTE FUNCTION sync_merchant_comments_denorm();

CREATE OR REPLACE FUNCTION sync_reel_likes_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        UPDATE reels SET likes_count = likes_count + 1 WHERE id = NEW.reel_id;
    ELSIF TG_OP = 'DELETE' THEN
        UPDATE reels SET likes_count = GREATEST(likes_count - 1, 0) WHERE id = OLD.reel_id;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_sync_reel_likes_count
    AFTER INSERT OR DELETE ON reel_likes
    FOR EACH ROW EXECUTE FUNCTION sync_reel_likes_count();

CREATE OR REPLACE FUNCTION sync_reel_comments_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        UPDATE reels SET comments_count = comments_count + 1 WHERE id = NEW.reel_id;
    ELSIF TG_OP = 'DELETE' THEN
        UPDATE reels SET comments_count = GREATEST(comments_count - 1, 0) WHERE id = OLD.reel_id;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_sync_reel_comments_count
    AFTER INSERT OR DELETE ON comments
    FOR EACH ROW EXECUTE FUNCTION sync_reel_comments_count();

CREATE OR REPLACE FUNCTION sync_merchant_followers_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        UPDATE merchants SET followers_count = followers_count + 1 WHERE id = NEW.following_id;
    ELSIF TG_OP = 'DELETE' THEN
        UPDATE merchants SET followers_count = GREATEST(followers_count - 1, 0) WHERE id = OLD.following_id;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_sync_merchant_followers_count
    AFTER INSERT OR DELETE ON followers
    FOR EACH ROW EXECUTE FUNCTION sync_merchant_followers_count();
