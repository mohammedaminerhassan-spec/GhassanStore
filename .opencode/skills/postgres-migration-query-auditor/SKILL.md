---
name: postgres-migration-query-auditor
description: Audit GhassanStore PostgreSQL versions, migrations, indexes, analytics queries, connection budget and recovery path.
compatibility: opencode
---

# PostgreSQL Migration and Query Auditor

## Version and migration safety
- Record the actual production and local PostgreSQL versions separately; inspect image tags, provider plan/version and `SELECT version()` where available.
- Review all SQL migration files in order, including functions introduced in newer PostgreSQL versions, extension requirements, transactional/non-transactional DDL, backfills, locks and idempotency.
- For the reported migration 21 issue, recheck `pg_input_is_valid` availability for the chosen minimum version. Never assume the audit context remains current without examining the branch.
- Never run schema-reset, destructive backfill, or init scripts against production. Test against a disposable database with empty data directory, then test upgrading/restoring representative sanitized data.
- Make migration changes backward compatible with the intended rollout sequence. Include rollback limitations and backups.

## Query performance
- Focus on product list/search/detail, feeds, auth refresh, chat history, notifications, analytics, upload quota, orders/payments.
- Use parameterized SQL and check dynamic identifiers/conditions separately.
- Use `EXPLAIN (ANALYZE, BUFFERS)` on staging-sized data, and `pg_stat_statements`/`pg_stat_user_indexes` when available. Don't add/remove indexes based solely on naming or short-lived scan counts.
- Pay attention to all-history queries, missing range constraints, row estimate errors, N+1 queries, large joins, sorts, and indexes' write/WAL cost.
- Check connection count across every application instance plus jobs/admin tasks and pooler. Don't inflate pools beyond DB capacity.
- Analytics rollups require defined timezone, lateness, duplicate/idempotent updates, and rebuild/recovery strategy.

## GhassanStore initial findings to verify
Compose specifies local `postgres:15.7-alpine`, migration 21 calls `pg_input_is_valid(..., 'jsonb')`, and Compose profiles gate local DB/PgBouncer while default URL points to `db:5432`. Analytics report queries appear to aggregate `analytics_events` without a time predicate despite a daily rollup table. Verify all details before fixing.

## Done means
The exact declared Postgres version passes clean initialization, migrations, integration tests and restore test; hot query plans and timings are recorded; connection-pool waits and write overhead are measured; no unsupported claim is made from a YAML file alone.
