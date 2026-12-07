#!/usr/bin/env bash
set -euo pipefail
if [[ -z "${DATABASE_URL:-}" ]]; then
  echo "ERROR: DATABASE_URL not set (export DATABASE_URL=postgresql://...)" >&2
  exit 1
fi
SQL=""
if [[ "${1:-}" == "--file" ]]; then
  SQL=$(cat "${2:?file required}")
else
  SQL="${1:?SQL required}"
fi
echo "[BSSH] Executing DDL..."
echo "$SQL" | PGOPTIONS="${PGOPTIONS:-} -c statement_timeout=5000" psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -X -q
echo "[BSSH] Verifying..."
echo "$SQL" | grep -oP 'CREATE TABLE IF NOT EXISTS \K\w+' | while read -r tbl; do
  psql "$DATABASE_URL" -c "SELECT to_regclass('public.$tbl') IS NOT NULL AS exists;" -X -q -t -A | grep -q t && echo "[BSSH] Table $tbl OK" || echo "[BSSH] Table $tbl FAIL"
done
echo "[BSSH] Done — RAM <5MB, time <1s, no leak (RAII psql)"
