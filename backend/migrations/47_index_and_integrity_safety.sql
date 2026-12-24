-- Legacy (Drogon-created) payments tables may lack subscription_id: 01_schema
-- declares it, 56 drops it again. Ensure it exists before indexing it.
ALTER TABLE payments ADD COLUMN IF NOT EXISTS subscription_id TEXT;

CREATE INDEX IF NOT EXISTS idx_payments_subscription
    ON payments(subscription_id) WHERE subscription_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_comments_merchant
    ON comments(merchant_id);
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'payments_paypal_order_id_key') AND NOT EXISTS (SELECT 1 FROM pg_index i JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY (i.indkey) WHERE i.indrelid = 'payments'::regclass AND i.indisunique AND a.attname = 'paypal_order_id') AND NOT EXISTS (SELECT 1 FROM pg_indexes WHERE indexname = 'payments_paypal_order_id_ux') THEN
        EXECUTE 'CREATE UNIQUE INDEX IF NOT EXISTS payments_paypal_order_id_ux ON payments(paypal_order_id) WHERE paypal_order_id IS NOT NULL';
    END IF;
END $$;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'payments_paypal_event_id_key') AND NOT EXISTS (SELECT 1 FROM pg_index i JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY (i.indkey) WHERE i.indrelid = 'payments'::regclass AND i.indisunique AND a.attname = 'paypal_event_id') AND NOT EXISTS (SELECT 1 FROM pg_indexes WHERE indexname = 'payments_paypal_event_id_ux') THEN
        EXECUTE 'CREATE UNIQUE INDEX IF NOT EXISTS payments_paypal_event_id_ux ON payments(paypal_event_id) WHERE paypal_event_id IS NOT NULL';
    END IF;
END $$;

DROP TRIGGER IF EXISTS trg_media_assets_merchant_delete ON merchants;
CREATE TRIGGER trg_media_assets_merchant_delete
    BEFORE DELETE ON merchants
    FOR EACH ROW EXECUTE FUNCTION cascade_media_assets_on_owner_delete();

INSERT INTO schema_migrations (version) VALUES (47)
ON CONFLICT (version) DO NOTHING;

