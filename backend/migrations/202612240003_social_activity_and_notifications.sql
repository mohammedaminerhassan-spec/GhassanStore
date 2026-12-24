-- 0068_social_notifications.sql
-- Consolidated forward-only schema. Safe on fresh databases and legacy SQLx 1..65 deployments.
-- =============================================================================
-- 0003_social_notifications.sql
-- Followers, reel likes, comments, notifications, and counter sync triggers.
-- =============================================================================

CREATE TABLE IF NOT EXISTS followers (
    id           TEXT PRIMARY KEY,
    follower_id  TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    following_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    created_at   BIGINT NOT NULL DEFAULT (EXTRACT(EPOCH FROM NOW()) * 1000)::bigint,
    UNIQUE (follower_id, following_id),
    CONSTRAINT chk_no_self_follow CHECK (follower_id <> following_id)
);

CREATE INDEX IF NOT EXISTS idx_followers_following ON followers (following_id);

CREATE TABLE IF NOT EXISTS reel_likes (
    id         TEXT PRIMARY KEY,
    reel_id    TEXT NOT NULL REFERENCES reels(id) ON DELETE CASCADE,
    user_id    TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    created_at BIGINT NOT NULL DEFAULT (EXTRACT(EPOCH FROM NOW()) * 1000)::bigint,
    UNIQUE (reel_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_reel_likes_user ON reel_likes (user_id);

CREATE TABLE IF NOT EXISTS comments (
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

CREATE INDEX IF NOT EXISTS idx_comments_reel_approved_ts ON comments (reel_id, timestamp ASC)
    WHERE moderation_status = 'approved';

CREATE TABLE IF NOT EXISTS notifications (
    id            TEXT PRIMARY KEY,
    user_id       TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    title         TEXT NOT NULL,
    body          TEXT NOT NULL,
    type          TEXT NOT NULL DEFAULT 'INFO',
    is_read       BOOLEAN NOT NULL DEFAULT FALSE,
    metadata_json TEXT NOT NULL DEFAULT '{}',
    created_at    BIGINT NOT NULL DEFAULT (EXTRACT(EPOCH FROM NOW()) * 1000)::bigint
);

CREATE INDEX IF NOT EXISTS idx_notifications_user_created_id ON notifications (user_id, created_at DESC, id DESC);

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

DROP TRIGGER IF EXISTS trg_sync_merchant_comments_denorm ON merchants;
CREATE TRIGGER trg_sync_merchant_comments_denorm AFTER UPDATE OF name, avatar_uri ON merchants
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

DROP TRIGGER IF EXISTS trg_sync_reel_likes_count ON reel_likes;
CREATE TRIGGER trg_sync_reel_likes_count AFTER INSERT OR DELETE ON reel_likes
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

DROP TRIGGER IF EXISTS trg_sync_reel_comments_count ON comments;
CREATE TRIGGER trg_sync_reel_comments_count AFTER INSERT OR DELETE ON comments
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

DROP TRIGGER IF EXISTS trg_sync_merchant_followers_count ON followers;
CREATE TRIGGER trg_sync_merchant_followers_count AFTER INSERT OR DELETE ON followers
    FOR EACH ROW EXECUTE FUNCTION sync_merchant_followers_count();

ALTER TABLE comments ADD COLUMN IF NOT EXISTS moderation_status TEXT NOT NULL DEFAULT 'approved';
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_comments_moderation_status') THEN
        ALTER TABLE comments ADD CONSTRAINT chk_comments_moderation_status
            CHECK (moderation_status IN ('pending','approved','rejected')) NOT VALID;
    END IF;
END $$;
CREATE INDEX IF NOT EXISTS idx_comments_pending_review
    ON comments (created_at DESC, id DESC) WHERE moderation_status = 'pending';

CREATE OR REPLACE FUNCTION sync_merchant_products_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.is_deleted = FALSE THEN UPDATE merchants SET products_count=GREATEST(products_count-1,0) WHERE id=OLD.merchant_id; END IF;
        RETURN OLD;
    ELSIF TG_OP = 'INSERT' THEN
        IF NEW.is_deleted = FALSE THEN UPDATE merchants SET products_count=products_count+1 WHERE id=NEW.merchant_id; END IF;
        RETURN NEW;
    END IF;
    IF OLD.is_deleted = FALSE AND (NEW.is_deleted = TRUE OR OLD.merchant_id IS DISTINCT FROM NEW.merchant_id) THEN
        UPDATE merchants SET products_count=GREATEST(products_count-1,0) WHERE id=OLD.merchant_id;
    END IF;
    IF NEW.is_deleted = FALSE AND (OLD.is_deleted = TRUE OR OLD.merchant_id IS DISTINCT FROM NEW.merchant_id) THEN
        UPDATE merchants SET products_count=products_count+1 WHERE id=NEW.merchant_id;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION sync_merchant_reels_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.is_deleted = FALSE THEN UPDATE merchants SET reels_count=GREATEST(reels_count-1,0) WHERE id=OLD.merchant_id; END IF;
        RETURN OLD;
    ELSIF TG_OP = 'INSERT' THEN
        IF NEW.is_deleted = FALSE THEN UPDATE merchants SET reels_count=reels_count+1 WHERE id=NEW.merchant_id; END IF;
        RETURN NEW;
    END IF;
    IF OLD.is_deleted = FALSE AND (NEW.is_deleted = TRUE OR OLD.merchant_id IS DISTINCT FROM NEW.merchant_id) THEN
        UPDATE merchants SET reels_count=GREATEST(reels_count-1,0) WHERE id=OLD.merchant_id;
    END IF;
    IF NEW.is_deleted = FALSE AND (OLD.is_deleted = TRUE OR OLD.merchant_id IS DISTINCT FROM NEW.merchant_id) THEN
        UPDATE merchants SET reels_count=reels_count+1 WHERE id=NEW.merchant_id;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_sync_merchant_products_count ON products;
CREATE TRIGGER trg_sync_merchant_products_count
    AFTER INSERT OR DELETE OR UPDATE OF merchant_id, is_deleted ON products
    FOR EACH ROW EXECUTE FUNCTION sync_merchant_products_count();
DROP TRIGGER IF EXISTS trg_sync_merchant_reels_count ON reels;
CREATE TRIGGER trg_sync_merchant_reels_count
    AFTER INSERT OR DELETE OR UPDATE OF merchant_id, is_deleted ON reels
    FOR EACH ROW EXECUTE FUNCTION sync_merchant_reels_count();

CREATE OR REPLACE FUNCTION sync_reel_comments_count() RETURNS trigger AS $$
DECLARE v_id TEXT; v_delta INTEGER := 0;
BEGIN
    IF TG_OP='INSERT' THEN
        IF NEW.moderation_status='approved' THEN v_id:=NEW.reel_id; v_delta:=1; END IF;
    ELSIF TG_OP='DELETE' THEN
        IF OLD.moderation_status='approved' THEN v_id:=OLD.reel_id; v_delta:=-1; END IF;
    ELSE
        IF OLD.moderation_status='approved' AND NEW.moderation_status<>'approved' THEN v_id:=OLD.reel_id; v_delta:=-1;
        ELSIF OLD.moderation_status<>'approved' AND NEW.moderation_status='approved' THEN v_id:=NEW.reel_id; v_delta:=1;
        END IF;
    END IF;
    IF v_delta<>0 THEN UPDATE reels SET comments_count=GREATEST(comments_count+v_delta,0) WHERE id=v_id; END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_sync_reel_comments_count ON comments;
CREATE TRIGGER trg_sync_reel_comments_count
    AFTER INSERT OR DELETE OR UPDATE OF moderation_status ON comments
    FOR EACH ROW EXECUTE FUNCTION sync_reel_comments_count();

CREATE OR REPLACE FUNCTION sync_merchant_followers_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP='INSERT' THEN UPDATE merchants SET followers_count=followers_count+1 WHERE id=NEW.following_id;
    ELSIF TG_OP='DELETE' THEN UPDATE merchants SET followers_count=GREATEST(followers_count-1,0) WHERE id=OLD.following_id;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_sync_merchant_followers_count ON followers;
CREATE TRIGGER trg_sync_merchant_followers_count
    AFTER INSERT OR DELETE ON followers
    FOR EACH ROW EXECUTE FUNCTION sync_merchant_followers_count();

CREATE OR REPLACE FUNCTION reconcile_denormalized_counters(p_batch_size INTEGER DEFAULT 500)
RETURNS BIGINT AS $$
DECLARE
    v_batch INTEGER:=GREATEST(COALESCE(p_batch_size,500),1);
    v_cursor TEXT:='';
    v_next TEXT;
    v_rows BIGINT;
    v_total BIGINT:=0;
BEGIN
    CREATE TEMP TABLE IF NOT EXISTS gs_reconcile_batch(id TEXT PRIMARY KEY) ON COMMIT DROP;
    LOOP
        TRUNCATE gs_reconcile_batch;
        INSERT INTO gs_reconcile_batch(id)
        SELECT id FROM merchants WHERE id>v_cursor ORDER BY id LIMIT v_batch;
        SELECT MAX(id) INTO v_next FROM gs_reconcile_batch;
        EXIT WHEN v_next IS NULL;
        WITH changed AS (
            UPDATE merchants m
               SET products_count=(SELECT COUNT(*) FROM products p WHERE p.merchant_id=m.id AND NOT p.is_deleted),
                   reels_count=(SELECT COUNT(*) FROM reels r WHERE r.merchant_id=m.id AND NOT r.is_deleted),
                   followers_count=(SELECT COUNT(*) FROM followers f WHERE f.following_id=m.id)
              FROM gs_reconcile_batch b WHERE b.id=m.id
            RETURNING 1
        ) SELECT COUNT(*) INTO v_rows FROM changed;
        v_total:=v_total+v_rows;
        v_cursor:=v_next;
    END LOOP;
    UPDATE reels r
       SET likes_count=(SELECT COUNT(*) FROM reel_likes l WHERE l.reel_id=r.id),
           comments_count=(SELECT COUNT(*) FROM comments c WHERE c.reel_id=r.id AND c.moderation_status='approved');
    RETURN v_total;
END;
$$ LANGUAGE plpgsql;
SELECT reconcile_denormalized_counters(500);
