#!/usr/bin/env bash
# Bounded concurrent read-only load probe used by run-runtime-smoke.sh.
#
# Sends REQUESTS GET requests against FEED_PATH with CONCURRENCY workers and
# prints a summary. The caller asserts the "errors: N" line, so a failed or
# timed-out request must be counted as an error, never silently ignored.
set -uo pipefail

REQUESTS="${REQUESTS:-100}"
CONCURRENCY="${CONCURRENCY:-8}"
LOAD_TIMEOUT="${LOAD_TIMEOUT:-10}"
CONNECT_TIMEOUT="${CONNECT_TIMEOUT:-3}"
BACKEND_URL="${BACKEND_URL:-http://127.0.0.1:18080}"
FEED_PATH="${FEED_PATH:-/api/v1/products?limit=20}"
URL="${BACKEND_URL%/}${FEED_PATH}"

command -v curl >/dev/null || { echo "curl is required" >&2; exit 2; }
[[ "$REQUESTS" =~ ^[0-9]+$ ]] && (( REQUESTS > 0 )) || { echo "REQUESTS must be a positive integer" >&2; exit 2; }
[[ "$CONCURRENCY" =~ ^[0-9]+$ ]] && (( CONCURRENCY > 0 )) || { echo "CONCURRENCY must be a positive integer" >&2; exit 2; }

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

worker() {
    local count="$1" out="$2" i code
    for ((i = 0; i < count; i++)); do
        code="$(curl -sS -o /dev/null -w '%{http_code} %{time_total}' \
            --max-time "$LOAD_TIMEOUT" --connect-timeout "$CONNECT_TIMEOUT" \
            "$URL" 2>/dev/null)" || code="0 0"
        echo "$code" >> "$out"
    done
}

pids=()
remaining="$REQUESTS"
for ((w = 0; w < CONCURRENCY && remaining > 0; w++)); do
    # Spread the remaining requests over the remaining workers.
    n=$(( (remaining + (CONCURRENCY - w) - 1) / (CONCURRENCY - w) ))
    worker "$n" "$WORK/w$w" &
    pids+=($!)
    remaining=$((remaining - n))
done
for pid in "${pids[@]}"; do wait "$pid" || true; done

cat "$WORK"/w* > "$WORK/all" 2>/dev/null || true

total=0
ok=0
errors=0
sum=0
while read -r code secs; do
    [[ -z "${code:-}" ]] && continue
    total=$((total + 1))
    if [[ "$code" == "200" ]]; then ok=$((ok + 1)); else errors=$((errors + 1)); fi
    sum=$(awk -v a="$sum" -v b="${secs:-0}" 'BEGIN { printf "%.6f", a + b }')
done < "$WORK/all"

mean_ms=$(awk -v s="$sum" -v n="$total" 'BEGIN { if (n > 0) printf "%.1f", (s / n) * 1000; else print "0" }')

echo "url:         $URL"
echo "requests:    $total (requested $REQUESTS)"
echo "concurrency: $CONCURRENCY"
echo "ok:          $ok"
echo "errors:      $errors"
echo "mean_ms:     $mean_ms"

# A non-200 page is an error for the caller, but the summary above is the
# contract: exit 0 so the caller can report per-phase numbers.
exit 0
