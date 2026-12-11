-- =============================================================================
-- 64_comments_moderation_and_seq_index.sql
--
-- Integration follow-up after 62 (integrity) and 63 (perf). Append-only,
-- idempotent, safe to re-run. Runs AFTER 63.
--
--   1. comments.moderation_status: the SocialController code probes for this
--      column (information_schema) and filters/sets it where present, but no
--      migration ever created it, so the filter is dead today. This file
--      adds the column with the SAME vocabulary as products/reels
--      (36_constraints_hardening.sql:34,50: 'pending','approved','rejected'),
--      backfills/normalizes legacy values, adds the CHECK (NOT VALID ->
--      VALIDATE), and the pending-queue partial index (37 pattern).
--      B's code works with or without this file (probe-guarded); after 64
--      the moderation filter is always active and new comments default to
--      'approved' exactly as pre-64 rows appear.
--   2. reels.views_last_batch_seq index (shard B L-25): main.cc reads the
--      max batch seq with ORDER BY views_last_batch_seq DESC LIMIT 1
--      (verified in backend/src/main.cc, two sites). Without an index that
--      is a full scan + sort per batch flush; this index makes it O(1).
--
-- Patterns copied from 62/63: transactional BEGIN/COMMIT segments around
-- DDL/backfill, \gexec CONCURRENTLY builds with invalid-index pre-drop
-- (62), indisvalid verification DO + dual ledger inserts (62 section 16).
-- No global transaction: CREATE/DROP INDEX CONCURRENTLY must autocommit.
-- =============================================================================

-- ---------------------------------------------------------------------------
-- 1. comments.moderation_status column + backfill/normalize + CHECK.
--    ALTER ... IF NOT EXISTS with a constant default backfills existing
--    rows instantly on PG11+. The statements after it are defensive for a
--    DB where the column pre-exists nullable/without default (e.g. added
--    by hand): normalize BEFORE the CHECK so VALIDATE cannot fail on
--    legacy junk. Normalization: case/space variants of pending/rejected
--    keep their meaning; anything else (incl. NULL/'') becomes 'approved',
--    matching the column default and the pre-64 unfiltered behaviour.
-- ---------------------------------------------------------------------------
BEGIN;

ALTER TABLE comments
    ADD COLUMN IF NOT EXISTS moderation_status TEXT NOT NULL DEFAULT 'approved';

UPDATE comments
   SET moderation_status = CASE
           WHEN lower(btrim(COALESCE(moderation_status, ''))) = 'pending'  THEN 'pending'
           WHEN lower(btrim(COALESCE(moderation_status, ''))) = 'rejected' THEN 'rejected'
           ELSE 'approved'
       END
 WHERE moderation_status IS NULL
    OR moderation_status NOT IN ('pending', 'approved', 'rejected');

ALTER TABLE comments
    ALTER COLUMN moderation_status SET DEFAULT 'approved',
    ALTER COLUMN moderation_status SET NOT NULL;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_comments_moderation_status') THEN
        ALTER TABLE comments ADD CONSTRAINT chk_comments_moderation_status
            CHECK (moderation_status IN ('pending', 'approved', 'rejected')) NOT VALID;
    END IF;
    ALTER TABLE comments VALIDATE CONSTRAINT chk_comments_moderation_status;
END $$;

COMMIT;

-- ---------------------------------------------------------------------------
-- 2. Pending moderation queue index for comments (37 pattern: products and
--    reels carry idx_*_pending_review partial indexes feeding the admin
--    queue ORDER BY created_at DESC). Keyed (created_at DESC, id DESC) so
--    the queue's newest-first keyset order needs no sort; partial on
--    moderation_status='pending' keeps it tiny (approved bulk excluded).
--    Built via \gexec (47/62 pattern) with an invalid-leftover pre-drop so
--    a previously interrupted build cannot wedge reruns.
-- ---------------------------------------------------------------------------
SELECT 'DROP INDEX CONCURRENTLY IF EXISTS idx_comments_pending_review'
 WHERE EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                WHERE c.relname = 'idx_comments_pending_review' AND NOT i.indisvalid);
\gexec

SELECT 'CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_comments_pending_review ON comments(created_at DESC, id DESC) WHERE moderation_status = ''pending'''
 WHERE NOT EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                    WHERE c.relname = 'idx_comments_pending_review' AND i.indisvalid);
\gexec

-- ---------------------------------------------------------------------------
-- 3. reels.views_last_batch_seq index (B L-25). The column is created by 45;
--    the \gexec guards on its existence so this file degrades to a loud
--    verification failure (below) rather than a bare CREATE INDEX error on
--    a DB that somehow lacks 45 -- main.cc:707/731 reference the column
--    unconditionally, so its absence means the chain is broken upstream.
--    Plain (non-partial) index per spec; a backward scan serves the
--    DESC LIMIT 1 lookup directly.
-- ---------------------------------------------------------------------------
SELECT 'DROP INDEX CONCURRENTLY IF EXISTS idx_reels_views_last_batch_seq'
 WHERE EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                WHERE c.relname = 'idx_reels_views_last_batch_seq' AND NOT i.indisvalid);
\gexec

SELECT 'CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_reels_views_last_batch_seq ON reels(views_last_batch_seq)'
 WHERE EXISTS (SELECT 1 FROM pg_attribute a
                JOIN pg_class c ON c.oid = a.attrelid
               WHERE c.relname = 'reels' AND a.attname = 'views_last_batch_seq' AND NOT a.attisdropped)
   AND NOT EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                    WHERE c.relname = 'idx_reels_views_last_batch_seq' AND i.indisvalid);
\gexec

-- ---------------------------------------------------------------------------
-- 4. Ledger + verification (62 section 16 pattern, verbatim structure).
--    migration_ledger is the filename ledger owned by migrate-prod.sh
--    (apply() inserts the filename after a successful run); the guarded
--    insert here is ON CONFLICT-safe if the runner inserts again.
--    Verification fails loudly on: column missing, CHECK missing/not
--    validated, either index missing/invalid.
-- ---------------------------------------------------------------------------
BEGIN;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (64)
ON CONFLICT (version) DO NOTHING;

CREATE TABLE IF NOT EXISTS migration_ledger (
    filename TEXT PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO migration_ledger (filename) VALUES ('64_comments_moderation_and_seq_index.sql')
ON CONFLICT (filename) DO NOTHING;

DO $$
DECLARE
    r RECORD;
    v_missing TEXT := '';
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'comments' AND column_name = 'moderation_status') THEN
        v_missing := v_missing || 'comments.moderation_status ';
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                    WHERE conname = 'chk_comments_moderation_status' AND convalidated) THEN
        v_missing := v_missing || 'chk_comments_moderation_status ';
    END IF;

    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'reels' AND column_name = 'views_last_batch_seq') THEN
        v_missing := v_missing || 'reels.views_last_batch_seq ';
    END IF;

    FOR r IN
        SELECT unnest(ARRAY[
            'idx_comments_pending_review',
            'idx_reels_views_last_batch_seq'
        ]) AS idx
    LOOP
        IF NOT EXISTS (
            SELECT 1 FROM pg_class c
              JOIN pg_index i ON i.indexrelid = c.oid
             WHERE c.relname = r.idx AND i.indisvalid
        ) THEN
            v_missing := v_missing || r.idx || ' ';
        END IF;
    END LOOP;

    IF v_missing <> '' THEN
        RAISE EXCEPTION '64_comments_moderation_and_seq_index: missing/invalid/not-validated: %', v_missing;
    END IF;
    RAISE NOTICE '64_comments_moderation_and_seq_index: comments.moderation_status live; pending-queue and views-seq indexes valid';
END $$;

COMMIT;

-- =============================================================================
-- End notes:
--   * Ordering: apply AFTER 63. 62/63 are untouched by this file.
--   * Compatibility: B's SocialController probes information_schema for
--     comments.moderation_status, so the backend works before 64 (column
--     treated as always-approved/unfiltered) and after 64 the filter is
--     always active. New comments inserted before 64 simply lack the
--     column value; the ADD COLUMN default approves them retroactively,
--     preserving the behaviour they shipped under.
--   * The pending-queue index only contains pending rows, so approving the
--     moderation backlog costs one index-row delete per comment, negligible
--     against the queue scan it removes.
-- =============================================================================
