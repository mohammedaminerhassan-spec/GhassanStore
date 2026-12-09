#!/bin/sh
set -e
# Production migration runner.
#
# Local-looking database URLs are refused by default so the production chain
# can never be pointed at a developer database by accident.
#
# The single-VM Oracle Cloud Always Free deployment is the one legitimate
# exception: there, Postgres runs in the same Compose project and
# DATABASE_URL looks like postgresql://ghassan:***@db:5432/ghassanstore.
# Pass --allow-local for that case only, from the production VM. The simplest
# way to reach a loopback-published database without installing psql on the
# host is:
#   docker run --rm --network host --env-file .env \
#     -v "$PWD/database:/migrations" postgres:15.7-alpine \
#     sh /migrations/migrate-prod.sh --allow-local
# with DATABASE_URL pointing at 127.0.0.1:5432 (the db service publishes it
# on loopback only).
#
# Migration backups can contain production PII; make new files owner-only.
umask 077
DO_BACKUP=1
ALLOW_LOCAL=0
BASELINE=0
for arg in "$@"; do
  case "$arg" in
    --no-backup) DO_BACKUP=0 ;;
    --allow-local) ALLOW_LOCAL=1 ;;
    --baseline)
      # Marks every file as already applied WITHOUT running it. Only for a
      # database that is already at the end of the chain (e.g. right after
      # upgrading to this ledger-aware runner): running it on a fresh or
      # half-migrated database would skip real migrations.
      BASELINE=1 ;;
    -h|--help)
      echo "Usage: DATABASE_URL=postgresql://... $0 [--no-backup] [--allow-local] [--baseline]"
      exit 0 ;;
    *) echo "Unknown arg: $arg" >&2; exit 2 ;;
  esac
done
if [ -z "$DATABASE_URL" ]; then
  echo "[migrate] FATAL: DATABASE_URL is not set — refusing to run." >&2
  exit 1
fi
if [ "$ALLOW_LOCAL" = "1" ]; then
  echo "[migrate] --allow-local: accepting a same-host database URL (Oracle single-VM layout)."
else
  case "$DATABASE_URL" in
    *@db:5432/*|*@localhost*|*@127.0.0.1*)
      _db_shape=$(printf '%s' "$DATABASE_URL" | sed -e 's#://[^@]*@#://***@#' -e 's#?.*$##')
      echo "[migrate] FATAL: DATABASE_URL looks like a LOCAL database (${_db_shape})." >&2
      echo "[migrate] This script is for PROD (Neon/Oracle). Use docker-compose volumes for local." >&2
      echo "[migrate] For the single-VM Oracle deployment pass --allow-local." >&2
      exit 1 ;;
  esac
fi
command -v psql >/dev/null 2>&1 || { echo "[migrate] FATAL: psql not found on PATH." >&2; exit 1; }
SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
STAMP=$(date -u +%Y%m%dT%H%M%SZ)
if [ "$DO_BACKUP" = "1" ]; then
  command -v pg_dump >/dev/null 2>&1 || { echo "[migrate] FATAL: pg_dump not found (needed for pre-migration backup)." >&2; exit 1; }
  BACKUP_FILE="$SCRIPT_DIR/backup-pre-migrate-$STAMP.sql"
  echo "[migrate] 0/49 backup → $BACKUP_FILE"
  # A large dump must not be cancelled by the server's 30s statement timeout.
  PGOPTIONS="${PGOPTIONS:-} -c statement_timeout=0" pg_dump "$DATABASE_URL" -F p -f "$BACKUP_FILE"
  echo "[migrate] backup OK ($(wc -c < "$BACKUP_FILE" 2>/dev/null || echo ?) bytes)"
else
  echo "[migrate] 0/49 backup SKIPPED (--no-backup)"
fi
# Filename-based ledger: every file is applied once, no matter how many times
# the runner is invoked. Before this, each run re-executed the whole chain
# (schema.sql to 46), rebuilding indexes that later migrations drop and
# repeating full-table backfills on a live database.
#
# Two safety checks keep the ledger from suppressing real migrations:
#   * --baseline is refused unless the database is demonstrably at the end of
#     the chain (end-of-chain markers below).
#   * an already-migrated database without a usable ledger is refused instead
#     of silently replaying every migration (or, worse, being baselined).
at_end_of_chain=$(psql "$DATABASE_URL" -tAX -c \
  "SELECT CASE WHEN to_regclass('public.merchants') IS NOT NULL
               AND to_regclass('public.reels') IS NOT NULL
               AND EXISTS (SELECT 1 FROM information_schema.columns
                            WHERE table_schema='public' AND table_name='reels'
                              AND column_name='views_last_batch_seq')
               AND EXISTS (SELECT 1 FROM information_schema.columns
                            WHERE table_schema='public' AND table_name='merchants'
                              AND column_name='account_type')
               AND EXISTS (SELECT 1 FROM pg_indexes WHERE indexname='idx_messages_unread')
               AND EXISTS (SELECT 1 FROM pg_indexes WHERE indexname='idx_products_merchant')
               AND EXISTS (SELECT 1 FROM information_schema.columns
                            WHERE table_schema='public' AND table_name='products'
                              AND column_name='moderation_claimed_at')
               AND NOT EXISTS (SELECT 1 FROM information_schema.columns
                            WHERE table_schema='public' AND table_name='products'
                              AND column_name='rating' AND column_default LIKE '%4.8%')
               AND EXISTS (SELECT 1 FROM information_schema.columns
                            WHERE table_schema='public' AND table_name='products'
                              AND column_name='moderation_claim_token')
          THEN 't' ELSE 'f' END")
if [ "$BASELINE" = "1" ] && [ "$at_end_of_chain" != "t" ]; then
  echo "[migrate] FATAL: --baseline refused: this database does not look like it is at the end of the chain" >&2
  echo "[migrate] (missing reels.views_last_batch_seq or idx_messages_unread). Run without --baseline." >&2
  exit 1
fi
ledger_usable=0
if [ "$(psql "$DATABASE_URL" -tAX -c "SELECT to_regclass('public.migration_ledger') IS NOT NULL")" = "t" ] \
   && [ "$(psql "$DATABASE_URL" -tAX -c "SELECT count(*) FROM migration_ledger")" != "0" ]; then
  ledger_usable=1
fi
if [ "$at_end_of_chain" = "t" ] && [ "$ledger_usable" = "0" ] && [ "$BASELINE" != "1" ]; then
  echo "[migrate] FATAL: the schema is already migrated but migration_ledger is missing or empty." >&2
  echo "[migrate] Verify the database is at the end of the chain, then run once with --baseline;" >&2
  echo "[migrate] without that, this run would replay every migration (backfills included)." >&2
  exit 1
fi
psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -q -c \
  "CREATE TABLE IF NOT EXISTS migration_ledger (filename text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT NOW())"
is_applied() {
  psql "$DATABASE_URL" -tAX -c "SELECT 1 FROM migration_ledger WHERE filename = '$1'" | grep -q 1
}
record_applied() {
  psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -q -c \
    "INSERT INTO migration_ledger(filename) VALUES ('$1') ON CONFLICT DO NOTHING"
}
# NOTE (P1-11 residual): files containing CREATE INDEX CONCURRENTLY cannot
# run inside a transaction, so those still apply in autocommit and the
# ledger row lands after the file + verify. Every file now has a verify
# query, and a kill mid-file leaves a re-runnable state (all migrations are
# idempotent); fully atomic ledger+DDL needs per-file transaction splits.
apply() {
  label="$1"; file="$2"; verify_sql="$3"; expected="$4"
  if is_applied "$file"; then
    echo "[migrate] $label $file (already applied, skipped)"
    return
  fi
  if [ "$BASELINE" = "1" ]; then
    record_applied "$file"
    echo "[migrate] $label $file (baselined without running)"
    return
  fi
  echo "[migrate] $label $file"
  PGOPTIONS="${PGOPTIONS:-} -c statement_timeout=0 -c idle_in_transaction_session_timeout=0" \
    psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -q -f "$SCRIPT_DIR/$file"
  if [ -n "$verify_sql" ]; then
    got=$(psql "$DATABASE_URL" -tAX -c "$verify_sql")
    if [ "$got" != "$expected" ]; then
      echo "[migrate] FATAL: verify failed for $file: expected '$expected', got '$got'." >&2
      exit 1
    fi
    echo "[migrate] verify OK ($file → $got)"
  fi
  record_applied "$file"
}
apply "schema" "schema.sql" "SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name IN ('merchants','schema_migrations')" "2"
apply "02/45" "02_hardening.sql"      "SELECT count(*) FROM pg_indexes WHERE indexname='ux_conversations_pair'" "1"
apply "03/45" "03_audit_hardening.sql" "SELECT count(*) FROM information_schema.tables WHERE table_name='refresh_tokens'" "1"
apply "04/45" "04_repair.sql"         "SELECT count(*) FROM pg_indexes WHERE indexname='ux_one_active_subscription_per_user'" "1"
apply "05/45" "05_orders.sql"         "SELECT count(*) FROM information_schema.tables WHERE table_name='orders'" "1"
apply "06/45" "06_cleanup.sql"        "SELECT count(*) FROM information_schema.tables WHERE table_name='push_devices'" "0"
apply "07/45" "07_media_quota.sql"    "SELECT count(*) FROM information_schema.tables WHERE table_name='user_upload_bytes'" "1"
apply "08/45" "08_money_type.sql"    "SELECT count(*) FROM information_schema.columns WHERE table_name='orders' AND column_name='total_price' AND data_type='numeric'" "1"
apply "09/45" "09_comment_images.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='comments' AND column_name='image_url'" "1"
apply "10/45" "10_architecture_fixes.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_merchants_active_created'" "1"
apply "11/45" "11_analytics_dashboard.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_analytics_events_time'" "1"
apply "12/45" "12_backend_p0_indexes.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_push_tokens_last_seen'" "1"
apply "13/45" "13_refresh_family.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='refresh_tokens' AND column_name='family_id'" "1"
apply "14/45" "14_fts_backfill.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_products_title_trgm'" "1"
apply "15/45" "15_reels_feed.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_reels_feed_cover'" "1"
apply "16/45" "16_denormalized_counters.sql" "SELECT count(*) FROM pg_trigger WHERE tgname='trg_sync_reel_comments_count'" "1"
apply "17/45" "17_chat_order_payment_hardening.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_orders_merchant_cursor'" "1"
apply "18/45" "18_media_assets.sql" "SELECT count(*) FROM information_schema.tables WHERE table_name='media_assets'" "1"
apply "19/45" "19_refresh_reuse_family.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='refresh_token_reuse' AND column_name='family_id'" "1"
apply "20/45" "20_merchants_phone_unique.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='ux_merchants_phone_ci'" "1"
apply "21/45" "21_performance_and_correctness.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_products_likes_rank'" "1"
apply "22/45" "22_p1_fixes.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='calls' AND column_name='ring_expires_at'" "1"
apply "23/45" "23_p1_product_moderation.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='products' AND column_name='moderation_status'" "1"
apply "24/45" "24_conversation_seq_backfill.sql"        "SELECT count(*) FROM pg_indexes WHERE indexname='ux_messages_conv_seq_unique'" "1"
apply "25/45" "25_notifications_jsonb_safety.sql"       "SELECT count(*) FROM information_schema.tables WHERE table_name='notifications_metadata_json_quarantine'" "1"
apply "26/45" "26_maintenance_jobs.sql"                 "SELECT count(*) FROM information_schema.tables WHERE table_name='maintenance_jobs'" "1"
apply "27/45" "27_messages_idempotency_scope.sql"       "SELECT count(*) FROM pg_indexes WHERE indexname='ux_messages_conversation_idempotency'" "1"
apply "28/45" "28_messages_idempotency_drop_global.sql"   "SELECT count(*) FROM pg_indexes WHERE indexname='ux_messages_idempotency'" "0"
apply "29/45" "29_subscription_expiry.sql"              "SELECT count(*) FROM pg_indexes WHERE indexname='idx_merchants_has_subscription'" "1"
apply "30/45" "30_payments_refund_integrity.sql"        "SELECT count(*) FROM pg_constraint WHERE conname='chk_payments_status'" "1"
apply "31/45" "31_drop_dead_objects.sql"                "SELECT count(*) FROM information_schema.tables WHERE table_name='ai_cache'" "0"
apply "32/45" "32_missing_indexes.sql"                  "SELECT count(*) FROM pg_indexes WHERE indexname='idx_refresh_family'" "1"
apply "33/45" "33_public_feed_covering_index.sql"       "SELECT count(*) FROM pg_indexes WHERE indexname='idx_products_public_cursor'" "1"
apply "34/45" "34_drop_duplicate_indexes.sql"           "SELECT count(*) FROM pg_indexes WHERE indexname='idx_merchants_email'" "0"
apply "35/45" "35_denormalized_counters.sql"            "SELECT count(*) FROM information_schema.columns WHERE table_name='merchants' AND column_name='products_count'" "1"
apply "36/45" "36_constraints_hardening.sql"            "SELECT count(*) FROM pg_constraint WHERE conname='chk_products_moderation_status'" "1"
apply "37/45" "37_query_shaping_indexes.sql"           "SELECT count(*) FROM pg_indexes WHERE indexname='idx_products_popular'" "1"
apply "38/45" "38_object_storage.sql"                  "SELECT count(*) FROM information_schema.columns WHERE table_name='media_assets' AND column_name='object_key'" "1"
apply "39/45" "39_public_feed_cursor.sql"              "SELECT count(*) FROM pg_indexes WHERE indexname='idx_products_public_feed_cursor'" "1"
apply "40/45" "40_reels_feed_cursor.sql"                "SELECT count(*) FROM pg_indexes WHERE indexname='idx_reels_public_feed_cursor'" "1"
apply "41/45" "41_drop_dead_delivery_tables.sql"       "SELECT count(*) FROM information_schema.tables WHERE table_name='delivery_companies'" "0"
apply "42/45" "42_reel_moderation_frames.sql"          "SELECT count(*) FROM information_schema.columns WHERE table_name='reels' AND column_name='moderation_frame_urls' AND data_type='jsonb'" "1"
apply "43/45" "43_reel_moderation_publish_intent.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='reels' AND column_name='moderation_publish_intent' AND data_type='boolean'" "1"
apply "44/45" "44_reel_moderation_claim_lease.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='reels' AND column_name IN ('moderation_claimed_at','moderation_claim_token')" "2"
apply "45/46" "45_durable_reel_view_batches.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='reels' AND column_name='views_last_batch_seq' AND data_type='bigint'" "1"
apply "46/46" "46_product_images_and_seq_hardening.sql" "SELECT count(*) FROM pg_trigger WHERE tgname='trg_products_images_json_sync'" "1"
apply "47/50" "47_index_and_integrity_safety.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_payments_subscription'" "1"
apply "48/50" "48_fts_and_unread_index.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_messages_unread'" "1"
apply "49/50" "49_professional_mode.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='merchants' AND column_name='account_type'" "1"
apply "50/50" "50_final_index_cleanup.sql" "SELECT count(*) FROM pg_indexes WHERE indexname='idx_products_merchant'" "1"
apply "51/51" "51_product_moderation_claim_lease.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='products' AND column_name='moderation_claimed_at' AND data_type='timestamp with time zone'" "1"
apply "52/52" "52_rating_default_zero.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='products' AND column_name='rating' AND column_default LIKE '%4.8%'" "0"
apply "53/53" "53_audit_hardening.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='products' AND column_name='moderation_claim_token'" "1"
echo "[migrate] ALL DONE ($STAMP). Verified schema migrations through 53, including professional-mode account separation, final index cleanup, the product moderation claim lease, the rating default fix and the audit hardening migration."


echo "[migrate] If anything misbehaves: restore from backup-pre-migrate-$STAMP.sql"
