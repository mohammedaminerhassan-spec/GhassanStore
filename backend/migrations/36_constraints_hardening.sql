DO $$
DECLARE
    v_bad bigint := 0;
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_name = 'products' AND column_name = 'price' AND data_type = 'double precision') THEN
        ALTER TABLE products ALTER COLUMN price TYPE NUMERIC(12,2) USING price::NUMERIC(12,2);
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_name = 'payments' AND column_name = 'amount' AND data_type = 'double precision') THEN
        ALTER TABLE payments ALTER COLUMN amount TYPE NUMERIC(12,2) USING amount::NUMERIC(12,2);
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_name = 'orders' AND column_name = 'unit_price' AND data_type = 'double precision') THEN
        ALTER TABLE orders ALTER COLUMN unit_price TYPE NUMERIC(12,2) USING unit_price::NUMERIC(12,2);
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns
                WHERE table_name = 'orders' AND column_name = 'total_price' AND data_type = 'double precision') THEN
        ALTER TABLE orders ALTER COLUMN total_price TYPE NUMERIC(12,2) USING total_price::NUMERIC(12,2);
    END IF;
END $$;

DO $$
DECLARE
    v_bad bigint := 0;
BEGIN
    SELECT count(*) INTO v_bad FROM products WHERE moderation_status NOT IN ('pending','approved','rejected');
    IF v_bad > 0 THEN
        RAISE EXCEPTION '36_constraints_hardening: % products rows have an unknown moderation_status', v_bad;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_products_moderation_status') THEN
        ALTER TABLE products
            ADD CONSTRAINT chk_products_moderation_status
            CHECK (moderation_status IN ('pending','approved','rejected')) NOT VALID;
        ALTER TABLE products VALIDATE CONSTRAINT chk_products_moderation_status;
    END IF;
END $$;

DO $$
DECLARE
    v_bad bigint := 0;
BEGIN
    SELECT count(*) INTO v_bad FROM reels WHERE moderation_status NOT IN ('pending','approved','rejected');
    IF v_bad > 0 THEN
        RAISE EXCEPTION '36_constraints_hardening: % reels rows have an unknown moderation_status', v_bad;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_reels_moderation_status') THEN
        ALTER TABLE reels
            ADD CONSTRAINT chk_reels_moderation_status
            CHECK (moderation_status IN ('pending','approved','rejected')) NOT VALID;
        ALTER TABLE reels VALIDATE CONSTRAINT chk_reels_moderation_status;
    END IF;
END $$;

DO $$
DECLARE
    v_bad bigint := 0;
BEGIN
    SELECT count(*) INTO v_bad FROM orders WHERE status NOT IN ('pending','confirmed','shipped','delivered','cancelled');
    IF v_bad > 0 THEN
        RAISE EXCEPTION '36_constraints_hardening: % orders rows have an unknown status', v_bad;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_orders_status') THEN
        ALTER TABLE orders
            ADD CONSTRAINT chk_orders_status
            CHECK (status IN ('pending','confirmed','shipped','delivered','cancelled')) NOT VALID;
        ALTER TABLE orders VALIDATE CONSTRAINT chk_orders_status;
    END IF;
END $$;

-- Legacy (Drogon-created) merchants tables may lack fcm_platform: 01_schema
-- declares it, 56 drops it again. Ensure it exists before constraining it.
ALTER TABLE merchants ADD COLUMN IF NOT EXISTS fcm_platform TEXT DEFAULT 'android';

DO $$
DECLARE
    v_bad bigint := 0;
BEGIN
    SELECT count(*) INTO v_bad FROM merchants
     WHERE fcm_platform IS NOT NULL AND fcm_platform NOT IN ('android','ios','web');
    IF v_bad > 0 THEN
        RAISE EXCEPTION '36_constraints_hardening: % merchants rows have an unknown fcm_platform', v_bad;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_merchants_fcm_platform') THEN
        ALTER TABLE merchants
            ADD CONSTRAINT chk_merchants_fcm_platform
            CHECK (fcm_platform IS NULL OR fcm_platform IN ('android','ios','web')) NOT VALID;
        ALTER TABLE merchants VALIDATE CONSTRAINT chk_merchants_fcm_platform;
    END IF;
END $$;

DO $$
DECLARE
    v_orphans bigint := 0;
BEGIN
    SELECT count(*) INTO v_orphans
      FROM push_tokens t
     WHERE t.user_id IS NOT NULL
       AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id = t.user_id);
    IF v_orphans > 0 THEN
        RAISE EXCEPTION '36_constraints_hardening: % push_tokens rows point to a missing merchant', v_orphans;
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conname = 'push_tokens_user_id_fkey'
           AND conrelid = 'push_tokens'::regclass
    ) THEN
        ALTER TABLE push_tokens
            ADD CONSTRAINT push_tokens_user_id_fkey
            FOREIGN KEY (user_id) REFERENCES merchants(id) ON DELETE CASCADE NOT VALID;
        ALTER TABLE push_tokens VALIDATE CONSTRAINT push_tokens_user_id_fkey;
    END IF;
END $$;

ALTER TABLE IF EXISTS subscriptions
    DROP CONSTRAINT IF EXISTS subscriptions_user_id_plan_id_status_key;
CREATE UNIQUE INDEX IF NOT EXISTS ux_one_active_subscription_per_user
    ON subscriptions(user_id) WHERE status = 'active';

DO $$
DECLARE
    v_bad bigint := 0;
BEGIN
    SELECT count(*) INTO v_bad FROM subscriptions
     WHERE status NOT IN ('pending','active','cancelled','expired');
    IF v_bad > 0 THEN
        RAISE EXCEPTION '36_constraints_hardening: % subscriptions rows have an unknown status', v_bad;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_subscriptions_status') THEN
        ALTER TABLE subscriptions
            ADD CONSTRAINT chk_subscriptions_status
            CHECK (status IN ('pending','active','cancelled','expired')) NOT VALID;
        ALTER TABLE subscriptions VALIDATE CONSTRAINT chk_subscriptions_status;
    END IF;
END $$;

INSERT INTO schema_migrations (version) VALUES (36)
ON CONFLICT (version) DO NOTHING;