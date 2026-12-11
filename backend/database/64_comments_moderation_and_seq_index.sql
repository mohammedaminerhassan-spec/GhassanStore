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
SELECT 'DROP INDEX CONCURRENTLY IF EXISTS idx_comments_pending_review'
 WHERE EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                WHERE c.relname = 'idx_comments_pending_review' AND NOT i.indisvalid);
\gexec

SELECT 'CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_comments_pending_review ON comments(created_at DESC, id DESC) WHERE moderation_status = ''pending'''
 WHERE NOT EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                    WHERE c.relname = 'idx_comments_pending_review' AND i.indisvalid);
\gexec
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
