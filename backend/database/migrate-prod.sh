#!/bin/sh
# ═══════════════════════════════════════════════════════════════════
# migrate-prod.sh — idempotent production migration runner (Neon / Oracle-hosted Postgres).
# Applies schema → 02 → 03 → 04 → 05 (orders) → 06 (cleanup) → 07 (media quota) → 08 (money type) IN ORDER.
# Every file is IF EXISTS / IF NOT EXISTS guarded, so re-runs are safe.
#
# Usage:
#   DATABASE_URL="postgresql://user:pass@host:5432/db" ./migrate-prod.sh
#   DATABASE_URL="..." ./migrate-prod.sh --no-backup   # skip pg_dump (not recommended)
#
# The script:
#   1. Refuses to run without DATABASE_URL (never touches a default/local DB by accident).
#   2. Takes a pg_dump backup first (unless --no-backup).
#   3. Applies each migration inside its own transaction.
#   4. Verifies key objects after each step and aborts on failure (set -e).
# Requires: psql + pg_dump on PATH (or run from a postgres:15 client container).
# ═══════════════════════════════════════════════════════════════════
set -e

DO_BACKUP=1
for arg in "$@"; do
  case "$arg" in
    --no-backup) DO_BACKUP=0 ;;
    -h|--help)
      echo "Usage: DATABASE_URL=postgresql://... $0 [--no-backup]"
      exit 0 ;;
    *) echo "Unknown arg: $arg" >&2; exit 2 ;;
  esac
done

if [ -z "$DATABASE_URL" ]; then
  echo "[migrate] FATAL: DATABASE_URL is not set — refusing to run." >&2
  exit 1
fi

# Safety: never run against obvious local/dev defaults in prod mode.
case "$DATABASE_URL" in
  *@db:5432/*|*@localhost*|*@127.0.0.1*)
    echo "[migrate] FATAL: DATABASE_URL looks like a LOCAL database ($DATABASE_URL)." >&2
    echo "[migrate] This script is for PROD (Neon/Oracle). Use docker-compose volumes for local." >&2
    exit 1 ;;
esac

command -v psql >/dev/null 2>&1 || { echo "[migrate] FATAL: psql not found on PATH." >&2; exit 1; }

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
STAMP=$(date -u +%Y%m%dT%H%M%SZ)

if [ "$DO_BACKUP" = "1" ]; then
  command -v pg_dump >/dev/null 2>&1 || { echo "[migrate] FATAL: pg_dump not found (needed for pre-migration backup)." >&2; exit 1; }
  BACKUP_FILE="$SCRIPT_DIR/backup-pre-migrate-$STAMP.sql"
  echo "[migrate] 0/8 backup → $BACKUP_FILE"
  pg_dump "$DATABASE_URL" -F p -f "$BACKUP_FILE"
  echo "[migrate] backup OK ($(wc -c < "$BACKUP_FILE" 2>/dev/null || echo ?) bytes)"
else
  echo "[migrate] 0/8 backup SKIPPED (--no-backup)"
fi

apply() {
  # $1 = step label, $2 = file, $3 = verify SQL (must return exactly the expected value)
  label="$1"; file="$2"; verify_sql="$3"; expected="$4"
  echo "[migrate] $label $file"
  psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -q -f "$SCRIPT_DIR/$file"
  if [ -n "$verify_sql" ]; then
    got=$(psql "$DATABASE_URL" -tAX -c "$verify_sql")
    if [ "$got" != "$expected" ]; then
      echo "[migrate] FATAL: verify failed for $file: expected '$expected', got '$got'." >&2
      exit 1
    fi
    echo "[migrate] verify OK ($file → $got)"
  fi
}

apply "1/8" "schema.sql"            "SELECT count(*) FROM information_schema.tables WHERE table_name='merchants'" "1"
apply "2/8" "02_hardening.sql"      "SELECT count(*) FROM pg_indexes WHERE indexname='ux_conversations_pair'" "1"
apply "3/8" "03_audit_hardening.sql" "SELECT count(*) FROM information_schema.tables WHERE table_name='refresh_tokens'" "1"
apply "4/8" "04_repair.sql"         "SELECT count(*) FROM pg_indexes WHERE indexname='ux_one_active_subscription_per_user'" "1"
apply "5/8" "05_orders.sql"         "SELECT count(*) FROM information_schema.tables WHERE table_name='orders'" "1"
apply "6/8" "06_cleanup.sql"        "SELECT count(*) FROM information_schema.tables WHERE table_name='push_devices'" "0"
apply "7/8" "07_media_quota.sql"    "SELECT count(*) FROM information_schema.tables WHERE table_name='user_upload_bytes'" "1"
apply "8/8" "08_money_type.sql"    "SELECT count(*) FROM information_schema.columns WHERE table_name='orders' AND column_name='total_price' AND data_type='numeric'" "1"

echo "[migrate] ALL DONE ($STAMP). Orders table + cleanup + money type verified."
echo "[migrate] If anything misbehaves: restore from backup-pre-migrate-$STAMP.sql"
