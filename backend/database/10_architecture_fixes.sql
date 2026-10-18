DO $$ BEGIN
  IF EXISTS (
    SELECT 1 FROM information_schema.tables
    WHERE table_name = 'auth_identities'
  ) THEN
    ALTER TABLE auth_identities DROP CONSTRAINT IF EXISTS auth_identities_provider_check;
    ALTER TABLE auth_identities
      ADD CONSTRAINT auth_identities_provider_check
      CHECK (provider IN ('email','google','firebase','facebook'));
  END IF;
END $$;
ALTER TABLE IF EXISTS conversations DROP COLUMN IF EXISTS unread_count;
DROP INDEX IF EXISTS idx_merchants_banned_created;
CREATE INDEX IF NOT EXISTS idx_merchants_active_created
  ON merchants(is_banned, created_at DESC) WHERE is_banned=false;
DO $$
DECLARE
    v_batch CONSTANT integer := 1000;
    v_cursor TEXT := '';
    v_next TEXT;
    v_rows integer;
BEGIN
    LOOP
        WITH picked AS (
            SELECT p.id
              FROM products p
              JOIN merchants m ON m.id = p.merchant_id
             WHERE p.id > v_cursor
               AND (p.merchant_name IS NULL OR p.merchant_name = '' OR p.merchant_name <> m.name)
             ORDER BY p.id
             LIMIT v_batch
        ), upd AS (
            UPDATE products p
               SET merchant_name = m.name
              FROM picked k
              JOIN merchants m ON m.id = p.merchant_id
             WHERE p.id = k.id
            RETURNING 1
        )
        SELECT count(*) INTO v_rows FROM upd;
        SELECT COALESCE(max(p.id), '') INTO v_next FROM products p WHERE p.id > v_cursor;
        v_cursor := v_next;
        EXIT WHEN v_next = '';
    END LOOP;
    RAISE NOTICE '10_architecture_fixes: merchant_name backfill completed';
END $$;
CREATE OR REPLACE FUNCTION sync_product_merchant_name() RETURNS trigger AS $$
BEGIN
  IF NEW.name IS DISTINCT FROM OLD.name THEN
    UPDATE products SET merchant_name = NEW.name WHERE merchant_id = NEW.id;
  END IF;
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_sync_product_merchant_name ON merchants;
CREATE TRIGGER trg_sync_product_merchant_name AFTER UPDATE OF name ON merchants
  FOR EACH ROW EXECUTE FUNCTION sync_product_merchant_name();
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE INDEX IF NOT EXISTS idx_products_title_desc_trgm
  ON products USING gin (title gin_trgm_ops, description gin_trgm_ops);
DO $$ BEGIN
  RAISE NOTICE 'auth_identities providers allowed: email, google, firebase, facebook';
  RAISE NOTICE 'conversations.unread_count dropped if it existed';
  RAISE NOTICE '10_architecture_fixes applied successfully';
END $$;
