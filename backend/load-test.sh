#!/usr/bin/env bash
# A deliberately small, read-only concurrency probe for the public product feed.
#
# Usage:
#   cd backend
#   ./load-test.sh
#   REQUESTS=200 CONCURRENCY=16 ./load-test.sh
#
# Use against staging or a local instance you control. Defaults are intentionally
# modest; this does not create data and does not test write/payment endpoints.
set -uo pipefail

BACKEND_URL="\${BACKEND_URL:-http://127.0.0.1:8080}"
FEED_PATH="\${FEED_PATH:-/api/v1/products?limit=20}"
REQUESTS="\${REQUESTS:-50}"
CONCURRENCY="\${CONCURRENCY:-8}"
LOAD_TIMEOUT="\${LOAD_TIMEOUT:-10}"
CONNECT_TIMEOUT="\${CONNECT_TIMEOUT:-3}"

fail() { printf 'error: %s\n' "$*" >&2; exit 2; }
[[ "$REQUESTS" =~ ^[0-9]+$ ]] || fail "REQUESTS must be a positive integer"
[[ "$CONCURRENCY" =~ ^[0-9]+$ ]] || fail "CONCURRENCY must be a positive integer"
[[ "$LOAD_TIMEOUT" =~ ^[0-9]+([.][0-9]+)?$ ]] || fail "LOAD_TIMEOUT must be seconds"
[[ "$CONNECT_TIMEOUT" =~ ^[0-9]+([.][0-9]+)?$ ]] || fail "CONNECT_TIMEOUT must be seconds"
(( REQUESTS >= 1 && REQUESTS <= 5000 )) || fail "REQUESTS must be between 1 and 5000"
(( CONCURRENCY >= 1 && CONCURRENCY <= 64 )) || fail "CONCURRENCY must be between 1 and 64"
command -v curl >/dev/null 2>&1 || fail "curl is required"
command -v xargs >/dev/null 2>&1 || fail "xargs is required"
command -v awk >/dev/null 2>&1 || fail "awk is required"
command -v sort >/dev/null 2>&1 || fail "sort is required"
command -v date >/dev/null 2>&1 || fail "date is required"

URL="\${BACKEND_URL%/}\${FEED_PATH}"
tmpdir="$(mktemp -d 2>/dev/null)" || fail "could not create temporary directory"
trap 'rm -rf "$tmpdir"' EXIT
export URL LOAD_TIMEOUT CONNECT_TIMEOUT

printf 'target:       %s\n' "$URL"
printf 'requests:     %s\n' "$REQUESTS"
printf 'concurrency:  %s\n' "$CONCURRENCY"
printf 'timeout:      %ss (connect %ss)\n' "$LOAD_TIMEOUT" "$CONNECT_TIMEOUT"
printf 'note:         read-only probe; stop if staging health degrades\n\n'

start_ns="$(date +%s%N)"
seq 1 "$REQUESTS" | xargs -P "$CONCURRENCY" -I '{}' sh -c '
    response="$(curl -sS -o /dev/null \
        -w "%{http_code} %{time_total} %{time_starttransfer} %{size_download}" \
        --connect-timeout "$CONNECT_TIMEOUT" --max-time "$LOAD_TIMEOUT" "$URL" 2>/dev/null)"
    rc=$?
    [ -n "$response" ] || response="000 0 0 0"
    printf "%s %s\n" "$response" "$rc"
' sh > "$tmpdir/results"
xargs_rc=$?
end_ns="$(date +%s%N)"

elapsed="$(awk -v s="$start_ns" -v e="$end_ns" 'BEGIN {v=(e-s)/1000000000; if(v<=0)v=0.001; printf "%.3f",v}')"
awk '
    {
        total++
        status=$1
        total_s=$2+0
        ttfb_s=$3+0
        bytes=$4+0
        rc=$5+0
        if (rc == 0 && status ~ /^2[0-9][0-9]$/) {
            ok++
            total_sum+=total_s
            ttfb_sum+=ttfb_s
            bytes_sum+=bytes
        } else {
            failed++
            errors[status]++
        }
    }
    END {
        printf "responses:    %d\n", total
        printf "2xx success:  %d\n", ok
        printf "errors:       %d\n", failed
        if (ok > 0) {
            printf "mean total:   %.4fs\n", total_sum/ok
            printf "mean TTFB:    %.4fs\n", ttfb_sum/ok
            printf "mean bytes:   %.0f\n", bytes_sum/ok
        }
        for (status in errors) printf "  status %s: %d\n", status, errors[status]
    }
' "$tmpdir/results"
printf 'elapsed:      %ss\n' "$elapsed"
awk -v n="$REQUESTS" -v s="$elapsed" 'BEGIN {if(s>0) printf "throughput:   %.2f attempts/s (completed batch / wall time)\n", n/s}'

awk '$5==0 && $1 ~ /^2[0-9][0-9]$/ {print $2}' "$tmpdir/results" > "$tmpdir/latency"
awk '$5==0 && $1 ~ /^2[0-9][0-9]$/ {print $3}' "$tmpdir/results" > "$tmpdir/ttfb"
if [ -s "$tmpdir/latency" ]; then
    sort -n "$tmpdir/latency" > "$tmpdir/latency.sorted"
    sort -n "$tmpdir/ttfb" > "$tmpdir/ttfb.sorted"
    percentile() {
        file="$1"; p="$2"
        awk -v p="$p" '{
            values[NR]=$1
        } END {
            if (NR==0) {printf "n/a"; exit}
            idx=int((NR*p+99)/100)
            if(idx<1)idx=1
            if(idx>NR)idx=NR
            printf "%.4fs",values[idx]
        }' "$file"
    }
    printf 'total p50:    '; percentile "$tmpdir/latency.sorted" 50; printf '\n'
    printf 'total p95:    '; percentile "$tmpdir/latency.sorted" 95; printf '\n'
    printf 'total p99:    '; percentile "$tmpdir/latency.sorted" 99; printf '\n'
    printf 'TTFB p95:     '; percentile "$tmpdir/ttfb.sorted" 95; printf '\n'
else
    printf 'latencies:    no successful 2xx responses to summarize\n'
fi
if [ "$xargs_rc" -ne 0 ]; then
    printf '\nwarning: xargs reported exit code %s; inspect errors above\n' "$xargs_rc"
fi
printf '\nFor meaningful results, compare several concurrency levels and capture docker stats,\n'
printf 'backend /metrics and PostgreSQL pg_stat_statements before/after each run.\n'
