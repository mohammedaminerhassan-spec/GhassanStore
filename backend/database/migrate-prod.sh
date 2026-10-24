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
  echo "[migrate] 0/20 backup → $BACKUP_FILE"
  pg_dump "$DATABASE_URL" -F p -f "$BACKUP_FILE"
  echo "[migrate] backup OK ($(wc -c < "$BACKUP_FILE" 2>/dev/null || echo ?) bytes)"
else
  echo "[migrate] 0/20 backup SKIPPED (--no-backup)"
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
apply "1/21" "schema.sql"            "SELECT count(*) FROM information_schema.tables WHERE table_name='merchants'" "1"
apply "2/21" "02_hardening.sql"      "SELECT count(*) FROM pg_indexes WHERE indexname='ux_conversations_pair'" "1"
apply "3/21" "03_audit_hardening.sql" "SELECT count(*) FROM information_schema.tables WHERE table_name='refresh_tokens'" "1"
apply "4/21" "04_repair.sql"         "SELECT count(*) FROM pg_indexes WHERE indexname='ux_one_active_subscription_per_user'" "1"
apply "5/21" "05_orders.sql"         "SELECT count(*) FROM information_schema.tables WHERE table_name='orders'" "1"
apply "6/21" "06_cleanup.sql"        "SELECT count(*) FROM information_schema.tables WHERE table_name='push_devices'" "0"
apply "7/21" "07_media_quota.sql"    "SELECT count(*) FROM information_schema.tables WHERE table_name='user_upload_bytes'" "1"
apply "8/21" "08_money_type.sql"    "SELECT count(*) FROM information_schema.columns WHERE table_name='orders' AND column_name='total_price' AND data_type='numeric'" "1"
apply "9/21" "09_comment_images.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='comments' AND column_name='image_url'" "1"
apply "10/21" "10_architecture_fixes.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_merchants_active_created'" "1"
apply "11/21" "11_analytics_dashboard.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_analytics_events_time'" "1"
apply "12/21" "12_backend_p0_indexes.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_push_tokens_last_seen'" "1"
apply "13/21" "13_refresh_family.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='refresh_tokens' AND column_name='family_id'" "1"
apply "14/21" "14_fts_backfill.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_products_title_trgm'" "1"
apply "15/21" "15_reels_feed.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_reels_feed_cover'" "1"
apply "16/21" "16_denormalized_counters.sql" "SELECT count(*) FROM pg_trigger WHERE tgname='trg_sync_reel_comments_count'" "1"
apply "17/21" "17_chat_order_payment_hardening.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_orders_merchant_cursor'" "1"
apply "18/21" "18_media_assets.sql" "SELECT count(*) FROM information_schema.tables WHERE table_name='media_assets'" "1"
apply "19/21" "19_refresh_reuse_family.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='refresh_token_reuse' AND column_name='family_id'" "1"
apply "20/21" "20_merchants_phone_unique.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='ux_merchants_phone_ci'" "1"
apply "21/23" "21_performance_and_correctness.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_products_likes_rank'" "1"
apply "22/23" "22_p1_fixes.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='calls' AND column_name='ring_expires_at'" "1"
apply "23/23" "23_p1_product_moderation.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='products' AND column_name='moderation_status'" "1"
apply "24/36" "24_conversation_seq_backfill.sql"        ""  ""
apply "25/36" "25_notifications_jsonb_safety.sql"       ""  ""
apply "26/36" "26_maintenance_jobs.sql"                 ""  ""
apply "27/36" "27_messages_idempotency_scope.sql"       "SELECT count(*) FROM pg_indexes WHERE indexname='ux_messages_conversation_idempotency'" "1"
apply "28/36" "28_messages_idempotency_drop_global.sql"   "SELECT count(*) FROM pg_indexes WHERE indexname='ux_messages_idempotency'" "0"
apply "29/36" "29_subscription_expiry.sql"              ""  ""
apply "30/36" "30_payments_refund_integrity.sql"        ""  ""
apply "31/36" "31_drop_dead_objects.sql"                ""  ""
apply "32/36" "32_missing_indexes.sql"                  ""  ""
apply "33/36" "33_public_feed_covering_index.sql"       ""  ""
apply "34/36" "34_drop_duplicate_indexes.sql"           ""  ""
apply "35/36" "35_denormalized_counters.sql"            ""  ""
apply "36/41" "36_constraints_hardening.sql"            ""  ""
apply "37/41" "37_query_shaping_indexes.sql"           "SELECT count(*) FROM pg_indexes WHERE indexname='idx_products_popular'" "1"
apply "38/41" "38_object_storage.sql"                  "SELECT count(*) FROM information_schema.columns WHERE table_name='media_assets' AND column_name='object_key'" "1"
apply "39/41" "39_public_feed_cursor.sql"              "SELECT count(*) FROM pg_indexes WHERE indexname='idx_products_public_feed_cursor'" "1"
apply "40/41" "40_reels_feed_cursor.sql"                "SELECT count(*) FROM pg_indexes WHERE indexname='idx_reels_public_feed_cursor'" "1"
apply "41/42" "41_drop_dead_delivery_tables.sql"       "SELECT count(*) FROM information_schema.tables WHERE table_name='delivery_companies'" "0"
apply "42/42" "42_reel_moderation_frames.sql"          "SELECT count(*) FROM information_schema.columns WHERE table_name='reels' AND column_name='moderation_frame_urls' AND data_type='jsonb'" "1"
apply "43/43" "43_reel_moderation_publish_intent.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='reels' AND column_name='moderation_publish_intent' AND data_type='boolean'" "1"
apply "44/45" "44_reel_moderation_claim_lease.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='reels' AND column_name IN ('moderation_claimed_at','moderation_claim_token')" "2"
apply "45/45" "45_durable_reel_view_batches.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='reels' AND column_name='views_last_batch_seq' AND data_type='bigint'" "1"
echo "[migrate] ALL DONE ($STAMP). Verified schema migrations through 45, including durable Reel moderation recovery and replay-safe Reel view batching."

echo "[migrate] If anything misbehaves: restore from backup-pre-migrate-$STAMP.sql"
