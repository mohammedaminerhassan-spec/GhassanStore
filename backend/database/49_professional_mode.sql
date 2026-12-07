-- 49_professional_mode.sql
--
-- Separates personal consumer accounts from professional merchant stores.
-- Newly registered accounts default to 'personal'; users can upgrade to
-- 'professional' via POST /api/v1/auth/professional-mode.
BEGIN;

ALTER TABLE merchants
    ADD COLUMN IF NOT EXISTS account_type TEXT NOT NULL DEFAULT 'personal',
    ADD COLUMN IF NOT EXISTS store_description TEXT NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS store_address TEXT NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS professional_activated_at TIMESTAMPTZ;

-- Preserve existing sellers who already published products or reels.
UPDATE merchants m
SET account_type = 'professional',
    professional_activated_at = COALESCE(professional_activated_at, NOW())
WHERE account_type = 'personal'
  AND (
      EXISTS (SELECT 1 FROM products p WHERE p.merchant_id = m.id AND p.is_deleted = false)
      OR EXISTS (SELECT 1 FROM reels r WHERE r.merchant_id = m.id AND r.is_deleted = false)
  );

INSERT INTO schema_migrations (version) VALUES (49)
ON CONFLICT (version) DO NOTHING;

COMMIT;

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_merchants_professional_created
    ON merchants (created_at DESC)
    WHERE is_banned = false AND account_type = 'professional';
