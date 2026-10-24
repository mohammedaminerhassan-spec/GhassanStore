#!/usr/bin/env bash
set -Eeuo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
IMAGE="${1:-ghassanstore-backend:ci}"
ENV_FILE="${ROOT}/.env.test.example"
LOCAL_ENV_FILE="${ROOT}/.env.test.local"
OUT_DIR="${BENCH_ARTIFACT_DIR:-${GITHUB_WORKSPACE:-${ROOT}/..}}"
NETWORK="ghassan-ci-net-$$"
PG="ghassan-ci-postgres-$$"
REDIS="ghassan-ci-redis-$$"
APP="ghassan-ci-backend-$$"
DB_PORT="${BENCH_DB_PORT:-15432}"
APP_PORT="${BENCH_HTTP_PORT:-18080}"
STATS_PID=""

mkdir -p "$OUT_DIR"
cleanup() {
  set +e
  if [[ -n "$STATS_PID" ]]; then
    kill "$STATS_PID" 2>/dev/null || true
    wait "$STATS_PID" 2>/dev/null || true
  fi
  docker logs "$APP" > "${OUT_DIR}/backend-runtime-container.log" 2>&1
  docker rm -f "$APP" "$REDIS" "$PG" >/dev/null 2>&1
  docker network rm "$NETWORK" >/dev/null 2>&1
}
trap cleanup EXIT

command -v docker >/dev/null || { echo "docker is required" >&2; exit 2; }
command -v curl >/dev/null || { echo "curl is required" >&2; exit 2; }
[[ -f "$ENV_FILE" ]] || { echo "test-only env file missing: $ENV_FILE" >&2; exit 2; }
docker image inspect "$IMAGE" >/dev/null 2>&1 || {
  echo "backend image does not exist: $IMAGE" >&2
  exit 2
}

# A disposable PostgreSQL instance is created empty. Apply schema/migrations
# explicitly after pg_isready: the official image starts a temporary server while
# executing /docker-entrypoint-initdb.d, so a healthcheck can pass before those
# scripts finish. Applying migrations ourselves makes the ordering deterministic.

docker network create "$NETWORK" >/dev/null
docker run -d \
  --name "$PG" --network "$NETWORK" --network-alias ci-postgres \
  -p "127.0.0.1:${DB_PORT}:5432" \
  -e POSTGRES_DB=ghassanstore -e POSTGRES_USER=ghassan -e POSTGRES_PASSWORD=postgres \
  --health-cmd "pg_isready -U ghassan -d ghassanstore" \
  --health-interval 5s --health-timeout 4s --health-retries 60 \
  --shm-size 256m \
  postgres:15.7-alpine >/dev/null

docker run -d \
  --name "$REDIS" --network "$NETWORK" --network-alias ci-redis \
  --health-cmd "redis-cli ping" \
  --health-interval 2s --health-timeout 2s --health-retries 20 \
  redis:7.2-alpine redis-server --appendonly yes --appendfsync everysec >/dev/null

wait_healthy() {
  local name="$1" max_seconds="$2" i status
  for ((i=0; i<max_seconds; i++)); do
    status="$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$name" 2>/dev/null || true)"
    if [[ "$status" == "healthy" ]]; then echo "$name healthy after ${i}s"; return 0; fi
    if [[ "$status" == "exited" || "$status" == "dead" || "$status" == "unhealthy" ]]; then
      docker logs "$name" >&2 || true
      echo "$name entered terminal state '$status' before becoming healthy" >&2
      return 1
    fi
    sleep 1
  done
  docker logs "$name" >&2 || true
  echo "$name did not become healthy within ${max_seconds}s (state=${status})" >&2
  return 1
}

wait_healthy "$PG" 240
wait_healthy "$REDIS" 30

echo "== apply disposable schema and ordered production migrations =="
docker exec -i "$PG" psql -v ON_ERROR_STOP=1 -U ghassan -d ghassanstore \
  < "$ROOT/database/schema.sql"

# Regression guard: the migration ledger must exist after the baseline schema,
# before any numbered migration (including 06_cleanup.sql) is executed.
schema_ledger_count="$(docker exec "$PG" psql -v ON_ERROR_STOP=1 -U ghassan -d ghassanstore -tAX \
  -c "SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name='schema_migrations'")"
[[ "$schema_ledger_count" == "1" ]] || {
  echo "schema.sql must create public.schema_migrations before numbered migrations; got '$schema_ledger_count'" >&2
  exit 1
}
echo "Migration ledger is present before applying numbered migrations"

for migration in "$ROOT"/database/[0-9][0-9]_*.sql; do
  [[ -f "$migration" ]] || continue
  # Seed >2 batches of invalid legacy metadata immediately before migration
  # 25; migration 21 intentionally refuses dirty rows and instructs operators
  # to let migration 25 quarantine them first.
  if [[ "$(basename "$migration")" == "25_notifications_jsonb_safety.sql" ]]; then
    docker exec "$PG" psql -v ON_ERROR_STOP=1 -U ghassan -d ghassanstore -q -c \
      "INSERT INTO merchants (id,name,phone,email) VALUES ('ci-jsonb-migration-user','CI migration fixture','', 'ci-jsonb-migration-user@ci.invalid') ON CONFLICT (id) DO NOTHING"
    docker exec "$PG" psql -v ON_ERROR_STOP=1 -U ghassan -d ghassanstore -q -c \
      "INSERT INTO notifications (id,user_id,title,body,metadata_json) SELECT 'ci-jsonb-' || lpad(n::text,4,'0'), 'ci-jsonb-migration-user', 'migration-test', 'migration-test', '{invalid-json' FROM generate_series(1,1200) AS n"
  fi
  echo "Applying $(basename "$migration")"
  docker exec -i "$PG" psql -v ON_ERROR_STOP=1 -U ghassan -d ghassanstore \
    < "$migration"
done
migration_count="$(docker exec "$PG" psql -v ON_ERROR_STOP=1 -U ghassan -d ghassanstore -tAX \
  -c "SELECT count(*) FROM schema_migrations WHERE version IN (43,44,45)")"
[[ "$migration_count" == "3" ]] || {
  echo "expected migrations 43-45 to be recorded; got '$migration_count'" >&2
  exit 1
}
repaired_metadata_count="$(docker exec "$PG" psql -v ON_ERROR_STOP=1 -U ghassan -d ghassanstore -tAX \
  -c "SELECT count(*) FROM notifications WHERE id LIKE 'ci-jsonb-%' AND metadata_json = '{}'::jsonb")"
quarantined_metadata_count="$(docker exec "$PG" psql -v ON_ERROR_STOP=1 -U ghassan -d ghassanstore -tAX \
  -c "SELECT count(*) FROM notifications_metadata_json_quarantine WHERE notification_id LIKE 'ci-jsonb-%'")"
[[ "$repaired_metadata_count" == "1200" && "$quarantined_metadata_count" == "1200" ]] || {
  echo "notification metadata migration failed to progress through 1200 invalid rows: repaired=$repaired_metadata_count quarantined=$quarantined_metadata_count" >&2
  exit 1
}
echo "Notification JSONB migration processed 1200 invalid rows across multiple batches"
required_column_count="$(docker exec "$PG" psql -v ON_ERROR_STOP=1 -U ghassan -d ghassanstore -tAX \
  -c "SELECT count(*) FROM information_schema.columns WHERE table_name='reels' AND column_name IN ('moderation_publish_intent','moderation_claimed_at','moderation_claim_token','views_last_batch_seq')")"
[[ "$required_column_count" == "4" ]] || {
  echo "expected all moderation/view durability columns; got '$required_column_count'" >&2
  exit 1
}

echo "== seed disposable ci-* fixtures after migrations =="
docker exec -i "$PG" psql -v ON_ERROR_STOP=1 -U ghassan -d ghassanstore \
  < "$ROOT/tests/ci-seed.sql"


# Source only the test template and optional ignored sandbox override file.
set -a
. "$ENV_FILE"
if [[ -f "$LOCAL_ENV_FILE" ]]; then
  echo "Using ignored backend/.env.test.local overrides; secret values are not printed"
  . "$LOCAL_ENV_FILE"
fi
set +a

# Pin core state to disposable CI services regardless of the optional local file.
export ENV=staging
export DATABASE_URL="postgresql://ghassan:postgres@ci-postgres:5432/ghassanstore"
export REDIS_URL="redis://ci-redis:6379/0"
export REDIS_PASSWORD=""
export JWT_SECRET="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
export USE_MIMALLOC=OFF
export PAYPAL_MODE=sandbox
export PAYPAL_BASE_URL="https://api-m.sandbox.paypal.com"
export PAYPAL_RETURN_URL="https://example.invalid/payment/success"
export PAYPAL_CANCEL_URL="https://example.invalid/payment/cancel"
export BASE_URL="http://127.0.0.1:${APP_PORT}/"
export RUN_EXTERNAL_SANDBOX_TESTS="${RUN_EXTERNAL_SANDBOX_TESTS:-0}"
export RUN_STORAGE_SANDBOX_TESTS="${RUN_STORAGE_SANDBOX_TESTS:-0}"
if [[ "$RUN_EXTERNAL_SANDBOX_TESTS" != "1" ]]; then
  export GROQ_MODERATION_API_KEY="" GROQ_ASSISTANT_API_KEY=""
  export PAYPAL_CLIENT_ID="" PAYPAL_SECRET="" PAYPAL_WEBHOOK_ID=""
  export AGORA_APP_ID="0123456789abcdef0123456789abcdef"
  export AGORA_APP_CERTIFICATE="abcdef0123456789abcdef0123456789"
  export GOOGLE_CLIENT_ID="" FCM_PROJECT_ID="" FCM_SERVICE_ACCOUNT_JSON=""
  export RESEND_API_KEY="" RESEND_FROM_EMAIL="" RESET_FROM_EMAIL=""
  export NEON_REALTIME_API_URL="" NEON_REALTIME_SECRET=""
fi
if [[ "$RUN_STORAGE_SANDBOX_TESTS" != "1" ]]; then
  export STORAGE_MODE=local STORAGE_UPLOAD_ENDPOINT="" STORAGE_UPLOAD_BUCKET=""
  export STORAGE_UPLOAD_ACCESS_KEY_ID="" STORAGE_UPLOAD_SECRET_ACCESS_KEY="" STORAGE_UPLOAD_PUBLIC_BASE=""
else
  if [[ -z "$STORAGE_UPLOAD_ENDPOINT" || -z "$STORAGE_UPLOAD_BUCKET" || -z "$STORAGE_UPLOAD_ACCESS_KEY_ID" || -z "$STORAGE_UPLOAD_SECRET_ACCESS_KEY" || -z "$STORAGE_UPLOAD_PUBLIC_BASE" ]]; then
    echo "RUN_STORAGE_SANDBOX_TESTS=1 requires a dedicated test bucket and all STORAGE_UPLOAD_* values" >&2
    exit 2
  fi
fi

APP_EXTRA_ARGS=(
  -e "ENV=$ENV" -e "DATABASE_URL=$DATABASE_URL" -e "REDIS_URL=$REDIS_URL"
  -e "REDIS_PASSWORD=$REDIS_PASSWORD" -e "JWT_SECRET=$JWT_SECRET" -e "USE_MIMALLOC=$USE_MIMALLOC"
  -e "PAYPAL_MODE=$PAYPAL_MODE" -e "PAYPAL_BASE_URL=$PAYPAL_BASE_URL"
  -e "PAYPAL_RETURN_URL=$PAYPAL_RETURN_URL" -e "PAYPAL_CANCEL_URL=$PAYPAL_CANCEL_URL" -e "BASE_URL=$BASE_URL"
  -e "RUN_EXTERNAL_SANDBOX_TESTS=$RUN_EXTERNAL_SANDBOX_TESTS" -e "RUN_STORAGE_SANDBOX_TESTS=$RUN_STORAGE_SANDBOX_TESTS"
  -e "GROQ_MODERATION_API_KEY=$GROQ_MODERATION_API_KEY" -e "GROQ_ASSISTANT_API_KEY=$GROQ_ASSISTANT_API_KEY"
  -e "GROQ_CHAT_MODEL=$GROQ_CHAT_MODEL" -e "GROQ_VISION_MODEL=$GROQ_VISION_MODEL" -e "GROQ_MODERATION_MODEL=$GROQ_MODERATION_MODEL"
  -e "PAYPAL_CLIENT_ID=$PAYPAL_CLIENT_ID" -e "PAYPAL_SECRET=$PAYPAL_SECRET" -e "PAYPAL_WEBHOOK_ID=$PAYPAL_WEBHOOK_ID"
  -e "PAYPAL_CURRENCY=$PAYPAL_CURRENCY" -e "PAYPAL_MONTHLY_AMOUNT=$PAYPAL_MONTHLY_AMOUNT" -e "PAYPAL_YEARLY_AMOUNT=$PAYPAL_YEARLY_AMOUNT"
  -e "AGORA_APP_ID=$AGORA_APP_ID" -e "AGORA_APP_CERTIFICATE=$AGORA_APP_CERTIFICATE"
  -e "GOOGLE_CLIENT_ID=$GOOGLE_CLIENT_ID" -e "FCM_PROJECT_ID=$FCM_PROJECT_ID" -e "FCM_SERVICE_ACCOUNT_JSON=$FCM_SERVICE_ACCOUNT_JSON"
  -e "RESEND_API_KEY=$RESEND_API_KEY" -e "RESEND_FROM_EMAIL=$RESEND_FROM_EMAIL" -e "RESET_FROM_EMAIL=$RESET_FROM_EMAIL"
  -e "NEON_REALTIME_API_URL=$NEON_REALTIME_API_URL" -e "NEON_REALTIME_SECRET=$NEON_REALTIME_SECRET"
  -e "STORAGE_MODE=$STORAGE_MODE" -e "STORAGE_PUBLIC_HOSTS=$STORAGE_PUBLIC_HOSTS"
  -e "STORAGE_UPLOAD_ENDPOINT=$STORAGE_UPLOAD_ENDPOINT" -e "STORAGE_UPLOAD_BUCKET=$STORAGE_UPLOAD_BUCKET"
  -e "STORAGE_UPLOAD_REGION=$STORAGE_UPLOAD_REGION" -e "STORAGE_UPLOAD_ACCESS_KEY_ID=$STORAGE_UPLOAD_ACCESS_KEY_ID" -e "STORAGE_UPLOAD_SECRET_ACCESS_KEY=$STORAGE_UPLOAD_SECRET_ACCESS_KEY" -e "STORAGE_UPLOAD_PUBLIC_BASE=$STORAGE_UPLOAD_PUBLIC_BASE"
  -e "STORAGE_UPLOAD_MAX_BYTES=$STORAGE_UPLOAD_MAX_BYTES" -e "STORAGE_UPLOAD_EXPIRES=$STORAGE_UPLOAD_EXPIRES"
)
docker run -d --name "$APP" --network "$NETWORK" -p "127.0.0.1:${APP_PORT}:8080" --env-file "$ENV_FILE" "${APP_EXTRA_ARGS[@]}" "$IMAGE" >/dev/null


for ((i=0; i<180; i++)); do
  if curl --silent --show-error --fail --max-time 2 \
      "http://127.0.0.1:${APP_PORT}/api/v1/health/live" >/dev/null 2>&1; then break; fi
  if [[ "$(docker inspect --format '{{.State.Status}}' "$APP" 2>/dev/null || true)" != "running" ]]; then
    docker logs "$APP" >&2 || true
    echo "backend container exited before health/live succeeded" >&2
    exit 1
  fi
  sleep 1
done
curl --silent --show-error --fail --max-time 5 \
  "http://127.0.0.1:${APP_PORT}/api/v1/health/live" >/dev/null || {
    docker logs "$APP" >&2 || true
    echo "backend never passed health/live" >&2
    exit 1
  }

# Capture CPU/RAM/I/O snapshots throughout the endpoint and feed benchmarks.
# One JSON record per Docker stats sample makes regressions visible across phases.
docker stats --format '{{json .}}' "$APP" "$PG" "$REDIS" \
  > "$OUT_DIR/backend-resource-timeseries.jsonl" \
  2> "$OUT_DIR/backend-resource-timeseries.err" &
STATS_PID=$!

export BACKEND_URL="http://127.0.0.1:${APP_PORT}"
export BENCH_DATABASE_URL="postgresql://ghassan:postgres@127.0.0.1:${DB_PORT}/ghassanstore"
unset CI_REDIS_CONTAINER || true
export BENCH_REPORT_PATH="${OUT_DIR}/backend-endpoint-benchmark.json"
export BENCH_REPEATS="${BENCH_REPEATS:-3}"
export BENCH_WORKERS="${BENCH_WORKERS:-4}"

echo "== readiness =="
ready="$(curl --silent --show-error --fail --max-time 5 "$BACKEND_URL/api/v1/health/ready")"
printf '%s\n' "$ready" | tee "$OUT_DIR/backend-readiness.json"
python -c 'import json,sys; x=json.load(sys.stdin); assert x.get("db")=="up",x; assert x.get("redis") is True,x; assert x.get("status") in ("ready","degraded"),x' <<<"$ready"

echo "== route-by-route API smoke and endpoint latency benchmark =="
python "$ROOT/tests/api_endpoint_benchmark.py" | tee "$OUT_DIR/backend-endpoint-benchmark-summary.txt"

echo "== bounded concurrent read-only load: products feed =="
REQUESTS=100 CONCURRENCY=8 LOAD_TIMEOUT=10 CONNECT_TIMEOUT=3 \
  BACKEND_URL="$BACKEND_URL" FEED_PATH="/api/v1/products?limit=20" \
  bash "$ROOT/load-test.sh" | tee "$OUT_DIR/backend-load-products.txt"
grep -Eq 'errors:[[:space:]]+0([[:space:]]|$)' "$OUT_DIR/backend-load-products.txt" || {
  echo "product feed load probe had failed requests" >&2; exit 1;
}

echo "== bounded concurrent read-only load: reels feed =="
REQUESTS=100 CONCURRENCY=8 LOAD_TIMEOUT=10 CONNECT_TIMEOUT=3 \
  BACKEND_URL="$BACKEND_URL" FEED_PATH="/api/v1/reels?limit=20" \
  bash "$ROOT/load-test.sh" | tee "$OUT_DIR/backend-load-reels.txt"
grep -Eq 'errors:[[:space:]]+0([[:space:]]|$)' "$OUT_DIR/backend-load-reels.txt" || {
  echo "Reel feed load probe had failed requests" >&2; exit 1;
}

# Run the Redis-outage test last: it intentionally disconnects Redis to verify
# that view writes return retryable 503 and do not silently mutate PostgreSQL.
export CI_REDIS_CONTAINER="$REDIS"
export REDIS_OUTAGE_REPORT_PATH="$OUT_DIR/backend-redis-outage.json"
python "$ROOT/tests/test_reel_views_redis_outage.py" | tee "$OUT_DIR/backend-redis-outage-summary.txt"

{
  echo "captured_at_utc=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  docker stats --no-stream "$APP" "$PG" "$REDIS"
} | tee "$OUT_DIR/backend-resource-snapshot.txt"

echo "Runtime smoke passed. Artifacts are in: $OUT_DIR"
