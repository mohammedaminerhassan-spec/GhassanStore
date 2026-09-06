# Neon production migration — orders (05) + cleanup (06)

> **Why:** `OrderController` (new) needs the `orders` table. Until this runs,
> every `POST /api/v1/orders` returns **500** and the app silently keeps
> local-only orders. `06_cleanup.sql` removes duplicate indexes/constraints
> (safe, guarded).

## Option A — guided script (recommended)

Requirements on your machine: `psql` + `pg_dump` (PostgreSQL 15 client tools).

```bat
REM Windows (cmd) — values never echoed:
set DATABASE_URL=postgresql://USER:PASS@HOST:5432/DB?sslmode=require
cd backend\database
sh migrate-prod.sh
```

```sh
# Linux/macOS:
DATABASE_URL="postgresql://USER:PASS@HOST:5432/DB?sslmode=require" ./migrate-prod.sh
```

The script: refuses local URLs, takes a `backup-pre-migrate-*.sql` first,
applies `schema → 02 → 03 → 04 → 05 → 06` with per-step verification, aborts
on the first failure. Re-runs are safe (all files idempotent).

## Option B — manual (Neon dashboard → SQL editor)

Run **in this exact order**, one file at a time, stop on first error:

1. `schema.sql` (creates missing tables only)
2. `02_hardening.sql`
3. `03_audit_hardening.sql`
4. `04_repair.sql`
5. **`05_orders.sql`** ← the new orders table
6. **`06_cleanup.sql`** ← drops duplicate trigram indexes, legacy constraint, dead table

Verify:

```sql
SELECT count(*) FROM orders;                       -- 0, table exists
SELECT indexname FROM pg_indexes
 WHERE indexname IN ('ux_orders_idempotency','idx_orders_buyer','idx_orders_merchant');  -- 3 rows
SELECT count(*) FROM pg_indexes
 WHERE indexname LIKE '%_trgm2';                   -- 0 rows (duplicates gone)
```

## Rollback

- Full: restore the `backup-pre-migrate-*.sql` taken by the script.
- Orders only: `psql $DATABASE_URL -f rollback-05.sql`
  (note: already-decremented stock is NOT auto-restored — business decision).

## After migration

1. Restart backend (picks up `OrderController` — no config change needed).
2. `POST /api/v1/orders` should return **201** (test with a throwaway product).
3. Android: place a test order → appears in merchant view after refresh.
