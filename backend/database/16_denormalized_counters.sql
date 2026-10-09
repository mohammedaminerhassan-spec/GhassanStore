-- 16_denormalized_counters.sql
--
-- Fixes the denormalized counters that the C++ controllers read but nothing
-- ever writes. Each of these was permanently 0 (or stale) before this file:
--
--   reels.comments_count      read in ReelController.cc (list + detail)
--   merchants.products_count  read in AdminController.cc / AiController.cc
--   merchants.reels_count     read in AdminController.cc / AiController.cc
--
-- Also closes the only real orphan gap in the schema: refresh_token_reuse
-- (13_refresh_family.sql) has no FK to merchants, so tombstones survived
-- account deletion. AuthController::deleteAccount also deletes these rows
-- explicitly; the FK is defence in depth for any other deletion path.

-- ---------------------------------------------------------------------------
-- 1. refresh_token_reuse: purge orphans, then attach the FK.
--    Must purge before adding the FK or ALTER TABLE fails.
-- ---------------------------------------------------------------------------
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

-- ---------------------------------------------------------------------------
-- 2. reels.comments_count
-- ---------------------------------------------------------------------------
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

-- ---------------------------------------------------------------------------
-- 3. merchants.products_count / reels_count / followers_count
--    Maintained on the child tables so they follow soft deletes too
--    (products.is_deleted, reels.is_deleted).
-- ---------------------------------------------------------------------------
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

-- SocialController already maintains followers_count via an atomic CTE, so
-- this trigger is a consistency backstop only. It must never double-count:
-- the CTE and the trigger both run, but each recomputes from scratch.
DROP TRIGGER IF EXISTS trg_sync_merchant_followers_count ON followers;
CREATE TRIGGER trg_sync_merchant_followers_count
AFTER INSERT OR DELETE ON followers
FOR EACH ROW EXECUTE FUNCTION sync_merchant_followers_count();

-- ---------------------------------------------------------------------------
-- 4. Backfill the currently-wrong values.
-- ---------------------------------------------------------------------------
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

-- ---------------------------------------------------------------------------
-- 5. Housekeeping: cleanup_expired_refresh_tokens() existed since
--    04_repair.sql but nothing ever called it, so both refresh_tokens and
--    refresh_token_reuse grew without bound. Schedule it with pg_cron when
--    available (Neon supports it); otherwise the application-level sweep in
--    main.cc still runs and now covers these tables too.
-- ---------------------------------------------------------------------------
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