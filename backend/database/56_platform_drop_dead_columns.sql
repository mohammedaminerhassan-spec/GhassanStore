-- 56_platform_drop_dead_columns.sql
--
-- Drops columns/objects that no backend code reads or writes (DB audit
-- §3.3), plus the three orphaned helper functions superseded by later
-- migrations. Application note: this migration is safe to run with the
-- current backend because every dropped object was verified unused by grep
-- over backend/src (see header evidence); no code change in another shard
-- is required for these drops.
--
-- Evidence (grep over backend/src, 0 hits unless noted):
--   * refresh_tokens.used_at / replaced_by (added 13:3-6): rotation writes
--     only family_id; these columns are never read or written.
--   * merchants.fcm_token / fcm_platform (schema.sql:27-28): only the JSON
--     request field "fcm_token" exists in code (mapped to push_tokens);
--     the columns themselves are never referenced. Dropping fcm_platform
--     also drops its check constraint (36) with the column.
--   * media_assets.etag (38:28): never written or read. (bucket is kept:
--     presign flow writes it, MediaController.)
--   * subscriptions.paypal_subscription_id (schema.sql:309): the PayPal
--     flow is order-based; this column is never populated.
--   * payments.subscription_id (schema.sql:321, FK to subscriptions +
--     idx_payments_subscription from 47): never populated by any payments
--     insert and never queried; subscriptions are linked app-side by
--     paypal_order_id. The FK constraint (auto-named
--     payments_subscription_id_fkey for the inline REFERENCES, but dropped
--     below by column-based lookup so legacy names also work) and the
--     partial index go with the column.
--   * Orphaned functions:
--       conversations_last_seq_guard()        (24) — triggers replaced by
--         conversations_last_seq_validate / _after_delete in 46; the
--         function itself was never dropped.
--       quarantine_invalid_notification_metadata(integer) (25) — ran once
--         during the jsonb conversion; never called since.
--       repair_conversation_sequence_state(integer)       (24) — one-shot
--         backfill helper; never called since.
--   * notifications_metadata_json_quarantine (25): retains invalid raw
--     metadata from the one-time conversion; never read/pruned by code.
--
-- INTENTIONALLY NOT DROPPED in this migration (pending code decisions in
-- other shards):
--   * products.likes / products.rating — likes has no writer today and
--     rating is constant 0 (audit F-05/F-24); dropping vs. implementing a
--     product-likes/ratings feature is a product decision. The column and
--     idx_products_popular stay until that decision lands.
--   * conversations.is_online / other_user_name / other_user_avatar —
--     is_online is read by the conversation list but never written (real
--     presence comes from Redis); other_user_* are written on insert but
--     never read (list joins merchants). Removing them requires the
--     matching backend code change in the chat shard, so they stay here.
--
-- Idempotent: IF EXISTS everywhere; the FK drop resolves the constraint by
-- the constrained column, so re-runs and legacy constraint names are safe.
-- The one CONCURRENTLY index drop runs first, in autocommit, because it
-- cannot run inside the transaction below (DROP COLUMN would cascade-drop
-- the index anyway; dropping it concurrently first avoids a longer lock).

DROP INDEX CONCURRENTLY IF EXISTS idx_payments_subscription;

BEGIN;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Drop the payments.subscription_id FK whatever its (legacy) name is.
DO $$
DECLARE
    r RECORD;
BEGIN
    FOR r IN
        SELECT con.conname
          FROM pg_constraint con
          JOIN pg_attribute a
            ON a.attrelid = con.conrelid AND a.attnum = ANY (con.conkey)
         WHERE con.conrelid = 'payments'::regclass
           AND con.contype = 'f'
           AND a.attname = 'subscription_id'
    LOOP
        EXECUTE format('ALTER TABLE payments DROP CONSTRAINT %I', r.conname);
    END LOOP;
END $$;

ALTER TABLE payments DROP COLUMN IF EXISTS subscription_id;

ALTER TABLE refresh_tokens
    DROP COLUMN IF EXISTS used_at,
    DROP COLUMN IF EXISTS replaced_by;

ALTER TABLE merchants
    DROP COLUMN IF EXISTS fcm_token,
    DROP COLUMN IF EXISTS fcm_platform;

ALTER TABLE media_assets DROP COLUMN IF EXISTS etag;

ALTER TABLE subscriptions DROP COLUMN IF EXISTS paypal_subscription_id;

DROP FUNCTION IF EXISTS conversations_last_seq_guard();
DROP FUNCTION IF EXISTS quarantine_invalid_notification_metadata(integer);
DROP FUNCTION IF EXISTS repair_conversation_sequence_state(integer);

DROP TABLE IF EXISTS notifications_metadata_json_quarantine;

INSERT INTO schema_migrations (version) VALUES (56)
ON CONFLICT (version) DO NOTHING;

-- Fail loudly if anything targeted survived (e.g. a same-named live object).
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_name IN ('refresh_tokens','merchants','media_assets','subscriptions','payments')
                  AND ((table_name = 'refresh_tokens' AND column_name IN ('used_at','replaced_by'))
                    OR (table_name = 'merchants' AND column_name IN ('fcm_token','fcm_platform'))
                    OR (table_name = 'media_assets' AND column_name = 'etag')
                    OR (table_name = 'subscriptions' AND column_name = 'paypal_subscription_id')
                    OR (table_name = 'payments' AND column_name = 'subscription_id'))) THEN
        RAISE EXCEPTION '56_platform_drop_dead_columns: a targeted column still exists';
    END IF;
    IF to_regprocedure('conversations_last_seq_guard()') IS NOT NULL
       OR to_regprocedure('quarantine_invalid_notification_metadata(integer)') IS NOT NULL
       OR to_regprocedure('repair_conversation_sequence_state(integer)') IS NOT NULL THEN
        RAISE EXCEPTION '56_platform_drop_dead_columns: an orphaned function still exists (dependent trigger?)';
    END IF;
    IF to_regclass('public.notifications_metadata_json_quarantine') IS NOT NULL THEN
        RAISE EXCEPTION '56_platform_drop_dead_columns: quarantine table still exists';
    END IF;
END $$;

COMMIT;
