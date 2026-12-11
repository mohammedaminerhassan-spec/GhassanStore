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
ALTER TABLE products
    ADD COLUMN IF NOT EXISTS moderation_claim_token UUID;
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
DELETE FROM subscriptions a USING subscriptions b
 WHERE a.user_id = b.user_id
   AND a.status = 'pending' AND b.status = 'pending'
   AND a.ctid < b.ctid;

CREATE UNIQUE INDEX CONCURRENTLY IF NOT EXISTS ux_subscriptions_one_pending
    ON subscriptions(user_id) WHERE status = 'pending';
CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (53)
ON CONFLICT (version) DO NOTHING;
