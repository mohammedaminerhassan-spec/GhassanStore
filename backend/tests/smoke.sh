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
    curl --silent --show-error --max-time 10 \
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

echo "[smoke] checking readiness and database/Redis connectivity"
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

echo "[smoke] registering a temporary account through the real auth route"
register_code="$(request POST /api/v1/auth/register "$tmp_dir/register.json" \
    --header 'Content-Type: application/json' \
    --data-binary '{"email":"ci-smoke-buyer@example.test","name":"CI Smoke Buyer","phone":"+212600000002","password":"CiSmoke-2026-Test-Pass"}')"
if [[ "$register_code" != "201" ]]; then
    echo "[smoke] registration returned HTTP \${register_code}:" >&2
    cat "$tmp_dir/register.json" >&2
    exit 1
fi

echo "[smoke] logging in with the registered account"
login_code="$(request POST /api/v1/auth/login "$tmp_dir/login.json" \
    --header 'Content-Type: application/json' \
    --data-binary '{"email":"ci-smoke-buyer@example.test","password":"CiSmoke-2026-Test-Pass"}')"
if [[ "$login_code" != "200" ]]; then
    echo "[smoke] login returned HTTP \${login_code}:" >&2
    cat "$tmp_dir/login.json" >&2
    exit 1
fi
access_token="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1])).get("access_token", ""))' "$tmp_dir/login.json")"
if [[ -z "$access_token" ]]; then
    echo "[smoke] login succeeded without returning an access token" >&2
    cat "$tmp_dir/login.json" >&2
    exit 1
fi

echo "[smoke] checking the authenticated profile route"
me_code="$(request GET /api/v1/auth/me "$tmp_dir/me.json" \
    --header "Authorization: Bearer $access_token")"
if [[ "$me_code" != "200" ]] || ! grep -q 'ci-smoke-buyer@example.test' "$tmp_dir/me.json"; then
    echo "[smoke] authenticated profile returned an unexpected result (HTTP \${me_code}):" >&2
    cat "$tmp_dir/me.json" >&2
    exit 1
fi

echo "[smoke] checking public product feed visibility"
products_code="$(request GET '/api/v1/products?limit=10' "$tmp_dir/products.json")"
if [[ "$products_code" != "200" ]] || ! grep -q 'CI Approved Product' "$tmp_dir/products.json"; then
    echo "[smoke] approved product was not returned (HTTP \${products_code}):" >&2
    cat "$tmp_dir/products.json" >&2
    exit 1
fi
if grep -q 'CI Pending Product' "$tmp_dir/products.json"; then
    echo "[smoke] a pending moderation product leaked into the public feed:" >&2
    cat "$tmp_dir/products.json" >&2
    exit 1
fi

echo "[smoke] creating a real order and checking idempotent retry"
order_body='{"product_id":"ci-approved-product","quantity":2,"id":"ci-order-phase2-001","idempotency_key":"ci-order-idempotency-001"}'
order_code="$(request POST /api/v1/orders "$tmp_dir/order.json" \
    --header 'Content-Type: application/json' \
    --header "Authorization: Bearer $access_token" \
    --data-binary "$order_body")"
if [[ "$order_code" != "201" ]] || ! grep -q 'ci-order-phase2-001' "$tmp_dir/order.json"; then
    echo "[smoke] order creation failed (HTTP \${order_code}):" >&2
    cat "$tmp_dir/order.json" >&2
    exit 1
fi

duplicate_code="$(request POST /api/v1/orders "$tmp_dir/duplicate.json" \
    --header 'Content-Type: application/json' \
    --header "Authorization: Bearer $access_token" \
    --data-binary "$order_body")"
if [[ "$duplicate_code" != "200" ]] || ! grep -Eq '"duplicate"[[:space:]]*:[[:space:]]*true' "$tmp_dir/duplicate.json"; then
    echo "[smoke] idempotent retry was not recognized (HTTP \${duplicate_code}):" >&2
    cat "$tmp_dir/duplicate.json" >&2
    exit 1
fi

echo "[smoke] refusing to order a product awaiting moderation"
hidden_code="$(request POST /api/v1/orders "$tmp_dir/hidden-order.json" \
    --header 'Content-Type: application/json' \
    --header "Authorization: Bearer $access_token" \
    --data-binary '{"product_id":"ci-pending-product","quantity":1,"id":"ci-hidden-order-001","idempotency_key":"ci-hidden-order-idem"}')"
if [[ "$hidden_code" != "404" ]] || ! grep -q 'product_not_found' "$tmp_dir/hidden-order.json"; then
    echo "[smoke] pending product was orderable (HTTP \${hidden_code}):" >&2
    cat "$tmp_dir/hidden-order.json" >&2
    exit 1
fi

echo "[smoke] rejecting an order when stock is insufficient"
low_stock_code="$(request POST /api/v1/orders "$tmp_dir/low-stock.json" \
    --header 'Content-Type: application/json' \
    --header "Authorization: Bearer $access_token" \
    --data-binary '{"product_id":"ci-low-stock-product","quantity":2,"id":"ci-low-stock-order-001","idempotency_key":"ci-low-stock-order-idem"}')"
if [[ "$low_stock_code" != "409" ]] || ! grep -q 'insufficient_stock' "$tmp_dir/low-stock.json"; then
    echo "[smoke] insufficient stock was not rejected (HTTP \${low_stock_code}):" >&2
    cat "$tmp_dir/low-stock.json" >&2
    exit 1
fi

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

echo "[smoke] checking protected orders route rejects unauthenticated callers"
unauth_code="$(request GET /api/v1/orders "$tmp_dir/unauth-orders.json")"
if [[ "$unauth_code" != "401" ]] || ! grep -q '"unauthorized"' "$tmp_dir/unauth-orders.json"; then
    echo "[smoke] unauthenticated orders request was not rejected with 401 (HTTP \${unauth_code}):" >&2
    cat "$tmp_dir/unauth-orders.json" >&2
    exit 1
fi

echo "[smoke] all runtime smoke checks passed"
cat "$tmp_dir/ready.json"
