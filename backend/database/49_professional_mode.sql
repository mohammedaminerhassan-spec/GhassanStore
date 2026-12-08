-- 49_professional_mode.sql
--
-- Separates personal consumer accounts from professional merchant stores.
-- Newly registered accounts default to 'personal'; users can upgrade to
-- 'professional' via POST /api/v1/auth/professional-mode.

-- 1) Columns only: keep the ACCESS EXCLUSIVE lock as short as possible.
BEGIN;
ALTER TABLE merchants
    ADD COLUMN IF NOT EXISTS account_type TEXT NOT NULL DEFAULT 'personal',
    ADD COLUMN IF NOT EXISTS store_description TEXT NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS store_address TEXT NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS professional_activated_at TIMESTAMPTZ;
COMMIT;

-- 2) Backfill existing sellers in its own transaction (no DDL lock held).
BEGIN;
UPDATE merchants m
SET account_type = 'professional',
    professional_activated_at = COALESCE(professional_activated_at, NOW())
WHERE account_type = 'personal'
  AND (
      EXISTS (SELECT 1 FROM products p WHERE p.merchant_id = m.id AND p.is_deleted = false)
      OR EXISTS (SELECT 1 FROM reels r WHERE r.merchant_id = m.id AND r.is_deleted = false)
  );
COMMIT;

-- 3) Enforce the value set without locking the table for the validation scan.
ALTER TABLE merchants DROP CONSTRAINT IF EXISTS chk_merchants_account_type;
ALTER TABLE merchants
    ADD CONSTRAINT chk_merchants_account_type
    CHECK (account_type IN ('personal', 'professional')) NOT VALID;
ALTER TABLE merchants VALIDATE CONSTRAINT chk_merchants_account_type;

-- 4) The stores directory queries account_type = 'professional' (NOT NULL),
--    so the partial index predicate must match that exactly.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_merchants_professional_created
    ON merchants (created_at DESC)
    WHERE is_banned = false AND account_type = 'professional';

INSERT INTO schema_migrations (version) VALUES (49)
ON CONFLICT (version) DO NOTHING;
