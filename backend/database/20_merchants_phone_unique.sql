-- merchants.phone is a second login identifier (AuthService::loginNormal
-- matches lower(email) OR phone), but nothing stopped two accounts from
-- carrying the same phone. The lookup had no ORDER BY, so which account won
-- the LIMIT 1 flipped between calls: a legitimate user could be told their
-- password was wrong while a different account held it, and phone login could
-- silently resolve to the wrong merchant.
--
-- Keep the oldest account for each phone (created_at, then id as tiebreak) and
-- blank the rest, then enforce uniqueness. NULLIF keeps social-login rows that
-- store phone = '' out of the constraint entirely.

WITH ranked AS (
    SELECT id,
           row_number() OVER (
               PARTITION BY phone
               ORDER BY created_at ASC, id ASC
           ) AS rn
      FROM merchants
     WHERE phone IS NOT NULL AND btrim(phone) <> ''
)
UPDATE merchants m
   SET phone = ''
  FROM ranked r
 WHERE m.id = r.id AND r.rn > 1;

CREATE UNIQUE INDEX IF NOT EXISTS ux_merchants_phone_ci
  ON merchants (phone)
  WHERE phone IS NOT NULL AND btrim(phone) <> '';

INSERT INTO schema_migrations (version) VALUES (20) ON CONFLICT (version) DO NOTHING;

DO $$ BEGIN
    RAISE NOTICE '20_merchants_phone_unique applied: phone is now a unique login identifier';
END $$;