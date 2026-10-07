#!/bin/sh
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

case "$DATABASE_URL" in
  *@db:5432/*|*@localhost*|*@127.0.0.1*)
    _db_shape=$(printf '%s' "$DATABASE_URL" | sed -e 's#://[^@]*@#://***@#' -e 's#?.*$##')
    echo "[migrate] FATAL: DATABASE_URL looks like a LOCAL database (${_db_shape})." >&2
    echo "[migrate] This script is for PROD (Neon/Oracle). Use docker-compose volumes for local." >&2
    exit 1 ;;
esac

command -v psql >/dev/null 2>&1 || { echo "[migrate] FATAL: psql not found on PATH." >&2; exit 1; }

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
STAMP=$(date -u +%Y%m%dT%H%M%SZ)

if [ "$DO_BACKUP" = "1" ]; then
  command -v pg_dump >/dev/null 2>&1 || { echo "[migrate] FATAL: pg_dump not found (needed for pre-migration backup)." >&2; exit 1; }
  BACKUP_FILE="$SCRIPT_DIR/backup-pre-migrate-$STAMP.sql"
  echo "[migrate] 0/10 backup → $BACKUP_FILE"
  pg_dump "$DATABASE_URL" -F p -f "$BACKUP_FILE"
  echo "[migrate] backup OK ($(wc -c < "$BACKUP_FILE" 2>/dev/null || echo ?) bytes)"
else
  echo "[migrate] 0/10 backup SKIPPED (--no-backup)"
fi

apply() {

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

apply "1/12" "schema.sql"            "SELECT count(*) FROM information_schema.tables WHERE table_name='merchants'" "1"
apply "2/12" "02_hardening.sql"      "SELECT count(*) FROM pg_indexes WHERE indexname='ux_conversations_pair'" "1"
apply "3/12" "03_audit_hardening.sql" "SELECT count(*) FROM information_schema.tables WHERE table_name='refresh_tokens'" "1"
apply "4/12" "04_repair.sql"         "SELECT count(*) FROM pg_indexes WHERE indexname='ux_one_active_subscription_per_user'" "1"
apply "5/12" "05_orders.sql"         "SELECT count(*) FROM information_schema.tables WHERE table_name='orders'" "1"
apply "6/12" "06_cleanup.sql"        "SELECT count(*) FROM information_schema.tables WHERE table_name='push_devices'" "0"
apply "7/12" "07_media_quota.sql"    "SELECT count(*) FROM information_schema.tables WHERE table_name='user_upload_bytes'" "1"
apply "8/12" "08_money_type.sql"    "SELECT count(*) FROM information_schema.columns WHERE table_name='orders' AND column_name='total_price' AND data_type='numeric'" "1"
apply "9/12" "09_comment_images.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='comments' AND column_name='image_url'" "1"
apply "10/12" "10_architecture_fixes.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_merchants_active_created'" "1"
apply "11/12" "11_analytics_dashboard.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_analytics_events_time'" "1"
apply "12/15" "12_backend_p0_indexes.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_push_tokens_last_seen'" "1"
apply "13/15" "13_refresh_family.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='refresh_tokens' AND column_name='family_id'" "1"
apply "14/15" "14_fts_backfill.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_products_title_trgm'" "1"
apply "15/15" "15_reels_feed.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_reels_feed_cover'" "1"

echo "[migrate] ALL DONE ($STAMP). Orders table + cleanup + money type + architecture fixes + analytics + backend P0 indexes + refresh family + FTS backfill + reels feed cover verified."
echo "[migrate] If anything misbehaves: restore from backup-pre-migrate-$STAMP.sql"
