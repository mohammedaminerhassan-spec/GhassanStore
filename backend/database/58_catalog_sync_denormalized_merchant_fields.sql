-- 58_catalog_sync_denormalized_merchant_fields.sql
--
-- Denormalized merchant fields on products/reels/comments were only half
-- synced: products.merchant_name had a trigger (schema.sql), but
-- products.merchant_phone, reels.merchant_name/avatar and
-- comments.merchant_name/avatar drifted forever after a merchant edited
-- their profile (audit F-19) — feeds then showed stale names/avatars or a
-- stale WhatsApp number. Add sync triggers mirroring the existing
-- name-sync pattern, plus a one-time backfill of drifted rows.
-- Idempotent: CREATE OR REPLACE FUNCTION + DROP TRIGGER IF EXISTS.

CREATE OR REPLACE FUNCTION sync_product_merchant_phone() RETURNS trigger AS $$
BEGIN
    UPDATE products SET merchant_phone = COALESCE(NEW.phone, '') WHERE merchant_id = NEW.id;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_sync_product_merchant_phone ON merchants;
CREATE TRIGGER trg_sync_product_merchant_phone
    AFTER UPDATE OF phone ON merchants
    FOR EACH ROW EXECUTE FUNCTION sync_product_merchant_phone();

CREATE OR REPLACE FUNCTION sync_reel_comment_merchant() RETURNS trigger AS $$
BEGIN
    UPDATE reels SET merchant_name = NEW.name, merchant_avatar = COALESCE(NEW.avatar_uri, '')
     WHERE merchant_id = NEW.id;
    UPDATE comments SET merchant_name = NEW.name, merchant_avatar = COALESCE(NEW.avatar_uri, '')
     WHERE merchant_id = NEW.id;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_sync_reel_comment_merchant ON merchants;
CREATE TRIGGER trg_sync_reel_comment_merchant
    AFTER UPDATE OF name, avatar_uri ON merchants
    FOR EACH ROW EXECUTE FUNCTION sync_reel_comment_merchant();

-- One-time backfill of already-drifted rows.
UPDATE products p SET merchant_phone = COALESCE(m.phone, '')
  FROM merchants m
 WHERE p.merchant_id = m.id
   AND p.merchant_phone IS DISTINCT FROM COALESCE(m.phone, '');

UPDATE reels r SET merchant_name = m.name, merchant_avatar = COALESCE(m.avatar_uri, '')
  FROM merchants m
 WHERE r.merchant_id = m.id
   AND (r.merchant_name IS DISTINCT FROM m.name
        OR r.merchant_avatar IS DISTINCT FROM COALESCE(m.avatar_uri, ''));

UPDATE comments c SET merchant_name = m.name, merchant_avatar = COALESCE(m.avatar_uri, '')
  FROM merchants m
 WHERE c.merchant_id = m.id
   AND (c.merchant_name IS DISTINCT FROM m.name
        OR c.merchant_avatar IS DISTINCT FROM COALESCE(m.avatar_uri, ''));

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
INSERT INTO schema_migrations (version) VALUES (58)
ON CONFLICT (version) DO NOTHING;
