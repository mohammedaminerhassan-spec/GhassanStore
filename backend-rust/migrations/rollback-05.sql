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
