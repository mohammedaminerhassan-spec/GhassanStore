DROP VIEW IF EXISTS v_products_full;
DO $$ BEGIN
  IF EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_name = 'products' AND column_name = 'price'
      AND data_type = 'double precision'
  ) THEN
    ALTER TABLE products
      ALTER COLUMN price TYPE NUMERIC(12,2) USING price::NUMERIC(12,2);
  END IF;
END $$;
DO $$ BEGIN
  IF EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_name = 'payments' AND column_name = 'amount'
      AND data_type = 'double precision'
  ) THEN
    ALTER TABLE payments
      ALTER COLUMN amount TYPE NUMERIC(12,2) USING amount::NUMERIC(12,2);
  END IF;
END $$;
DO $$ BEGIN
  IF EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_name = 'orders' AND column_name = 'unit_price'
      AND data_type = 'double precision'
  ) THEN
    ALTER TABLE orders
      ALTER COLUMN unit_price TYPE NUMERIC(12,2) USING unit_price::NUMERIC(12,2);
  END IF;
END $$;
DO $$ BEGIN
  IF EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_name = 'orders' AND column_name = 'total_price'
      AND data_type = 'double precision'
  ) THEN
    ALTER TABLE orders
      ALTER COLUMN total_price TYPE NUMERIC(12,2) USING total_price::NUMERIC(12,2);
  END IF;
END $$;
DO $$ BEGIN
  IF EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_name = 'subscriptions' AND column_name = 'price'
      AND data_type = 'double precision'
  ) THEN
    ALTER TABLE subscriptions
      ALTER COLUMN price TYPE NUMERIC(12,2) USING price::NUMERIC(12,2);
    RAISE NOTICE '08_money_type: legacy subscriptions.price converted to NUMERIC(12,2)';
  END IF;
END $$;
CREATE OR REPLACE VIEW v_products_full AS
SELECT p.*, m.name AS merchant_verified_name, m.is_verified, m.has_subscription
FROM products p JOIN merchants m ON m.id = p.merchant_id
WHERE p.is_deleted = false AND m.is_banned = false;
CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (8)
ON CONFLICT (version) DO NOTHING;
CREATE INDEX IF NOT EXISTS idx_orders_status_active
    ON orders (status, created_at DESC)
    WHERE status IN ('pending','confirmed','shipped');
