-- rollback-05.sql
--
-- OPERATOR PRECONDITIONS (read before running):
--   * Stop the backend first (no live writers).
--   * Take a fresh pg_dump backup (direct endpoint) before running.
--   * Run with psql -v ON_ERROR_STOP=1 so a failure cannot leave a
--     half-rolled state with ledgers cleared but objects present.
--
-- Rollback scope (unchanged intent): remove everything migration 05 created
-- (orders table, its updated_at trigger/function) and clear BOTH migration
-- ledgers for every migration that creates or alters objects on orders, so
-- re-running migrate-prod.sh recreates orders (EMPTY — this is a destructive
-- rollback: all order rows are lost) and re-applies the cleared migrations
-- in chain order, recreating their indexes/constraints on the fresh table.
--
-- Migrations touching orders and therefore cleared here:
--   05 orders table itself                 (05_orders.sql)
--   08 money type conversion               (08_money_type.sql)
--   11 idx_orders_merchant_time            (11_analytics_dashboard.sql)
--   17 idx_orders_*_cursor                 (17_chat_order_payment_hardening.sql)
--   21 idx_orders_buyer_status             (21_performance_and_correctness.sql)
--   34 drops of the old orders indexes     (34_drop_duplicate_indexes.sql)
--   36 orders type/status constraints      (36_constraints_hardening.sql)
-- Without clearing each of these in BOTH ledgers the runner believes they
-- are applied and never recreates their objects on the new orders table
-- (audit F-09). Note: no other migration creates an "order_items" table —
-- an earlier version of this file dropped one; that line was wrong and is
-- removed.
--   62 orders FKs/CHECKs                   (62_db_integrity_corrective.sql)

BEGIN;

DO $$
BEGIN
  IF to_regclass('public.orders') IS NOT NULL THEN
    EXECUTE 'DROP TRIGGER IF EXISTS trg_orders_updated ON orders';
    EXECUTE 'DROP INDEX IF EXISTS idx_orders_buyer_status';
    EXECUTE 'DROP TABLE orders';
  END IF;
END $$;

DROP FUNCTION IF EXISTS update_orders_updated_at();

DO $$
BEGIN
  IF to_regclass('public.migration_ledger') IS NOT NULL THEN
    DELETE FROM migration_ledger WHERE filename IN (
      '05_orders.sql','08_money_type.sql','11_analytics_dashboard.sql',
      '17_chat_order_payment_hardening.sql','21_performance_and_correctness.sql',
      '34_drop_duplicate_indexes.sql','36_constraints_hardening.sql',
      '62_db_integrity_corrective.sql');
  END IF;
  IF to_regclass('public.schema_migrations') IS NOT NULL THEN
    DELETE FROM schema_migrations WHERE version IN (5, 8, 11, 17, 21, 34, 36, 62);
  END IF;
END $$;

COMMIT;
