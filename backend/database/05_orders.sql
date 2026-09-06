-- ══════════════════════════════════════════════════════════════
-- 05_orders.sql — P0 FIX: server-side orders (checkout was local-only).
-- Previously OrdersRepository stored orders in SharedPrefs `orders_json`:
-- wiped on clear-data, no stock decrement, no idempotency, no merchant view.
-- Now: durable orders with transactional stock decrement + idempotency key.
-- Mounted as 05-orders.sql in docker-compose (after 04-repair).
-- ══════════════════════════════════════════════════════════════

CREATE TABLE IF NOT EXISTS orders (
    id TEXT PRIMARY KEY,                    -- client UUID (idempotent retry safe)
    buyer_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    merchant_id TEXT NOT NULL REFERENCES merchants(id) ON DELETE CASCADE,
    product_id TEXT NOT NULL REFERENCES products(id) ON DELETE RESTRICT,
    quantity INTEGER NOT NULL CHECK (quantity >= 1 AND quantity <= 999),
    unit_price DOUBLE PRECISION NOT NULL CHECK (unit_price >= 0),
    total_price DOUBLE PRECISION NOT NULL CHECK (total_price >= 0),
    currency TEXT NOT NULL DEFAULT 'MAD',
    status TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','confirmed','shipped','delivered','cancelled')),
    idempotency_key TEXT NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_orders_idempotency ON orders(buyer_id, idempotency_key) WHERE idempotency_key <> '';
CREATE INDEX IF NOT EXISTS idx_orders_buyer ON orders(buyer_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_orders_merchant ON orders(merchant_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_orders_product ON orders(product_id);
CREATE INDEX IF NOT EXISTS idx_orders_status ON orders(status) WHERE status IN ('pending','confirmed','shipped');

-- Status transitions are append-only in practice; updated_at trigger:
CREATE OR REPLACE FUNCTION update_orders_updated_at() RETURNS trigger AS $$
BEGIN NEW.updated_at = NOW(); RETURN NEW; END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_orders_updated ON orders;
CREATE TRIGGER trg_orders_updated BEFORE UPDATE ON orders
    FOR EACH ROW EXECUTE FUNCTION update_orders_updated_at();
