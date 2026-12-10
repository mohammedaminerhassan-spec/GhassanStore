#!/usr/bin/env bash
set -euo pipefail
# Bounded connect timeout BEFORE any psql invocation (F-20): libpq's default
# connect_timeout is unbounded, so an unreachable DB used to hang forever.
export PGCONNECT_TIMEOUT="${PGCONNECT_TIMEOUT:-5}"
if [[ -z "${DATABASE_URL:-}" ]]; then
  echo "ERROR: DATABASE_URL not set (export DATABASE_URL=postgresql://...)" >&2
  exit 1
fi
# Same local-URL guard as backup-prod.sh: refuse to run ad-hoc DDL against a
# developer/local database by accident (single-VM Oracle layout opts in with
# ALLOW_LOCAL_DB=1).
if [[ "${ALLOW_LOCAL_DB:-0}" != "1" ]]; then
  case "$DATABASE_URL" in
    *@db:5432/*|*@localhost*|*@127.0.0.1*)
      echo "ERROR: refusing to run against a LOCAL-looking database. Set ALLOW_LOCAL_DB=1 for the single-VM Oracle deployment." >&2
      exit 1 ;;
  esac
fi
# DDL (and especially CREATE INDEX CONCURRENTLY / \gexec files) requires a
# direct/session endpoint, never a transaction pooler.
case "$DATABASE_URL" in
  *-pooler.*|*"pgbouncer"*)
    echo "ERROR: DATABASE_URL looks like a pooler endpoint (-pooler.); DDL requires the direct endpoint." >&2
    exit 1 ;;
esac
SQL=""
if [[ "${1:-}" == "--file" ]]; then
  SQL=$(cat "${2:?file required}")
else
  SQL="${1:?SQL required}"
fi
echo "[BSSH] Executing DDL..."
# No statement_timeout here (F-20): DDL on a live table can legitimately run
# longer than 5s; the old 5000ms cap killed builds mid-flight. Bounded
# timeouts apply to the cheap verify queries below only.
echo "$SQL" | psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -X -q
echo "[BSSH] Verifying..."
failures=0
tables=$(echo "$SQL" | grep -oP 'CREATE TABLE IF NOT EXISTS \K\w+' || true)
if [[ -z "$tables" ]]; then
  echo "[BSSH] No CREATE TABLE statements found — nothing to verify."
fi
while IFS= read -r tbl; do
  [[ -z "$tbl" ]] && continue
  if PGOPTIONS="${PGOPTIONS:-} -c statement_timeout=5000" psql "$DATABASE_URL" -c "SELECT to_regclass('public.$tbl') IS NOT NULL AS exists;" -X -q -t -A | grep -q t; then
    echo "[BSSH] Table $tbl OK"
  else
    echo "[BSSH] Table $tbl FAIL" >&2
    failures=$((failures + 1))
  fi
done <<< "$tables"
if [[ "$failures" -gt 0 ]]; then
  echo "[BSSH] FAILED: $failures table(s) missing after DDL." >&2
  exit 1
fi
echo "[BSSH] Done."
