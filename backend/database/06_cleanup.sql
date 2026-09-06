-- ══════════════════════════════════════════════════════════════
-- 06_cleanup.sql — P1 FIX: hardening drift leftovers.
--  A. Drop duplicate trigram indexes (schema 405-406 vs 02_hardening 42-43
--     `..._trgm2` identical) — halves write amplification on products.
--  B. Drop legacy conversations UNIQUE(user1,user2) kept alongside the correct
--     LEAST/GREATEST pair-unique (02_hardening:15). The old one allowed (A,B)+(B,A)
--     duplicates and produced confusing constraint-violation messages.
--  C. Drop dead push_devices table (03_audit only, no controller reads it).
-- All statements IF EXISTS / guarded — safe to run on fresh + migrated DBs.
-- ══════════════════════════════════════════════════════════════

-- A. trigram duplicates (keep schema.sql originals, drop the ...2 copies)
DROP INDEX IF EXISTS idx_products_title_trgm2;
DROP INDEX IF EXISTS idx_products_desc_trgm2;

-- B. legacy pair-unique (name varies by PG version — drop by any known name)
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'conversations_user1_id_user2_id_key') THEN
    ALTER TABLE conversations DROP CONSTRAINT conversations_user1_id_user2_id_key;
  END IF;
END $$;
-- Ensure the correct canonical constraint exists (idempotent)
CREATE UNIQUE INDEX IF NOT EXISTS ux_conversations_pair ON conversations (LEAST(user1_id, user2_id), GREATEST(user1_id, user2_id));

-- C. dead table (never read by any controller; documented in FINAL_REPAIR_REPORT)
DROP TABLE IF EXISTS push_devices;
