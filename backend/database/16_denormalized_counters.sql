DELETE FROM refresh_token_reuse rt
 WHERE NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id = rt.user_id);
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'refresh_token_reuse_user_fk'
    ) THEN
        ALTER TABLE refresh_token_reuse
            ADD CONSTRAINT refresh_token_reuse_user_fk
            FOREIGN KEY (user_id) REFERENCES merchants(id) ON DELETE CASCADE;
    END IF;
END
$$;
CREATE OR REPLACE FUNCTION sync_reel_comments_count() RETURNS trigger AS $$
DECLARE
    v_reel TEXT := COALESCE(NEW.reel_id, OLD.reel_id);
BEGIN
    UPDATE reels
       SET comments_count = (
               SELECT count(*) FROM comments c WHERE c.reel_id = v_reel
           )
     WHERE id = v_reel;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_sync_reel_comments_count ON comments;
CREATE TRIGGER trg_sync_reel_comments_count
AFTER INSERT OR DELETE ON comments
FOR EACH ROW EXECUTE FUNCTION sync_reel_comments_count();
CREATE OR REPLACE FUNCTION sync_merchant_products_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        UPDATE merchants SET products_count = (
            SELECT count(*) FROM products p
             WHERE p.merchant_id = OLD.merchant_id AND p.is_deleted = false
        ) WHERE id = OLD.merchant_id;
        RETURN OLD;
    END IF;
    -- INSERT, and UPDATE whenever merchant_id or is_deleted changed.
    IF TG_OP = 'UPDATE'
       AND NEW.merchant_id IS NOT DISTINCT FROM OLD.merchant_id
       AND NEW.is_deleted IS NOT DISTINCT FROM OLD.is_deleted THEN
        RETURN NEW;
    END IF;
    UPDATE merchants SET products_count = (
        SELECT count(*) FROM products p
         WHERE p.merchant_id = NEW.merchant_id AND p.is_deleted = false
    ) WHERE id = NEW.merchant_id;
    IF TG_OP = 'UPDATE' AND OLD.merchant_id IS NOT DISTINCT FROM NEW.merchant_id THEN
        RETURN NEW;
    END IF;
    -- merchant_id moved: fix the old owner too.
    UPDATE merchants SET products_count = (
        SELECT count(*) FROM products p
         WHERE p.merchant_id = OLD.merchant_id AND p.is_deleted = false
    ) WHERE id = OLD.merchant_id;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
CREATE OR REPLACE FUNCTION sync_merchant_reels_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        UPDATE merchants SET reels_count = (
            SELECT count(*) FROM reels r
             WHERE r.merchant_id = OLD.merchant_id AND r.is_deleted = false
        ) WHERE id = OLD.merchant_id;
        RETURN OLD;
    END IF;
    IF TG_OP = 'UPDATE'
       AND NEW.merchant_id IS NOT DISTINCT FROM OLD.merchant_id
       AND NEW.is_deleted IS NOT DISTINCT FROM OLD.is_deleted THEN
        RETURN NEW;
    END IF;
    UPDATE merchants SET reels_count = (
        SELECT count(*) FROM reels r
         WHERE r.merchant_id = NEW.merchant_id AND r.is_deleted = false
    ) WHERE id = NEW.merchant_id;
    IF TG_OP = 'UPDATE' AND OLD.merchant_id IS NOT DISTINCT FROM NEW.merchant_id THEN
        RETURN NEW;
    END IF;
    UPDATE merchants SET reels_count = (
        SELECT count(*) FROM reels r
         WHERE r.merchant_id = OLD.merchant_id AND r.is_deleted = false
    ) WHERE id = OLD.merchant_id;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
CREATE OR REPLACE FUNCTION sync_merchant_followers_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        UPDATE merchants SET followers_count = (
            SELECT count(*) FROM followers f WHERE f.following_id = OLD.following_id
        ) WHERE id = OLD.following_id;
        RETURN OLD;
    END IF;
    UPDATE merchants SET followers_count = (
        SELECT count(*) FROM followers f WHERE f.following_id = NEW.following_id
    ) WHERE id = NEW.following_id;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_sync_merchant_products_count ON products;
CREATE TRIGGER trg_sync_merchant_products_count
AFTER INSERT OR UPDATE OF merchant_id, is_deleted OR DELETE ON products
FOR EACH ROW EXECUTE FUNCTION sync_merchant_products_count();
DROP TRIGGER IF EXISTS trg_sync_merchant_reels_count ON reels;
CREATE TRIGGER trg_sync_merchant_reels_count
AFTER INSERT OR UPDATE OF merchant_id, is_deleted OR DELETE ON reels
FOR EACH ROW EXECUTE FUNCTION sync_merchant_reels_count();
DROP TRIGGER IF EXISTS trg_sync_merchant_followers_count ON followers;
CREATE TRIGGER trg_sync_merchant_followers_count
AFTER INSERT OR DELETE ON followers
FOR EACH ROW EXECUTE FUNCTION sync_merchant_followers_count();
UPDATE reels r
   SET comments_count = (
       SELECT count(*) FROM comments c WHERE c.reel_id = r.id
   )
 WHERE r.comments_count IS DISTINCT FROM (
       SELECT count(*) FROM comments c WHERE c.reel_id = r.id
   );
UPDATE merchants m
   SET products_count = (
       SELECT count(*) FROM products p
        WHERE p.merchant_id = m.id AND p.is_deleted = false
   )
 WHERE m.products_count IS DISTINCT FROM (
       SELECT count(*) FROM products p
        WHERE p.merchant_id = m.id AND p.is_deleted = false
   );
UPDATE merchants m
   SET reels_count = (
       SELECT count(*) FROM reels r
        WHERE r.merchant_id = m.id AND r.is_deleted = false
   )
 WHERE m.reels_count IS DISTINCT FROM (
       SELECT count(*) FROM reels r
        WHERE r.merchant_id = m.id AND r.is_deleted = false
   );
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_available_extensions WHERE name = 'pg_cron') THEN
        IF NOT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pg_cron') THEN
            CREATE EXTENSION IF NOT EXISTS pg_cron;
        END IF;
        IF NOT EXISTS (SELECT 1 FROM cron.job WHERE jobname = 'gs_cleanup_tokens') THEN
            PERFORM cron.schedule('gs_cleanup_tokens', '*/15 * * * *',
                                 'SELECT cleanup_expired_refresh_tokens()');
        END IF;
    END IF;
EXCEPTION WHEN OTHERS THEN
    RAISE NOTICE 'pg_cron unavailable, skipping token cleanup schedule: %', SQLERRM;
END
$$;