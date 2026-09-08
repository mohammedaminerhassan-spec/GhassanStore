-- ══════════════════════════════════════════════════════════════
-- 08_money_type.sql — Fix floating-point money, add migration
-- tracking, and create missing indexes.
--
-- A. Convert ALL monetary DOUBLE PRECISION columns to NUMERIC(12,2)
--    to eliminate IEEE-754 rounding errors in payments/orders.
-- B. schema_migrations table for version tracking.
-- C. Missing indexes for conversation-read unread subquery and
--    broader order-status partial index.
--
-- All statements are fully idempotent — safe to re-run.
-- ══════════════════════════════════════════════════════════════

-- ── A. Convert monetary columns from DOUBLE PRECISION → NUMERIC(12,2) ──
-- Drop dependent view before ALTER (Postgres forbids ALTER TYPE with dependent view).
DROP VIEW IF EXISTS v_products_full;

-- A1. products.price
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

-- A2. payments.amount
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

-- A3. orders.unit_price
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

-- A4. orders.total_price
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

-- A5. subscriptions.price (skip gracefully — column may not exist)
DO $$ BEGIN
  IF EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_name = 'subscriptions' AND column_name = 'price'
      AND data_type = 'double precision'
  ) THEN
    ALTER TABLE subscriptions
      ALTER COLUMN price TYPE NUMERIC(12,2) USING price::NUMERIC(12,2);
  END IF;
END $$;

-- Recreate view after ALTER (04_repair definition: hides banned merchants).
CREATE OR REPLACE VIEW v_products_full AS
SELECT p.*, m.name AS merchant_verified_name, m.is_verified, m.has_subscription
FROM products p JOIN merchants m ON m.id = p.merchant_id
WHERE p.is_deleted = false AND m.is_banned = false;

-- ── B. schema_migrations tracking ──

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ DEFAULT NOW()
);

INSERT INTO schema_migrations (version) VALUES (8)
ON CONFLICT (version) DO NOTHING;

-- ── C. Missing indexes ──

-- C2. Order status: partial index covering only active (non-terminal) statuses.
--     Terminal statuses (delivered, cancelled) are excluded to keep the index small.
CREATE INDEX IF NOT EXISTS idx_orders_status_active
    ON orders (status, created_at DESC)
    WHERE status IN ('pending','confirmed','shipped');
