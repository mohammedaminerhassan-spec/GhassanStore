CREATE OR REPLACE FUNCTION sync_merchant_products_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.is_deleted = false THEN
            UPDATE merchants SET products_count = GREATEST(products_count - 1, 0) WHERE id = OLD.merchant_id;
        END IF;
        RETURN OLD;
    END IF;
    IF TG_OP = 'UPDATE' THEN
        IF OLD.is_deleted = false AND NEW.is_deleted = false
           AND OLD.merchant_id IS NOT DISTINCT FROM NEW.merchant_id THEN
            RETURN NEW;
        END IF;
        IF OLD.is_deleted = false AND (NEW.is_deleted = true OR OLD.merchant_id IS DISTINCT FROM NEW.merchant_id) THEN
            UPDATE merchants SET products_count = GREATEST(products_count - 1, 0) WHERE id = OLD.merchant_id;
        END IF;
        IF NEW.is_deleted = false AND (OLD.is_deleted = true OR OLD.merchant_id IS DISTINCT FROM NEW.merchant_id) THEN
            UPDATE merchants SET products_count = products_count + 1 WHERE id = NEW.merchant_id;
        END IF;
        RETURN NEW;
    END IF;
    IF NEW.is_deleted = false THEN
        UPDATE merchants SET products_count = products_count + 1 WHERE id = NEW.merchant_id;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION sync_merchant_reels_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.is_deleted = false THEN
            UPDATE merchants SET reels_count = GREATEST(reels_count - 1, 0) WHERE id = OLD.merchant_id;
        END IF;
        RETURN OLD;
    END IF;
    IF TG_OP = 'UPDATE' THEN
        IF OLD.is_deleted = false AND NEW.is_deleted = false
           AND OLD.merchant_id IS NOT DISTINCT FROM NEW.merchant_id THEN
            RETURN NEW;
        END IF;
        IF OLD.is_deleted = false AND (NEW.is_deleted = true OR OLD.merchant_id IS DISTINCT FROM NEW.merchant_id) THEN
            UPDATE merchants SET reels_count = GREATEST(reels_count - 1, 0) WHERE id = OLD.merchant_id;
        END IF;
        IF NEW.is_deleted = false AND (OLD.is_deleted = true OR OLD.merchant_id IS DISTINCT FROM NEW.merchant_id) THEN
            UPDATE merchants SET reels_count = reels_count + 1 WHERE id = NEW.merchant_id;
        END IF;
        RETURN NEW;
    END IF;
    IF NEW.is_deleted = false THEN
        UPDATE merchants SET reels_count = reels_count + 1 WHERE id = NEW.merchant_id;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION sync_reel_comments_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        UPDATE reels SET comments_count = comments_count + 1 WHERE id = NEW.reel_id;
    ELSE
        UPDATE reels SET comments_count = GREATEST(comments_count - 1, 0) WHERE id = OLD.reel_id;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION sync_merchant_followers_count() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        UPDATE merchants SET followers_count = followers_count + 1 WHERE id = NEW.following_id;
    ELSE
        UPDATE merchants SET followers_count = GREATEST(followers_count - 1, 0) WHERE id = OLD.following_id;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION reconcile_denormalized_counters(p_batch_size INTEGER DEFAULT 500)
RETURNS bigint AS $$
DECLARE
    v_batch CONSTANT integer := GREATEST(COALESCE(p_batch_size, 500), 1);
    v_total bigint := 0;
    v_rows bigint := 0;
    v_cursor TEXT := '';
    v_next TEXT;
    v_picked integer;
BEGIN
    -- Batch into a temp table so the cursor advances by the batch that was just
    -- processed. Computing max(id) over the whole remaining table jumped the
    -- cursor to the global maximum on the first pass, so the loop exited after
    -- exactly one batch and every counter past it stayed drifted forever.
    CREATE TEMP TABLE IF NOT EXISTS gs_reconcile_batch (id TEXT PRIMARY KEY) ON COMMIT DROP;
    LOOP
        TRUNCATE gs_reconcile_batch;
        INSERT INTO gs_reconcile_batch (id)
        SELECT m.id FROM merchants m
         WHERE m.id > v_cursor
         ORDER BY m.id
         LIMIT v_batch;
        GET DIAGNOSTICS v_picked = ROW_COUNT;
        EXIT WHEN v_picked = 0;
        SELECT max(b.id) INTO v_next FROM gs_reconcile_batch b;
        WITH picked AS (
            SELECT b.id FROM gs_reconcile_batch b
        ), upd AS (
            UPDATE merchants m
               SET products_count = COALESCE(pc.n, 0),
                   reels_count = COALESCE(rc.n, 0),
                   followers_count = COALESCE(fc.n, 0)
              FROM picked p
              LEFT JOIN LATERAL (SELECT count(*) AS n FROM products x WHERE x.merchant_id = p.id AND x.is_deleted = false) pc ON TRUE
              LEFT JOIN LATERAL (SELECT count(*) AS n FROM reels x WHERE x.merchant_id = p.id AND x.is_deleted = false) rc ON TRUE
              LEFT JOIN LATERAL (SELECT count(*) AS n FROM followers x WHERE x.following_id = p.id) fc ON TRUE
             WHERE m.id = p.id
               AND (m.products_count IS DISTINCT FROM COALESCE(pc.n, 0)
                 OR m.reels_count IS DISTINCT FROM COALESCE(rc.n, 0)
                 OR m.followers_count IS DISTINCT FROM COALESCE(fc.n, 0))
            RETURNING 1
        )
        SELECT count(*) INTO v_rows FROM upd;
        v_cursor := v_next;
        v_total := v_total + v_rows;
    END LOOP;
    v_cursor := '';
    LOOP
        TRUNCATE gs_reconcile_batch;
        INSERT INTO gs_reconcile_batch (id)
        SELECT r.id FROM reels r
         WHERE r.id > v_cursor
         ORDER BY r.id
         LIMIT v_batch;
        GET DIAGNOSTICS v_picked = ROW_COUNT;
        EXIT WHEN v_picked = 0;
        SELECT max(b.id) INTO v_next FROM gs_reconcile_batch b;
        WITH picked AS (
            SELECT b.id FROM gs_reconcile_batch b
        ), upd AS (
            UPDATE reels r
               SET comments_count = COALESCE(cc.n, 0)
              FROM picked p
              LEFT JOIN LATERAL (SELECT count(*) AS n FROM comments c WHERE c.reel_id = p.id) cc ON TRUE
             WHERE r.id = p.id
               AND r.comments_count IS DISTINCT FROM COALESCE(cc.n, 0)
            RETURNING 1
        )
        SELECT count(*) INTO v_rows FROM upd;
        v_cursor := v_next;
        v_total := v_total + v_rows;
    END LOOP;
    RAISE NOTICE 'reconcile_denormalized_counters: rows corrected=%', v_total;
    RETURN v_total;
END;
$$ LANGUAGE plpgsql;

DO $$
DECLARE
    v_fixed bigint := 0;
BEGIN
    v_fixed := reconcile_denormalized_counters(500);
    RAISE NOTICE '35_denormalized_counters: incremental triggers active, initial reconcile fixed=%', v_fixed;
END $$;

INSERT INTO schema_migrations (version) VALUES (35)
ON CONFLICT (version) DO NOTHING;