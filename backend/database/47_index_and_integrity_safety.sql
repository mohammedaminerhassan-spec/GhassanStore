-- 47_index_and_integrity_safety.sql
--
-- Idempotent follow-up to the earlier migrations:
--   * indexes for two foreign keys that PostgreSQL has to scan on DELETE,
--   * a guarantee that PayPal idempotency still has a unique arbiter even on
--     databases created before schema.sql gained the inline UNIQUE clauses
--     (34_drop_duplicate_indexes.sql drops the ux_payments_* ones),
--   * the media-asset cascade trigger on merchants moves to BEFORE DELETE:
--     an AFTER trigger runs after the ON DELETE SET NULL referential action,
--     when owner_id is already NULL and nothing matches anymore.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_payments_subscription
    ON payments(subscription_id) WHERE subscription_id IS NOT NULL;

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_comments_merchant
    ON comments(merchant_id);

BEGIN;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
          FROM pg_index i
          JOIN pg_attribute a
            ON a.attrelid = i.indrelid AND a.attnum = ANY (i.indkey)
         WHERE i.indrelid = 'payments'::regclass
           AND i.indisunique
           AND a.attname = 'paypal_order_id'
    ) THEN
        CREATE UNIQUE INDEX payments_paypal_order_id_ux
            ON payments(paypal_order_id)
            WHERE paypal_order_id IS NOT NULL;
    END IF;
    IF NOT EXISTS (
        SELECT 1
          FROM pg_index i
          JOIN pg_attribute a
            ON a.attrelid = i.indrelid AND a.attnum = ANY (i.indkey)
         WHERE i.indrelid = 'payments'::regclass
           AND i.indisunique
           AND a.attname = 'paypal_event_id'
    ) THEN
        CREATE UNIQUE INDEX payments_paypal_event_id_ux
            ON payments(paypal_event_id)
            WHERE paypal_event_id IS NOT NULL;
    END IF;
END $$;

DROP TRIGGER IF EXISTS trg_media_assets_merchant_delete ON merchants;
CREATE TRIGGER trg_media_assets_merchant_delete
    BEFORE DELETE ON merchants
    FOR EACH ROW EXECUTE FUNCTION cascade_media_assets_on_owner_delete();

INSERT INTO schema_migrations (version) VALUES (47)
ON CONFLICT (version) DO NOTHING;

COMMIT;
