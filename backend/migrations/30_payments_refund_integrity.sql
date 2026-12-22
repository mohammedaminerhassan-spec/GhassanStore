DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_payments_status') THEN
        ALTER TABLE payments
            ADD CONSTRAINT chk_payments_status
            CHECK (status IN ('pending','completed','refunded','failed','cancelled','expired')) NOT VALID;
    END IF;
END $$;

DO $$
DECLARE
    v_bad bigint := 0;
BEGIN
    SELECT count(*) INTO v_bad FROM payments WHERE status NOT IN ('pending','completed','refunded','failed','cancelled','expired');
    IF v_bad > 0 THEN
        RAISE EXCEPTION '30_payments_refund_integrity: % payments rows hold an unknown status, normalize them before validating chk_payments_status', v_bad;
    END IF;
    ALTER TABLE payments VALIDATE CONSTRAINT chk_payments_status;
EXCEPTION WHEN check_violation THEN
    RAISE WARNING '30_payments_refund_integrity: chk_payments_status left NOT VALID';
END $$;

CREATE INDEX IF NOT EXISTS idx_payments_completed_revenue
    ON payments(created_at DESC, id) INCLUDE (amount, currency, user_id)
    WHERE status = 'completed';
CREATE INDEX IF NOT EXISTS idx_payments_refunded
    ON payments(created_at DESC, paypal_order_id)
    WHERE status = 'refunded';

DO $$
DECLARE
    v_dupes bigint := 0;
BEGIN
    SELECT count(*) INTO v_dupes FROM (
        SELECT paypal_order_id
          FROM payments
         WHERE paypal_order_id IS NOT NULL
         GROUP BY paypal_order_id
        HAVING count(*) > 1
    ) d;
    IF v_dupes > 0 THEN
        RAISE WARNING '30_payments_refund_integrity: % paypal_order_id values carry more than one payments row', v_dupes;
    END IF;
END $$;

INSERT INTO schema_migrations (version) VALUES (30)
ON CONFLICT (version) DO NOTHING;