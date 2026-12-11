DROP INDEX CONCURRENTLY IF EXISTS idx_payments_subscription;

BEGIN;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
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
