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
  echo "[migrate] FATAL: DATABASE_URL is not set â€” refusing to run." >&2
  exit 1
fi
# F-21: never run migrations (CREATE INDEX CONCURRENTLY, pg_dump backup) through
# a transaction pooler â€” concurrent builds and dumps need a direct/session
# connection. Neon pooler hosts contain "-pooler."; refuse and point at the
# direct endpoint (same host without "-pooler").
case "$DATABASE_URL" in
  *-pooler.*|*"pgbouncer"*)
    echo "[migrate] FATAL: DATABASE_URL looks like a Neon TRANSACTION POOLER endpoint (-pooler.)." >&2
    echo "[migrate] Migrations and pg_dump require the DIRECT endpoint â€” remove '-pooler' from the host and retry." >&2
    exit 1 ;;
esac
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
# Backups default OUTSIDE the repo tree (E-17): a dump in the working tree
# is one `git add` away from committing full production PII. Override with
# BACKUP_DIR=/some/where/else.
BACKUP_DIR="${BACKUP_DIR:-/var/backups/ghassanstore}"
mkdir -p "$BACKUP_DIR" || { echo "[migrate] FATAL: cannot create BACKUP_DIR $BACKUP_DIR" >&2; exit 1; }
# Total apply() steps below: schema.sql + 02..61 (60 files) + 62..64 = 64.
# Keep in sync when registering a migration (F-27: labels are generated from
# STEP/TOTAL_FILES in apply(), never hardcoded per-file denominators).
TOTAL_FILES=64
# E-05: single-runner lock. Two concurrent runners both pass is_applied and
# interleave DDL. Prefer flock(1) on a lockfile in BACKUP_DIR; where flock is
# unavailable (minimal images), fall back to a DB lock row taken over only
# after 2h (a crashed runner must not wedge deploys forever; clear the row
# manually in migration_run_lock if a takeover is ever needed sooner).
MIGRATE_LOCK_HELD_DB=0
release_migrate_lock() {
  if [ "$MIGRATE_LOCK_HELD_DB" = "1" ]; then
    PGOPTIONS="${PGOPTIONS:-} -c lock_timeout=5000" psql -X "$DATABASE_URL" -q -c \
      "DELETE FROM migration_run_lock WHERE id=1 AND holder='migrate-prod-$$-$STAMP'" >/dev/null 2>&1 || true
  fi
}
trap release_migrate_lock EXIT INT TERM
if command -v flock >/dev/null 2>&1; then
  exec 9>"$BACKUP_DIR/.migrate.lock"
  if ! flock -n 9; then
    echo "[migrate] FATAL: another migrate-prod.sh run holds $BACKUP_DIR/.migrate.lock - refusing to run concurrently." >&2
    exit 1
  fi
  echo "[migrate] migration lock acquired (flock)"
else
  echo "[migrate] flock not found - falling back to DB lock row in migration_run_lock"
  psql -X "$DATABASE_URL" -v ON_ERROR_STOP=1 -q -c \
    "CREATE TABLE IF NOT EXISTS migration_run_lock (id integer PRIMARY KEY, locked_at timestamptz NOT NULL DEFAULT NOW(), holder text NOT NULL DEFAULT '')" \
    || { echo "[migrate] FATAL: cannot create migration_run_lock (is DATABASE_URL reachable?)." >&2; exit 1; }
  _lock_got=$(PGOPTIONS="${PGOPTIONS:-} -c lock_timeout=5000" psql -X "$DATABASE_URL" -tAX -c \
    "INSERT INTO migration_run_lock(id,locked_at,holder) VALUES(1,NOW(),'migrate-prod-$$-$STAMP')
     ON CONFLICT(id) DO UPDATE SET locked_at=NOW(),holder=EXCLUDED.holder
       WHERE migration_run_lock.locked_at < NOW() - INTERVAL '2 hours'
     RETURNING id" 2>/dev/null || true)
  if [ "$_lock_got" != "1" ]; then
    echo "[migrate] FATAL: another migration appears to be running (migration_run_lock held <2h). Refusing concurrent run." >&2
    exit 1
  fi
  MIGRATE_LOCK_HELD_DB=1
  echo "[migrate] migration lock acquired (DB lock row)"
fi
# E-05: bound DDL lock waits. A migration DDL queued for ACCESS EXCLUSIVE
# otherwise blocks behind long app transactions AND (lock-queue fairness)
# blocks new reads behind itself. 5s fail-fast + rerun (every file is
# idempotent) beats an indefinite stall. The apply() step below also sets
# this explicitly; exporting here covers the short ledger psql calls too.
export PGOPTIONS="${PGOPTIONS:-} -c lock_timeout=5000"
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
at_end_of_chain=$(psql -X "$DATABASE_URL" -tAX -c \
  "SELECT CASE WHEN to_regclass('public.merchants') IS NOT NULL
               AND to_regclass('public.reels') IS NOT NULL
               AND EXISTS (SELECT 1 FROM information_schema.columns
                            WHERE table_schema='public' AND table_name='reels'
                              AND column_name='views_last_batch_seq')
               AND EXISTS (SELECT 1 FROM information_schema.columns
                            WHERE table_schema='public' AND table_name='merchants'
                              AND column_name='account_type')
               AND EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                            WHERE c.relname = 'idx_messages_unread' AND i.indisvalid)
               AND EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                            WHERE c.relname = 'idx_products_merchant_owner_cursor' AND i.indisvalid)
               AND NOT EXISTS (SELECT 1 FROM pg_class c
                                WHERE c.relname = 'idx_products_merchant')
               AND EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                            WHERE c.relname = 'idx_notifications_user_created_id' AND i.indisvalid)
               AND NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_payments_amount')
               AND EXISTS (SELECT 1 FROM information_schema.columns
                            WHERE table_schema='public' AND table_name='comments'
                              AND column_name='moderation_status')
               AND NOT EXISTS (SELECT 1 FROM pg_class WHERE relname IN ('idx_products_location','idx_products_price'))
               AND EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid
                            WHERE c.relname = 'idx_products_category_feed_cursor' AND i.indisvalid)
               AND EXISTS (SELECT 1 FROM information_schema.columns
                            WHERE table_schema='public' AND table_name='products'
                              AND column_name='moderation_claimed_at')
               AND NOT EXISTS (SELECT 1 FROM information_schema.columns
                            WHERE table_schema='public' AND table_name='products'
                              AND column_name='rating' AND column_default LIKE '%4.8%')
               AND EXISTS (SELECT 1 FROM information_schema.columns
                            WHERE table_schema='public' AND table_name='products'
                              AND column_name='moderation_claim_token')
               AND (SELECT count(*) FROM information_schema.columns
                     WHERE table_schema='public' AND table_name='merchants'
                       AND column_name IN ('store_response_time','store_payment_info')) = 2
               AND (SELECT count(*) FROM pg_trigger WHERE tgname IN ('trg_sync_product_merchant_phone','trg_sync_reel_comment_merchant')) = 2
               AND NOT EXISTS (SELECT 1 FROM pg_class WHERE relname IN ('idx_products_likes_feed','idx_products_popular','idx_products_likes_rank'))
               AND NOT EXISTS (SELECT 1 FROM information_schema.columns
                                WHERE table_schema='public' AND table_name='conversations'
                                  AND column_name IN ('is_online','other_user_name','other_user_avatar'))
          THEN 't' ELSE 'f' END")
if [ "$BASELINE" = "1" ] && [ "$at_end_of_chain" != "t" ]; then
  echo "[migrate] FATAL: --baseline refused: this database does not look like it is at the end of the chain" >&2
  echo "[migrate] (missing end-of-chain markers: views_last_batch_seq / claim cols / store-info cols / sync triggers). Run without --baseline." >&2
  exit 1
fi
# F-03: migration_ledger (filename) is the SINGLE authoritative ledger for all
# runner decisions (is_applied/record_applied below). The integer table
# schema_migrations, written by SQL files, is legacy input ONLY: before the
# ledger_usable check, backfill migration_ledger from it for every version
# actually recorded there. Versions never recorded by their files (historical
# gaps: 02,03,04,05,07,10,13,16,21,38) simply re-run — every migration is
# idempotent. SQL files keep writing schema_migrations (harmless); nothing in
# this runner reads it after this backfill.
psql -X "$DATABASE_URL" -v ON_ERROR_STOP=1 -q -c \
  "CREATE TABLE IF NOT EXISTS migration_ledger (filename text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT NOW())"
if [ "$(psql -X "$DATABASE_URL" -tAX -c "SELECT to_regclass('public.schema_migrations') IS NOT NULL")" = "t" ]; then
  psql -X "$DATABASE_URL" -v ON_ERROR_STOP=1 -q -c \
    "INSERT INTO migration_ledger(filename) SELECT 'schema.sql' WHERE EXISTS (SELECT 1 FROM schema_migrations) ON CONFLICT (filename) DO NOTHING"
  psql -X "$DATABASE_URL" -v ON_ERROR_STOP=1 -q -c \
    "INSERT INTO migration_ledger(filename) SELECT m.filename FROM (VALUES
       ('02_hardening.sql',2),('03_audit_hardening.sql',3),('04_repair.sql',4),
       ('05_orders.sql',5),('06_cleanup.sql',6),('07_media_quota.sql',7),
       ('08_money_type.sql',8),('09_comment_images.sql',9),('10_architecture_fixes.sql',10),
       ('11_analytics_dashboard.sql',11),('12_backend_p0_indexes.sql',12),('13_refresh_family.sql',13),
       ('14_fts_backfill.sql',14),('15_reels_feed.sql',15),('16_denormalized_counters.sql',16),
       ('17_chat_order_payment_hardening.sql',17),('18_media_assets.sql',18),('19_refresh_reuse_family.sql',19),
       ('20_merchants_phone_unique.sql',20),('21_performance_and_correctness.sql',21),('22_p1_fixes.sql',22),
       ('23_p1_product_moderation.sql',23),('24_conversation_seq_backfill.sql',24),('25_notifications_jsonb_safety.sql',25),
       ('26_maintenance_jobs.sql',26),('27_messages_idempotency_scope.sql',27),('28_messages_idempotency_drop_global.sql',28),
       ('29_subscription_expiry.sql',29),('30_payments_refund_integrity.sql',30),('31_drop_dead_objects.sql',31),
       ('32_missing_indexes.sql',32),('33_public_feed_covering_index.sql',33),('34_drop_duplicate_indexes.sql',34),
       ('35_denormalized_counters.sql',35),('36_constraints_hardening.sql',36),('37_query_shaping_indexes.sql',37),
       ('39_public_feed_cursor.sql',39),('40_reels_feed_cursor.sql',40),('41_drop_dead_delivery_tables.sql',41),
       ('42_reel_moderation_frames.sql',42),('43_reel_moderation_publish_intent.sql',43),('44_reel_moderation_claim_lease.sql',44),
       ('45_durable_reel_view_batches.sql',45),('46_product_images_and_seq_hardening.sql',46),('47_index_and_integrity_safety.sql',47),
       ('48_fts_and_unread_index.sql',48),('49_professional_mode.sql',49),('50_final_index_cleanup.sql',50),
       ('51_product_moderation_claim_lease.sql',51),('52_rating_default_zero.sql',52),('53_audit_hardening.sql',53),
       ('54_perf_indexes_cleanup.sql',54),
       ('55_platform_drop_duplicate_indexes.sql',55),('56_platform_drop_dead_columns.sql',56),
       ('57_platform_drop_likes_indexes.sql',57),('58_catalog_sync_denormalized_merchant_fields.sql',58),
       ('59_chat_drop_conversation_presence_columns.sql',59),('60_identity_add_store_info_fields.sql',60),
       ('61_platform_corrective_cleanup.sql',61),('62_db_integrity_corrective.sql',62),
       ('63_perf_counters_corrective.sql',63),('64_comments_moderation_and_seq_index.sql',64)
     ) AS m(filename, version)
     JOIN schema_migrations s ON s.version = m.version
     ON CONFLICT (filename) DO NOTHING"
  # E-03 protection, reverse direction: 43's once-only backfill guard reads
  # ONLY the legacy integer ledger. Mirror every filename-ledger version
  # back into schema_migrations so a manual `psql -f 43_...` rerun can never
  # take the unguarded branch and overwrite moderation_publish_intent.
  psql -X "$DATABASE_URL" -v ON_ERROR_STOP=1 -q -c \
    "INSERT INTO schema_migrations(version) SELECT CAST(substring(filename FROM '^([0-9]+)') AS integer) FROM migration_ledger WHERE substring(filename FROM '^([0-9]+)') IS NOT NULL ON CONFLICT (version) DO NOTHING"
  echo "[migrate] migration_ledger backfilled from legacy schema_migrations (authoritative ledger = migration_ledger)"
fi
ledger_usable=0
if [ "$(psql -X "$DATABASE_URL" -tAX -c "SELECT to_regclass('public.migration_ledger') IS NOT NULL")" = "t" ] \
   && [ "$(psql -X "$DATABASE_URL" -tAX -c "SELECT count(*) FROM migration_ledger")" != "0" ]; then
  ledger_usable=1
fi
if [ "$at_end_of_chain" = "t" ] && [ "$ledger_usable" = "0" ] && [ "$BASELINE" != "1" ]; then
  echo "[migrate] FATAL: the schema is already migrated but migration_ledger is missing or empty." >&2
  echo "[migrate] Verify the database is at the end of the chain, then run once with --baseline;" >&2
  echo "[migrate] without that, this run would replay every migration (backfills included)." >&2
  exit 1
fi
# Backup runs only after the refusal guards above pass, so a doomed run
# never dumps the whole database first (F-05).
if [ "$DO_BACKUP" = "1" ]; then
  command -v pg_dump >/dev/null 2>&1 || { echo "[migrate] FATAL: pg_dump not found (needed for pre-migration backup)." >&2; exit 1; }
  BACKUP_FILE="$BACKUP_DIR/backup-pre-migrate-$STAMP.sql"
  echo "[migrate] 0/$TOTAL_FILES backup → $BACKUP_FILE"
  # A large dump must not be cancelled by the server's 30s statement timeout.
  PGOPTIONS="${PGOPTIONS:-} -c statement_timeout=0" pg_dump "$DATABASE_URL" -F p -f "$BACKUP_FILE"
  echo "[migrate] backup OK ($(wc -c < "$BACKUP_FILE" 2>/dev/null || echo ?) bytes)"
else
  echo "[migrate] 0/$TOTAL_FILES backup SKIPPED (--no-backup)"
fi
psql -X "$DATABASE_URL" -v ON_ERROR_STOP=1 -q -c \
  "CREATE TABLE IF NOT EXISTS migration_ledger (filename text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT NOW())"
is_applied() {
  psql -X "$DATABASE_URL" -tAX -c "SELECT 1 FROM migration_ledger WHERE filename = '$1'" | grep -q 1
}
record_applied() {
  psql -X "$DATABASE_URL" -v ON_ERROR_STOP=1 -q -c \
    "INSERT INTO migration_ledger(filename) VALUES ('$1') ON CONFLICT DO NOTHING"
}
# F-04: valid-index count SQL. pg_indexes also lists INVALID indexes left by an
# interrupted CREATE INDEX CONCURRENTLY, and an invalid index is silently never
# used by the planner â€” every index verify must require indisvalid. For
# "index must be gone" verifies the same query with expected "0" means
# "no VALID index with that name remains".
idx_valid() {
  printf "SELECT count(*) FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' AND c.relname = '%s' AND i.indisvalid" "$1"
}
STEP=0
# NOTE (P1-11 residual): files containing CREATE INDEX CONCURRENTLY cannot
# run inside a transaction, so those still apply in autocommit and the
# ledger row lands after the file + verify. Every file now has a verify
# query, and a kill mid-file leaves a re-runnable state (all migrations are
# idempotent); fully atomic ledger+DDL needs per-file transaction splits.
apply() {
  STEP=$((STEP + 1)); label="$STEP/$TOTAL_FILES"; file="$2"; verify_sql="$3"; expected="$4"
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
  # lock_timeout=5000 (E-05): if a DDL statement times out waiting for a
  # lock, this psql exits non-zero and the runner stops BEFORE recording
  # the file. Rerun the runner once the blocking transaction clears --
  # every migration file is idempotent, so rerun is the recovery path.
  PGOPTIONS="${PGOPTIONS:-} -c statement_timeout=0 -c idle_in_transaction_session_timeout=0 -c lock_timeout=5000" \
    psql -X "$DATABASE_URL" -v ON_ERROR_STOP=1 -q -f "$SCRIPT_DIR/$file"
  if [ -n "$verify_sql" ]; then
    got=$(psql -X "$DATABASE_URL" -tAX -c "$verify_sql")
    if [ "$got" != "$expected" ]; then
      echo "[migrate] FATAL: verify failed for $file: expected '$expected', got '$got'." >&2
      exit 1
    fi
    echo "[migrate] verify OK ($file â†’ $got)"
  fi
  record_applied "$file"
}
apply "schema" "schema.sql" "SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name IN ('merchants','schema_migrations')" "2"
# F-02: 02 defers ux_conversations_pair when reversed duplicate pairs exist
# (02_hardening.sql catches unique_violation); step 06 dedupes them. Accept
# either the valid index OR still-present duplicate pairs â€” never halt here.
apply "02" "02_hardening.sql" "SELECT CASE WHEN EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' AND c.relname = 'ux_conversations_pair' AND i.indisvalid) THEN 1 WHEN EXISTS (SELECT 1 FROM conversations a JOIN conversations b ON a.id < b.id AND LEAST(a.user1_id, a.user2_id) = LEAST(b.user1_id, b.user2_id) AND GREATEST(a.user1_id, a.user2_id) = GREATEST(b.user1_id, b.user2_id)) THEN 1 ELSE 0 END" "1"
apply "03" "03_audit_hardening.sql" "SELECT count(*) FROM information_schema.tables WHERE table_name='refresh_tokens'" "1"
apply "04" "04_repair.sql"         "$(idx_valid ux_one_active_subscription_per_user)" "1"
apply "05" "05_orders.sql"         "SELECT count(*) FROM information_schema.tables WHERE table_name='orders'" "1"
apply "06" "06_cleanup.sql"        "SELECT count(*) FROM information_schema.tables WHERE table_name='push_devices'" "0"
apply "07" "07_media_quota.sql"    "SELECT count(*) FROM information_schema.tables WHERE table_name='user_upload_bytes'" "1"
apply "08" "08_money_type.sql"    "SELECT count(*) FROM information_schema.columns WHERE table_name='orders' AND column_name='total_price' AND data_type='numeric'" "1"
apply "09" "09_comment_images.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='comments' AND column_name='image_url'" "1"
apply "10" "10_architecture_fixes.sql" "$(idx_valid idx_merchants_active_created)" "1"
apply "11" "11_analytics_dashboard.sql" "$(idx_valid idx_analytics_events_time)" "1"
apply "12" "12_backend_p0_indexes.sql" "$(idx_valid idx_push_tokens_last_seen)" "1"
apply "13" "13_refresh_family.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='refresh_tokens' AND column_name='family_id'" "1"
apply "14" "14_fts_backfill.sql" "$(idx_valid idx_products_title_trgm)" "1"
apply "15" "15_reels_feed.sql" "$(idx_valid idx_reels_feed_cover)" "1"
apply "16" "16_denormalized_counters.sql" "SELECT count(*) FROM pg_trigger WHERE tgname='trg_sync_reel_comments_count'" "1"
apply "17" "17_chat_order_payment_hardening.sql" "$(idx_valid idx_orders_merchant_cursor)" "1"
apply "18" "18_media_assets.sql" "SELECT count(*) FROM information_schema.tables WHERE table_name='media_assets'" "1"
apply "19" "19_refresh_reuse_family.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='refresh_token_reuse' AND column_name='family_id'" "1"
apply "20" "20_merchants_phone_unique.sql" "$(idx_valid ux_merchants_phone_ci)" "1"
apply "21" "21_performance_and_correctness.sql" "$(idx_valid idx_products_likes_rank)" "1"
apply "22" "22_p1_fixes.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='calls' AND column_name='ring_expires_at'" "1"
apply "23" "23_p1_product_moderation.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='products' AND column_name='moderation_status'" "1"
apply "24" "24_conversation_seq_backfill.sql"        "$(idx_valid ux_messages_conv_seq_unique)" "1"
apply "25" "25_notifications_jsonb_safety.sql"       "SELECT count(*) FROM information_schema.tables WHERE table_name='notifications_metadata_json_quarantine'" "1"
apply "26" "26_maintenance_jobs.sql"                 "SELECT count(*) FROM information_schema.tables WHERE table_name='maintenance_jobs'" "1"
apply "27" "27_messages_idempotency_scope.sql"       "$(idx_valid ux_messages_conversation_idempotency)" "1"
apply "28" "28_messages_idempotency_drop_global.sql"   "$(idx_valid ux_messages_idempotency)" "0"
apply "29" "29_subscription_expiry.sql"              "$(idx_valid idx_merchants_has_subscription)" "1"
apply "30" "30_payments_refund_integrity.sql"        "SELECT count(*) FROM pg_constraint WHERE conname='chk_payments_status'" "1"
apply "31" "31_drop_dead_objects.sql"                "SELECT count(*) FROM information_schema.tables WHERE table_name='ai_cache'" "0"
apply "32" "32_missing_indexes.sql"                  "$(idx_valid idx_refresh_family)" "1"
apply "33" "33_public_feed_covering_index.sql"       "$(idx_valid idx_products_public_cursor)" "1"
apply "34" "34_drop_duplicate_indexes.sql"           "$(idx_valid idx_merchants_email)" "0"
apply "35" "35_denormalized_counters.sql"            "SELECT count(*) FROM information_schema.columns WHERE table_name='merchants' AND column_name='products_count'" "1"
apply "36" "36_constraints_hardening.sql"            "SELECT count(*) FROM pg_constraint WHERE conname='chk_products_moderation_status'" "1"
apply "37" "37_query_shaping_indexes.sql"           "$(idx_valid idx_products_popular)" "1"
apply "38" "38_object_storage.sql"                  "SELECT count(*) FROM information_schema.columns WHERE table_name='media_assets' AND column_name='object_key'" "1"
apply "39" "39_public_feed_cursor.sql"              "$(idx_valid idx_products_public_feed_cursor)" "1"
apply "40" "40_reels_feed_cursor.sql"                "$(idx_valid idx_reels_public_feed_cursor)" "1"
apply "41" "41_drop_dead_delivery_tables.sql"       "SELECT count(*) FROM information_schema.tables WHERE table_name='delivery_companies'" "0"
apply "42" "42_reel_moderation_frames.sql"          "SELECT count(*) FROM information_schema.columns WHERE table_name='reels' AND column_name='moderation_frame_urls' AND data_type='jsonb'" "1"
apply "43" "43_reel_moderation_publish_intent.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='reels' AND column_name='moderation_publish_intent' AND data_type='boolean'" "1"
apply "44" "44_reel_moderation_claim_lease.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='reels' AND column_name IN ('moderation_claimed_at','moderation_claim_token')" "2"
apply "45" "45_durable_reel_view_batches.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='reels' AND column_name='views_last_batch_seq' AND data_type='bigint'" "1"
apply "46" "46_product_images_and_seq_hardening.sql" "SELECT count(*) FROM pg_trigger WHERE tgname='trg_products_images_json_sync'" "1"
apply "47" "47_index_and_integrity_safety.sql" "SELECT CASE WHEN EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid WHERE i.indisvalid AND i.indisunique AND (c.relname='payments_paypal_order_id_ux' OR c.relname='payments_paypal_order_id_key')) AND EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid WHERE i.indisvalid AND i.indisunique AND (c.relname='payments_paypal_event_id_ux' OR c.relname='payments_paypal_event_id_key' OR c.relname='ux_payments_paypal_event')) THEN 1 ELSE 0 END" "1"
apply "48" "48_fts_and_unread_index.sql" "$(idx_valid idx_messages_unread)" "1"
apply "49" "49_professional_mode.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='merchants' AND column_name='account_type'" "1"
apply "50" "50_final_index_cleanup.sql" "$(idx_valid idx_products_merchant)" "1"
apply "51" "51_product_moderation_claim_lease.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='products' AND column_name='moderation_claimed_at' AND data_type='timestamp with time zone'" "1"
apply "52" "52_rating_default_zero.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='products' AND column_name='rating' AND column_default LIKE '%4.8%'" "0"
apply "53" "53_audit_hardening.sql" "SELECT CASE WHEN EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='products' AND column_name='moderation_claim_token') AND EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid WHERE c.relname='ux_refresh_tokens_token_hash' AND i.indisvalid) AND EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid WHERE c.relname='ux_subscriptions_one_pending' AND i.indisvalid) THEN 1 ELSE 0 END" "1"
apply "54" "54_perf_indexes_cleanup.sql" "SELECT CASE WHEN EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid WHERE c.relname='idx_products_category_feed_cursor' AND i.indisvalid) AND EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid WHERE c.relname='idx_conversations_user1_cursor' AND i.indisvalid) AND EXISTS (SELECT 1 FROM pg_class c JOIN pg_index i ON i.indexrelid = c.oid WHERE c.relname='idx_conversations_user2_cursor' AND i.indisvalid) THEN 1 ELSE 0 END" "1"
apply "55" "55_platform_drop_duplicate_indexes.sql" "$(idx_valid idx_products_likes_feed)" "0"
apply "56" "56_platform_drop_dead_columns.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='refresh_tokens' AND column_name IN ('used_at','replaced_by')" "0"
apply "57" "57_platform_drop_likes_indexes.sql" "$(idx_valid idx_products_popular)" "0"
apply "58" "58_catalog_sync_denormalized_merchant_fields.sql" "SELECT count(*) FROM pg_trigger WHERE tgname IN ('trg_sync_product_merchant_phone','trg_sync_reel_comment_merchant')" "2"
apply "59" "59_chat_drop_conversation_presence_columns.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='conversations' AND column_name IN ('is_online','other_user_name','other_user_avatar')" "0"
apply "60" "60_identity_add_store_info_fields.sql" "SELECT count(*) FROM information_schema.columns WHERE table_name='merchants' AND column_name IN ('store_response_time','store_payment_info')" "2"
apply "61" "61_platform_corrective_cleanup.sql" "$(idx_valid idx_products_location)" "0"
apply "62" "62_db_integrity_corrective.sql" "SELECT count(*) FROM schema_migrations WHERE version=62" "1"
apply "63" "63_perf_counters_corrective.sql" "SELECT count(*) FROM schema_migrations WHERE version=63" "1"
apply "64" "64_comments_moderation_and_seq_index.sql" "SELECT CASE WHEN EXISTS (SELECT 1 FROM information_schema.columns WHERE table_name='comments' AND column_name='moderation_status') OR EXISTS (SELECT 1 FROM schema_migrations WHERE version=64) THEN 1 ELSE 0 END" "1"
echo "[migrate] ALL DONE ($STAMP). Verified schema migrations through 64, including professional-mode account separation, final index cleanup, the product moderation claim lease, the rating default fix, the audit hardening migration, the perf index cleanup, duplicate-index drops (55), dead-column drops (56), likes-index drops (57), denormalized-sync triggers (58), conversation presence-column drops (59), merchant store-info fields (60), corrective cleanup (61), DB integrity corrective (62), perf/counters corrective (63) and comments moderation/seq index (64)."


echo "[migrate] If anything misbehaves: restore from $BACKUP_DIR/backup-pre-migrate-$STAMP.sql"
