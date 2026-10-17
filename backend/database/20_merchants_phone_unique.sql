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
