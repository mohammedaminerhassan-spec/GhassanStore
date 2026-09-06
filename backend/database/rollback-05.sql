-- ══════════════════════════════════════════════════════════════
-- rollback-05.sql — emergency rollback for 05_orders.sql ONLY.
-- Drops the orders feature (table + trigger + function). Products stock that
-- was already decremented is NOT auto-restored (stock moves are business
-- events; restore from the pre-migration pg_dump backup for full revert).
-- Run: psql $DATABASE_URL -v ON_ERROR_STOP=1 -f rollback-05.sql
-- ══════════════════════════════════════════════════════════════

DROP TRIGGER IF EXISTS trg_orders_updated ON orders;
DROP FUNCTION IF EXISTS update_orders_updated_at();
DROP TABLE IF EXISTS orders;
