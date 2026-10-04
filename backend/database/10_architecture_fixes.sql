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

UPDATE products p
SET merchant_name = m.name
FROM merchants m
WHERE p.merchant_id = m.id
  AND (p.merchant_name IS NULL OR p.merchant_name = '' OR p.merchant_name <> m.name);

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
