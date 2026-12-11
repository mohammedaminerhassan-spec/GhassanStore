-- 63_perf_counters_corrective.sql
--
-- Corrective follow-up to 62_db_integrity_corrective.sql (assumed applied
-- before this file; every step below is additionally guarded by
-- existence/indisvalid checks so a partially-applied 62 fails loudly here
-- instead of silently building on a wrong base).
--
--   E-08  Drop idx_reels_public_cursor (33; predicate lacks moderation_status,
--         superseded by idx_reels_public_feed_cursor from 40) and
--         idx_reels_merchant_visible (near-duplicate of
--         idx_reels_merchant_cursor from 21). Products: replace the plain
--         idx_products_merchant (50) + partial idx_products_merchant_owner_cursor
--         (37) with ONE non-partial (merchant_id, date_added DESC, id DESC)
--         index that serves both the owner list and FK-cascade scans over
--         deleted rows. Rebuild idx_products_public_cursor without the dead
--         likes/rating INCLUDE columns (57 dropped the likes indexes; the
--         columns stay until a product-likes/ratings feature decision).
--   E-09  Add idx_notifications_user_created_id, idx_comments_reel_ts_id
--         (replacing idx_comments_reel_ts), idx_merchants_created_id
--         (replacing idx_merchants_created) -- all with id tiebreakers.
--   E-11  reconcile_denormalized_counters gains a likes_count arm (count of
--         reel_likes); comments/followers sync functions get explicit
--         TG_OP='DELETE' branches; products images sync fires on
--         images_uris_json too and the backfill now repairs stale-nonempty
--         rows (re-derived vs stored), not only '[]' rows.
--   E-12  Moderation lease indexes rebuilt CONCURRENTLY (was plain CREATE
--         INDEX in 44/51, write-locking the hot tables during migration).
--         Definition/order unchanged: (moderation_claimed_at, created_at, id)
--         partial on pending+hidden rows. Recovery sweeps ORDER BY created_at
--         and sort <=200 rows, so the claimed_at-first key order is fine.
--   E-20  Constraint VALIDATEs are existence- and convalidated-guarded.
--   E-22  payments(paypal_order_id) single-column partial unique arbiter
--         ensured with an indnatts=1 guard (47's ANY(attnum) test also
--         matched composite uniques). Duplicate paypal_order_id rows are
--         62's job to remove; if any remain this file raises BEFORE the
--         build so the failure is explanatory, not a bare index error.
--   E-24  conversations_last_seq_after_delete no longer lowers last_seq
--         (46 lowered it, allowing seq reissue); GREATEST(old, max remaining).
--
-- No transaction block at the top: DROP/CREATE INDEX CONCURRENTLY and the
-- \gexec builds must autocommit (47 pattern). The transactional section
-- (functions, triggers, backfills, validates, verification, ledger) is one
-- BEGIN...COMMIT at the end (61 pattern).

-- ---------------------------------------------------------------------------
-- E-08: plain drops (autocommit).
-- ---------------------------------------------------------------------------
DROP INDEX CONCURRENTLY IF EXISTS idx_reels_public_cursor;
DROP INDEX CONCURRENTLY IF EXISTS idx_reels_merchant_visible;

-- ---------------------------------------------------------------------------
-- E-08: products owner cursor -- ONE non-partial index.
-- Build _v2 concurrently first (53 swap pattern): the old index keeps
-- serving until the swap, so there is no window without an arbiter/index.
-- ---------------------------------------------------------------------------
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_merchant_owner_cursor_v2
    ON products(merchant_id, date_added DESC, id DESC);

DO $$
DECLARE
    v_old_partial boolean;
    v_plain_exists boolean;
    v_v2_valid boolean;
BEGIN
    SELECT COALESCE(i.indpred IS NOT NULL, false) INTO v_old_partial
      FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
     WHERE c.relname = 'idx_products_merchant_owner_cursor';
    SELECT EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                    WHERE c.relname = 'idx_products_merchant' AND i.indisvalid)
      INTO v_plain_exists;
    SELECT COALESCE((SELECT i.indisvalid FROM pg_index i
                      JOIN pg_class c ON c.oid = i.indexrelid
                     WHERE c.relname = 'idx_products_merchant_owner_cursor_v2'), false)
      INTO v_v2_valid;
    IF (v_old_partial IS TRUE) OR v_plain_exists THEN
        -- Old shape still in place: swap. v2 must be valid to take over.
        IF NOT v_v2_valid THEN
            RAISE EXCEPTION '63: idx_products_merchant_owner_cursor_v2 missing/invalid, cannot swap';
        END IF;
        DROP INDEX IF EXISTS public.idx_products_merchant;
        DROP INDEX IF EXISTS public.idx_products_merchant_owner_cursor;
        ALTER INDEX public.idx_products_merchant_owner_cursor_v2
            RENAME TO idx_products_merchant_owner_cursor;
        RAISE NOTICE '63: products owner cursor replaced with single non-partial index';
    ELSE
        -- Already swapped on a previous run: drop the duplicate _v2 build.
        DROP INDEX IF EXISTS public.idx_products_merchant_owner_cursor_v2;
        RAISE NOTICE '63: products owner cursor already non-partial, duplicate _v2 dropped';
    END IF;
END $$;

-- ---------------------------------------------------------------------------
-- E-08: rebuild idx_products_public_cursor INCLUDE without likes/rating.
-- ---------------------------------------------------------------------------
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_public_cursor_v2
    ON products(date_added DESC, id DESC)
    INCLUDE (title, category, quantity, price, currency, logo_uri, merchant_id, merchant_name)
    WHERE is_deleted = false AND is_visible = true AND moderation_status = 'approved';

DO $$
DECLARE
    v_old_def text;
    v_v2_valid boolean;
BEGIN
    SELECT pg_get_indexdef(c.oid) INTO v_old_def
      FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
     WHERE c.relname = 'idx_products_public_cursor' AND i.indisvalid;
    SELECT COALESCE((SELECT i.indisvalid FROM pg_index i
                      JOIN pg_class c ON c.oid = i.indexrelid
                     WHERE c.relname = 'idx_products_public_cursor_v2'), false)
      INTO v_v2_valid;
    IF v_old_def IS NOT NULL AND position('likes' IN v_old_def) > 0 THEN
        IF NOT v_v2_valid THEN
            RAISE EXCEPTION '63: idx_products_public_cursor_v2 missing/invalid, cannot swap';
        END IF;
        DROP INDEX IF EXISTS public.idx_products_public_cursor;
        ALTER INDEX public.idx_products_public_cursor_v2
            RENAME TO idx_products_public_cursor;
        RAISE NOTICE '63: idx_products_public_cursor rebuilt without likes/rating INCLUDE';
    ELSE
        DROP INDEX IF EXISTS public.idx_products_public_cursor_v2;
        RAISE NOTICE '63: idx_products_public_cursor already rebuilt, duplicate _v2 dropped';
    END IF;
END $$;

-- ---------------------------------------------------------------------------
-- E-09: tiebreaker indexes (autocommit, concurrent).
-- ---------------------------------------------------------------------------
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_notifications_user_created_id
    ON notifications(user_id, created_at DESC, id DESC);

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_comments_reel_ts_id
    ON comments(reel_id, timestamp ASC, id ASC);

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_merchants_created_id
    ON merchants(created_at DESC, id DESC);

-- Superseded prefix-only predecessors (new indexes serve the same ORDER BYs).
DROP INDEX CONCURRENTLY IF EXISTS idx_comments_reel_ts;
DROP INDEX CONCURRENTLY IF EXISTS idx_merchants_created;

-- ---------------------------------------------------------------------------
-- E-12: moderation lease indexes rebuilt CONCURRENTLY via _v2 swap.
-- Unconditional-if-valid swap (53 pattern): duplicates exist only during
-- the concurrent build; the old index serves until the rename.
-- ---------------------------------------------------------------------------
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_reels_pending_moderation_lease_v2
    ON reels (moderation_claimed_at, created_at, id)
    WHERE is_deleted = false AND is_visible = false AND moderation_status = 'pending';

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_products_pending_moderation_lease_v2
    ON products (moderation_claimed_at, created_at, id)
    WHERE is_deleted = false AND is_visible = false AND moderation_status = 'pending';

DO $$
DECLARE
    v_v2_valid boolean;
BEGIN
    SELECT COALESCE((SELECT i.indisvalid FROM pg_index i
                      JOIN pg_class c ON c.oid = i.indexrelid
                     WHERE c.relname = 'idx_reels_pending_moderation_lease_v2'), false)
      INTO v_v2_valid;
    IF NOT v_v2_valid THEN
        RAISE EXCEPTION '63: idx_reels_pending_moderation_lease_v2 missing/invalid';
    END IF;
    DROP INDEX IF EXISTS public.idx_reels_pending_moderation_lease;
    ALTER INDEX public.idx_reels_pending_moderation_lease_v2
        RENAME TO idx_reels_pending_moderation_lease;
    RAISE NOTICE '63: reels pending moderation lease index rebuilt concurrently';

    SELECT COALESCE((SELECT i.indisvalid FROM pg_index i
                      JOIN pg_class c ON c.oid = i.indexrelid
                     WHERE c.relname = 'idx_products_pending_moderation_lease_v2'), false)
      INTO v_v2_valid;
    IF NOT v_v2_valid THEN
        RAISE EXCEPTION '63: idx_products_pending_moderation_lease_v2 missing/invalid';
    END IF;
    DROP INDEX IF EXISTS public.idx_products_pending_moderation_lease;
    ALTER INDEX public.idx_products_pending_moderation_lease_v2
        RENAME TO idx_products_pending_moderation_lease;
    RAISE NOTICE '63: products pending moderation lease index rebuilt concurrently';
END $$;

-- ---------------------------------------------------------------------------
-- E-01: one-active-subscription-per-user arbiter, done safely.
-- 36 dropped the triple unique and created ux_one_active_subscription_per_user
-- non-concurrently with NO dedupe -- on a DB with duplicate active rows that
-- wedged the whole chain. 62 (verified by re-read) does not dedupe actives,
-- so this file does: keep the newest active row per user (ctid order, same
-- convention as 53's pending dedupe), expire the rest, then ensure the
-- partial unique arbiter exists (47 \gexec pattern; concurrent build).
-- If a previous interrupted build left the index INVALID, drop it
-- concurrently by hand and rerun -- the verification DO below fails loudly
-- naming it instead of silently continuing.
-- ---------------------------------------------------------------------------
WITH ranked AS (
    SELECT ctid, ROW_NUMBER() OVER (PARTITION BY user_id ORDER BY ctid DESC) AS rn
      FROM subscriptions WHERE status = 'active'
), dupes AS (
    SELECT ctid FROM ranked WHERE rn > 1
)
UPDATE subscriptions s SET status = 'expired' FROM dupes d WHERE s.ctid = d.ctid;

SELECT 'CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_one_active_subscription_per_user ON subscriptions(user_id) WHERE status = ''active'''
WHERE NOT EXISTS (SELECT 1 FROM pg_indexes WHERE indexname = 'ux_one_active_subscription_per_user')
\gexec

-- ---------------------------------------------------------------------------
-- E-22: payments(paypal_order_id) single-column partial unique arbiter.
-- Pre-check with a clear message (dupes are 62's responsibility to remove);
-- build via \gexec only when no single-column unique arbiter exists yet
-- (indnatts = 1 guard -- a composite unique does NOT arbitrate
-- ON CONFLICT (paypal_order_id)).
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    v_dup_groups bigint := 0;
    v_has_arbiter boolean;
BEGIN
    SELECT EXISTS (
        SELECT 1 FROM pg_index i
         WHERE i.indrelid = 'payments'::regclass AND i.indisunique AND i.indnatts = 1
           AND i.indkey[0] = (SELECT attnum FROM pg_attribute
                               WHERE attrelid = 'payments'::regclass AND attname = 'paypal_order_id')
    ) INTO v_has_arbiter;
    IF NOT v_has_arbiter THEN
        SELECT count(*) INTO v_dup_groups
          FROM (SELECT paypal_order_id FROM payments
                 WHERE paypal_order_id IS NOT NULL
                 GROUP BY paypal_order_id HAVING count(*) > 1) d;
        IF v_dup_groups > 0 THEN
            RAISE EXCEPTION '63/E-22: % duplicate paypal_order_id groups remain -- dedupe belongs to 62_db_integrity_corrective.sql; run/fix 62 first (payments_paypal_order_id_ux not built)', v_dup_groups;
        END IF;
    END IF;
END $$;

SELECT 'CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS payments_paypal_order_id_ux ON payments(paypal_order_id) WHERE paypal_order_id IS NOT NULL'
WHERE NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'payments_paypal_order_id_key')
  AND NOT EXISTS (SELECT 1 FROM pg_index i
                   JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY (i.indkey)
                  WHERE i.indrelid = 'payments'::regclass AND i.indisunique
                    AND i.indnatts = 1 AND a.attname = 'paypal_order_id')
  AND NOT EXISTS (SELECT 1 FROM pg_indexes WHERE indexname = 'payments_paypal_order_id_ux')
\gexec

-- ===========================================================================
-- Transactional section: functions, triggers, backfill, validates, ledger.
-- ===========================================================================
BEGIN;

-- ---------------------------------------------------------------------------
-- E-11a: explicit TG_OP branches for comments/followers counters.
-- 35's versions used a bare ELSE (= delete) which is only correct because
-- the triggers (16) fire on INSERT/DELETE; make the DELETE branch explicit
-- so widening the trigger events later cannot silently miscount.
-- ---------------------------------------------------------------------------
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

DROP TRIGGER IF EXISTS trg_sync_reel_comments_count ON comments;
CREATE TRIGGER trg_sync_reel_comments_count
    AFTER INSERT OR DELETE ON comments
    FOR EACH ROW EXECUTE FUNCTION sync_reel_comments_count();

DROP TRIGGER IF EXISTS trg_sync_merchant_followers_count ON followers;
CREATE TRIGGER trg_sync_merchant_followers_count
    AFTER INSERT OR DELETE ON followers
    FOR EACH ROW EXECUTE FUNCTION sync_merchant_followers_count();

-- ---------------------------------------------------------------------------
-- E-11b: reconcile gains a likes_count arm (reel_likes is the source of
-- truth; the app maintains likes_count in the same CTE statement, but
-- cascade deletes of reel_likes rows -- e.g. merchant deletion -- bypass
-- it, and views_count stays intentionally approximate/batched).
-- ---------------------------------------------------------------------------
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
               SET comments_count = COALESCE(cc.n, 0),
                   likes_count = COALESCE(lc.n, 0)
              FROM picked p
              LEFT JOIN LATERAL (SELECT count(*) AS n FROM comments c WHERE c.reel_id = p.id) cc ON TRUE
              LEFT JOIN LATERAL (SELECT count(*) AS n FROM reel_likes l WHERE l.reel_id = p.id) lc ON TRUE
             WHERE r.id = p.id
               AND (r.comments_count IS DISTINCT FROM COALESCE(cc.n, 0)
                 OR r.likes_count IS DISTINCT FROM COALESCE(lc.n, 0))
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
    RAISE NOTICE '63_perf_counters_corrective: reconcile (incl. likes_count) fixed=%', v_fixed;
END $$;

-- ---------------------------------------------------------------------------
-- E-11c: images sync both directions + stale-nonempty backfill.
-- CSV->JSON when images_uris changes (46 rule, kept); JSON->CSV when only
-- images_uris_json changes, so JSON-only writers cannot drift the pair.
-- ---------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION sync_product_images_json() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        -- An explicit JSON payload with an empty CSV column is legitimate.
        IF COALESCE(NEW.images_uris, '') <> '' THEN
            NEW.images_uris_json := COALESCE((
                SELECT jsonb_agg(btrim(t.u) ORDER BY t.ord)
                  FROM unnest(string_to_array(NEW.images_uris, ',')) WITH ORDINALITY AS t(u, ord)
                 WHERE btrim(t.u) <> ''
            ), '[]'::jsonb);
        END IF;
    ELSIF NEW.images_uris IS DISTINCT FROM OLD.images_uris THEN
        NEW.images_uris_json := COALESCE((
            SELECT jsonb_agg(btrim(t.u) ORDER BY t.ord)
              FROM unnest(string_to_array(COALESCE(NEW.images_uris, ''), ',')) WITH ORDINALITY AS t(u, ord)
             WHERE btrim(t.u) <> ''
        ), '[]'::jsonb);
    ELSIF NEW.images_uris_json IS DISTINCT FROM OLD.images_uris_json THEN
        NEW.images_uris := COALESCE((
            SELECT string_agg(btrim(e.v), ',' ORDER BY e.ord)
              FROM jsonb_array_elements_text(
                       CASE WHEN jsonb_typeof(COALESCE(NEW.images_uris_json, '[]'::jsonb)) = 'array'
                            THEN NEW.images_uris_json ELSE '[]'::jsonb END
                   ) WITH ORDINALITY AS e(v, ord)
             WHERE btrim(e.v) <> ''
        ), '');
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_products_images_json_sync ON products;
CREATE TRIGGER trg_products_images_json_sync
    BEFORE INSERT OR UPDATE OF images_uris, images_uris_json ON products
    FOR EACH ROW EXECUTE FUNCTION sync_product_images_json();

-- Backfill every row whose stored JSON differs from the CSV-derived value
-- (46 only repaired json='[]' rows; stale-nonempty JSON is now covered).
UPDATE products p
   SET images_uris_json = COALESCE((
        SELECT jsonb_agg(btrim(t.u) ORDER BY t.ord)
          FROM unnest(string_to_array(p.images_uris, ',')) WITH ORDINALITY AS t(u, ord)
         WHERE btrim(t.u) <> ''
   ), '[]'::jsonb)
 WHERE COALESCE(p.images_uris, '') <> ''
   AND COALESCE(p.images_uris_json, '[]'::jsonb) IS DISTINCT FROM COALESCE((
        SELECT jsonb_agg(btrim(t.u) ORDER BY t.ord)
          FROM unnest(string_to_array(p.images_uris, ',')) WITH ORDINALITY AS t(u, ord)
         WHERE btrim(t.u) <> ''
   ), '[]'::jsonb);

-- ---------------------------------------------------------------------------
-- E-24: last_seq never moves backward on message delete.
-- 46's recalc lowered last_seq to max(remaining), letting the allocator
-- reissue a deleted seq. GREATEST keeps the high-water mark; only an
-- explicit admin repair may lower it.
-- ---------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION conversations_last_seq_after_delete() RETURNS trigger AS $$
BEGIN
    UPDATE conversations c
       SET last_seq = GREATEST(c.last_seq, COALESCE((
             SELECT max(m.conversation_seq) FROM messages m WHERE m.conversation_id = OLD.conversation_id
       ), 0))
     WHERE c.id = OLD.conversation_id;
    RETURN OLD;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_messages_seq_recalc_after_delete ON messages;
CREATE TRIGGER trg_messages_seq_recalc_after_delete
    AFTER DELETE ON messages
    FOR EACH ROW EXECUTE FUNCTION conversations_last_seq_after_delete();

-- ---------------------------------------------------------------------------
-- E-20: existence-guarded VALIDATEs (61 validated unconditionally).
-- Only constraints that exist AND are still NOT VALID are validated;
-- a validation failure propagates and rolls back this transaction with
-- the constraint name in the error.
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    r record;
BEGIN
    FOR r IN
        SELECT conname FROM (VALUES
            ('chk_products_moderation_status'),
            ('chk_reels_moderation_status'),
            ('chk_orders_status'),
            ('chk_subscriptions_status'),
            ('chk_payments_status')
        ) AS v(conname)
    LOOP
        IF EXISTS (SELECT 1 FROM pg_constraint
                    WHERE conname = r.conname AND NOT convalidated
                      AND connamespace = 'public'::regnamespace) THEN
            EXECUTE format('ALTER TABLE %I VALIDATE CONSTRAINT %I',
                (SELECT relname FROM pg_class c JOIN pg_constraint con ON con.conrelid = c.oid
                  WHERE con.conname = r.conname AND con.connamespace = 'public'::regnamespace LIMIT 1),
                r.conname);
            RAISE NOTICE '63/E-20: validated %', r.conname;
        ELSE
            RAISE NOTICE '63/E-20: % absent or already validated, skipped', r.conname;
        END IF;
    END LOOP;
END $$;

-- ---------------------------------------------------------------------------
-- Ledger (61 pattern).
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (63)
ON CONFLICT (version) DO NOTHING;

-- ---------------------------------------------------------------------------
-- Verification (61 pattern): fail loudly if any targeted end-state is off.
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    v_bad text := '';
    r record;
BEGIN
    FOR r IN SELECT unnest(ARRAY[
        'idx_reels_public_cursor','idx_reels_merchant_visible',
        'idx_products_merchant','idx_comments_reel_ts','idx_merchants_created',
        'idx_products_merchant_owner_cursor_v2','idx_products_public_cursor_v2',
        'idx_reels_pending_moderation_lease_v2','idx_products_pending_moderation_lease_v2'
    ]) AS idx LOOP
        IF EXISTS (SELECT 1 FROM pg_class c WHERE c.relname = r.idx AND c.relkind = 'i') THEN
            v_bad := v_bad || r.idx || ' ';
        END IF;
    END LOOP;

    FOR r IN SELECT unnest(ARRAY[
        'idx_reels_public_feed_cursor','idx_products_merchant_owner_cursor',
        'idx_products_public_cursor','idx_notifications_user_created_id',
        'idx_comments_reel_ts_id','idx_merchants_created_id',
        'idx_reels_pending_moderation_lease','idx_products_pending_moderation_lease'
    ]) AS idx LOOP
        IF NOT EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                        WHERE c.relname = r.idx AND i.indisvalid) THEN
            v_bad := v_bad || r.idx || '(missing/invalid) ';
        END IF;
    END LOOP;

    -- Owner cursor must be the single NON-partial index.
    IF EXISTS (SELECT 1 FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
                WHERE c.relname = 'idx_products_merchant_owner_cursor' AND i.indpred IS NOT NULL) THEN
        v_bad := v_bad || 'idx_products_merchant_owner_cursor(still partial) ';
    END IF;

    -- Public cursor must no longer INCLUDE likes/rating.
    IF EXISTS (SELECT 1 FROM pg_class c
                WHERE c.relname = 'idx_products_public_cursor'
                  AND position('likes' IN pg_get_indexdef(c.oid)) > 0) THEN
        v_bad := v_bad || 'idx_products_public_cursor(still has likes) ';
    END IF;

    -- E-01 arbiter: one active subscription per user, valid if present.
    IF EXISTS (SELECT 1 FROM pg_class c WHERE c.relname = 'ux_one_active_subscription_per_user')
       AND NOT EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                        WHERE c.relname = 'ux_one_active_subscription_per_user' AND i.indisvalid) THEN
        v_bad := v_bad || 'ux_one_active_subscription_per_user(invalid; DROP INDEX CONCURRENTLY and rerun) ';
    END IF;

    -- E-22 arbiter: single-column unique on paypal_order_id, valid.
    IF NOT EXISTS (SELECT 1 FROM pg_index i
                    WHERE i.indrelid = 'payments'::regclass AND i.indisunique
                      AND i.indisvalid AND i.indnatts = 1
                      AND i.indkey[0] = (SELECT attnum FROM pg_attribute
                                          WHERE attrelid = 'payments'::regclass AND attname = 'paypal_order_id')) THEN
        v_bad := v_bad || 'payments_paypal_order_id_ux(missing/invalid) ';
    END IF;

    -- E-20: none of the five named constraints may remain NOT VALID.
    IF EXISTS (SELECT 1 FROM pg_constraint
                WHERE conname IN ('chk_products_moderation_status','chk_reels_moderation_status',
                                  'chk_orders_status','chk_subscriptions_status','chk_payments_status')
                  AND NOT convalidated AND connamespace = 'public'::regnamespace) THEN
        v_bad := v_bad || 'NOT_VALID_constraints_remain ';
    END IF;

    IF v_bad <> '' THEN
        RAISE EXCEPTION '63_perf_counters_corrective: verification failed: %', v_bad;
    END IF;
    RAISE NOTICE '63_perf_counters_corrective: corrective pass complete';
END $$;

COMMIT;
