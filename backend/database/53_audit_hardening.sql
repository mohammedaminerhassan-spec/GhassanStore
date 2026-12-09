-- 53_audit_hardening.sql
-- Companion to the 2026-12-09 forensic audit (FULL_PROJECT_AUDIT.md §8).
-- MUST be applied before deploying the matching backend build: the product
-- moderation code fences completions on moderation_claim_token, and the
-- refresh code assumes the token_hash unique index. Everything here is
-- additive/idempotent; CREATE INDEX CONCURRENTLY steps run in autocommit
-- (apply this file with psql -f, never inside an explicit transaction).

-- ---------------------------------------------------------------------------
-- 1. Rebuild any INVALID index left behind by an interrupted
--    CREATE INDEX CONCURRENTLY in migrations 21/33/38/47/50. An invalid
--    index is silently never used by the planner, and IF NOT EXISTS makes
--    every rerun skip it forever. pg_get_indexdef recreates the exact
--    definition; this repair path is non-concurrent (brief table lock) —
--    acceptable for a one-off fix, unlike the original builds.
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    r record;
BEGIN
    FOR r IN
        SELECT c.relname AS idx_name, pg_get_indexdef(c.oid) AS def
        FROM pg_index i
        JOIN pg_class c ON c.oid = i.indexrelid
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public' AND NOT i.indisvalid AND NOT i.indisprimary
    LOOP
        RAISE NOTICE '53: rebuilding invalid index %', r.idx_name;
        EXECUTE 'DROP INDEX IF EXISTS public.' || quote_ident(r.idx_name);
        EXECUTE r.def;
    END LOOP;
END $$;

-- ---------------------------------------------------------------------------
-- 2. Media identity arbiter (migration 38 dropped the old unique index
--    before its replacement finished building, leaving ON CONFLICT without
--    an arbiter during the window). Build the replacement under a new name
--    concurrently, then swap names only if the old one is missing/invalid.
-- ---------------------------------------------------------------------------
CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_media_assets_identity_v2
    ON media_assets(storage_kind, local_path, remote_public_id, ref_table, ref_id, object_key);

DO $$
DECLARE
    old_valid boolean;
    v2_valid boolean;
BEGIN
    SELECT COALESCE((SELECT i.indisvalid FROM pg_index i
                     JOIN pg_class c ON c.oid = i.indexrelid
                     JOIN pg_namespace n ON n.oid = c.relnamespace
                     WHERE n.nspname = 'public' AND c.relname = 'ux_media_assets_identity'), false)
      INTO old_valid;
    SELECT COALESCE((SELECT i.indisvalid FROM pg_index i
                     JOIN pg_class c ON c.oid = i.indexrelid
                     JOIN pg_namespace n ON n.oid = c.relnamespace
                     WHERE n.nspname = 'public' AND c.relname = 'ux_media_assets_identity_v2'), false)
      INTO v2_valid;
    IF old_valid THEN
        DROP INDEX IF EXISTS public.ux_media_assets_identity_v2;
    ELSIF v2_valid THEN
        DROP INDEX IF EXISTS public.ux_media_assets_identity;
        ALTER INDEX public.ux_media_assets_identity_v2 RENAME TO ux_media_assets_identity;
    ELSE
        RAISE EXCEPTION '53: media identity arbiter missing and replacement invalid';
    END IF;
END $$;

-- ---------------------------------------------------------------------------
-- 3. Product moderation fencing token (migration 51 added only the claim
--    timestamp; reels got a token in migration 44). The scheduler now
--    claims with gen_random_uuid() and fences every completion UPDATE on
--    the token, mirroring ReelController exactly.
-- ---------------------------------------------------------------------------
ALTER TABLE products
    ADD COLUMN IF NOT EXISTS moderation_claim_token UUID;

-- ---------------------------------------------------------------------------
-- 4. Refresh-token family integrity (P1-10):
--    a) token_hash was never unique — dedupe, then enforce.
--    b) pre-19 reuse tombstones have family_id NULL forever — backfill
--       where the token row still exists, delete the rest (the app now
--       revokes ALL of a user's tokens on an unknown-family replay).
-- ---------------------------------------------------------------------------
DELETE FROM refresh_tokens a USING refresh_tokens b
 WHERE a.token_hash = b.token_hash AND a.ctid > b.ctid;

CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_refresh_tokens_token_hash
    ON refresh_tokens(token_hash);

UPDATE refresh_token_reuse r
   SET family_id = t.family_id
  FROM refresh_tokens t
 WHERE t.token_hash = r.token_hash
   AND r.family_id IS NULL
   AND t.family_id IS NOT NULL;

DELETE FROM refresh_token_reuse WHERE family_id IS NULL;

-- ---------------------------------------------------------------------------
-- 5. One pending subscription per user (36 dropped the triple-unique and
--    only the active partial unique survived; two concurrent create-order
--    calls could both pass DELETE-pending-then-INSERT). Keep the newest.
-- ---------------------------------------------------------------------------
DELETE FROM subscriptions a USING subscriptions b
 WHERE a.user_id = b.user_id
   AND a.status = 'pending' AND b.status = 'pending'
   AND a.ctid < b.ctid;

CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_subscriptions_one_pending
    ON subscriptions(user_id) WHERE status = 'pending';

-- ---------------------------------------------------------------------------
-- 6. Ledger (schema_migrations), same pattern as every other migration.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (53)
ON CONFLICT (version) DO NOTHING;
