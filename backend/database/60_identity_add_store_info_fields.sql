-- 60_identity_add_store_info_fields.sql
--
-- Server-side merchant store info previously faked on-device (the mobile
-- app stored bio/response-time/payment as local SharedPreferences on the
-- merchant's own phone, so visitors never saw real values). Persist them
-- on merchants next to store_description/store_address (49); the backend
-- exposes them in the user payloads and accepts them via profile update.
-- Idempotent: ADD COLUMN IF NOT EXISTS.

ALTER TABLE merchants
    ADD COLUMN IF NOT EXISTS store_response_time TEXT NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS store_payment_info TEXT NOT NULL DEFAULT '';

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'merchants' AND column_name = 'store_response_time')
       OR NOT EXISTS (SELECT 1 FROM information_schema.columns
                       WHERE table_name = 'merchants' AND column_name = 'store_payment_info') THEN
        RAISE EXCEPTION '60_identity_add_store_info_fields: store info columns missing after ALTER';
    END IF;
    RAISE NOTICE '60_identity_add_store_info_fields: store info columns present';
END $$;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (60)
ON CONFLICT (version) DO NOTHING;
