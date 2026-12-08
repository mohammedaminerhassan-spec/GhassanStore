DROP TRIGGER IF EXISTS trg_orders_updated ON orders;
DROP FUNCTION IF EXISTS update_orders_updated_at();
-- Dependent objects created on top of orders by later migrations.
DROP TABLE IF EXISTS order_items;
DROP TABLE IF EXISTS orders;
-- Without this the runner still believes 05 is applied and never recreates it.
DO $$
BEGIN
  IF to_regclass('public.migration_ledger') IS NOT NULL THEN
    DELETE FROM migration_ledger WHERE filename IN (
      '05_orders.sql','08_money_type.sql','11_analytics_dashboard.sql',
      '17_chat_order_payment_hardening.sql','36_constraints_hardening.sql');
  END IF;
END $$;
