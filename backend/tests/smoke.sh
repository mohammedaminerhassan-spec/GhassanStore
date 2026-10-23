#!/usr/bin/env bash
set -euo pipefail

base_url="\${1:-http://127.0.0.1:8080}"
tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT

request() {
    local method="$1"
    local path="$2"
    local output="$3"
    shift 3
    curl --silent --show-error --max-time 5 \
        --output "$output" --write-out '%{http_code}' \
        --request "$method" "\${base_url}\${path}" "$@"
}

echo "[smoke] waiting for live endpoint at \${base_url}"
live_code=""
for _ in $(seq 1 40); do
    live_code="$(request GET /api/v1/health/live "$tmp_dir/live.json" || true)"
    if [[ "$live_code" == "200" ]]; then
        break
    fi
    sleep 1
done
if [[ "$live_code" != "200" ]]; then
    echo "[smoke] live endpoint never returned HTTP 200 (last code: \${live_code:-none})" >&2
    exit 1
fi
grep -Eq '"status"[[:space:]]*:[[:space:]]*"ok"' "$tmp_dir/live.json" || {
    echo "[smoke] live endpoint returned an unexpected body:" >&2
    cat "$tmp_dir/live.json" >&2
    exit 1
}

echo "[smoke] checking readiness and database connectivity"
ready_code="$(request GET /api/v1/health/ready "$tmp_dir/ready.json")"
if [[ "$ready_code" != "200" ]]; then
    echo "[smoke] readiness returned HTTP \${ready_code}:" >&2
    cat "$tmp_dir/ready.json" >&2
    exit 1
fi
grep -Eq '"db"[[:space:]]*:[[:space:]]*"up"' "$tmp_dir/ready.json" || {
    echo "[smoke] database probe did not report up:" >&2
    cat "$tmp_dir/ready.json" >&2
    exit 1
}
grep -Eq '"redis"[[:space:]]*:[[:space:]]*true' "$tmp_dir/ready.json" || {
    echo "[smoke] Redis probe did not report true:" >&2
    cat "$tmp_dir/ready.json" >&2
    exit 1
}

echo "[smoke] checking public payment-plans route"
plans_code="$(request GET /api/v1/payments/plans "$tmp_dir/plans.json")"
if [[ "$plans_code" != "200" ]]; then
    echo "[smoke] payment plans returned HTTP \${plans_code}:" >&2
    cat "$tmp_dir/plans.json" >&2
    exit 1
fi
grep -q '"premium_monthly"' "$tmp_dir/plans.json" || {
    echo "[smoke] monthly plan missing:" >&2
    cat "$tmp_dir/plans.json" >&2
    exit 1
}
grep -q '"premium_yearly"' "$tmp_dir/plans.json" || {
    echo "[smoke] yearly plan missing:" >&2
    cat "$tmp_dir/plans.json" >&2
    exit 1
}

echo "[smoke] checking orders route rejects unauthenticated callers"
orders_code="$(request GET /api/v1/orders "$tmp_dir/orders.json")"
if [[ "$orders_code" != "401" ]] || ! grep -q '"unauthorized"' "$tmp_dir/orders.json"; then
    echo "[smoke] unauthenticated orders request was not rejected with 401:" >&2
    echo "HTTP \${orders_code}" >&2
    cat "$tmp_dir/orders.json" >&2
    exit 1
fi

echo "[smoke] all runtime smoke checks passed"
cat "$tmp_dir/ready.json"
