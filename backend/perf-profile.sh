#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# perf-profile.sh - find out where the CPU and the RAM actually go.
#
# Run it on the machine that runs the stack:
#     cd backend && ./perf-profile.sh
#
# It is read only: it never writes to the database, never restarts a
# container and never changes a configuration. Everything it prints can be
# pasted straight into a bug report.
#
# What it collects:
#   1. container CPU / memory / throttling
#   2. the backend's own /metrics (cache hit ratio, queue depth, latency)
#   3. the hottest threads inside the backend container
#   4. the slowest SQL statements (if pg_stat_statements is installed)
#   5. a short read-only load sample against the public feed
# ---------------------------------------------------------------------------
set -uo pipefail

BACKEND_URL="${BACKEND_URL:-http://127.0.0.1:8088}"
METRICS_URL="${METRICS_URL:-${BACKEND_URL}/metrics}"
FEED_PATH="${FEED_PATH:-/api/v1/products?limit=50}"
COMPOSE="${COMPOSE:-docker compose}"
CONTAINER="${CONTAINER:-ghassanstore_backend}"
DB_CONTAINER="${DB_CONTAINER:-ghassanstore_db}"
SAMPLE_SECONDS="${SAMPLE_SECONDS:-5}"

hr() { printf '\n=== %s ===\n' "$1"; }
have() { command -v "$1" >/dev/null 2>&1; }

hr "host"
if have nproc; then
  echo "cores: $(nproc)"
fi
if [ -r /proc/meminfo ]; then
  awk '/MemTotal|MemAvailable|SwapTotal/ {printf "%-16s %10.1f MB\n", $1, $2/1024}' /proc/meminfo
fi
if have uptime; then uptime; fi

hr "containers: cpu / memory / throttling"
if have docker; then
  # --no-stream avoids blocking on the streaming output.
  docker stats --no-stream --format \
    'table {{.Name}}\t{{.CPUPerc}}\t{{.MemUsage}}\t{{.MemPerc}}\t{{.NetIO}}\t{{.BlockIO}}\t{{.PIDs}}' 2>/dev/null || true

  echo
  echo "cpu throttling (the container is limited to 1.5 CPUs by default):"
  docker exec "$CONTAINER" sh -c \
    'cat /sys/fs/cgroup/cpu.stat 2>/dev/null || cat /sys/fs/cgroup/cpu/cpu.stat 2>/dev/null' 2>/dev/null || true

  echo
  echo "memory of the backend process:"
  docker exec "$CONTAINER" sh -c \
    'grep -E "^(VmRSS|VmHWM|VmSize|Threads)" /proc/1/status 2>/dev/null' 2>/dev/null || true
else
  echo "docker not found - skipping"
fi

hr "backend /metrics"
if have curl; then
  curl -s --max-time 5 "$METRICS_URL" || echo "could not reach $METRICS_URL"
  echo
  echo "(the metrics endpoint only answers requests that come from a private address)"
else
  echo "curl not found - skipping"
fi

hr "hottest threads inside the backend container"
if have docker; then
  docker exec "$CONTAINER" sh -c 'top -b -H -n 1 2>/dev/null | head -n 25' 2>/dev/null || \
  docker exec "$CONTAINER" sh -c 'for t in /proc/[0-9]*/task/*; do \
      [ -r "$t/stat" ] || continue; \
      awk -v t="$t" "{split(\$2,a,\" \"); printf \"%s %s %s\\n\", a[14], a[15], t}" "$t/stat"; \
    done 2>/dev/null | sort -rn | head -n 20' 2>/dev/null || true
else
  echo "docker not found - skipping"
fi

hr "slowest SQL statements"
if have docker; then
  # E-29: guard on the view's existence first. The compose postgres command
  # does not shared_preload_libraries pg_stat_statements, so on the stock
  # deployment this section must SKIP CLEANLY (one line) instead of dumping
  # a psql error. To enable permanently: add
  # -c shared_preload_libraries=pg_stat_statements (and CREATE EXTENSION)
  # to the db service -- a deliberate ops change, not done here.
  if docker exec "$DB_CONTAINER" psql -U "${POSTGRES_USER:-ghassan}" -d "${POSTGRES_DB:-ghassanstore}" -tAX -c \
       "SELECT count(*) FROM pg_views WHERE viewname='pg_stat_statements'" 2>/dev/null | grep -q '^[1-9]'; then
    docker exec "$DB_CONTAINER" psql -U "${POSTGRES_USER:-ghassan}" -d "${POSTGRES_DB:-ghassanstore}" -c \
      "SELECT calls, round(total_exec_time::numeric,1) AS total_ms, \
              round(mean_exec_time::numeric,2) AS mean_ms, \
              left(regexp_replace(query, '\s+', ' ', 'g'), 110) AS query \
       FROM pg_stat_statements \
       ORDER BY total_exec_time DESC LIMIT 10;" 2>/dev/null || \
      echo "pg_stat_statements query failed"
  else
    echo "pg_stat_statements not available (view absent or db container '$DB_CONTAINER' unreachable) - skipping"
  fi
else
  echo "docker not found - skipping"
fi

hr "read sample: $FEED_PATH"
if have curl; then
  for i in 1 2 3 4 5; do
    curl -s -o /dev/null \
      -w 'http=%{http_code} total=%{time_total}s ttfb=%{time_starttransfer}s size=%{size_download}B\n' \
      --max-time 20 "$BACKEND_URL$FEED_PATH"
  done
else
  echo "curl not found - skipping"
fi

hr "summary"
cat <<'EOF'
How to read the numbers above

  ghassanstore_requests_fast_total / ghassanstore_requests_total
      Share of the traffic answered straight from the in-process cache.
      Below ~0.8 means most requests are doing a Redis round trip and a
      database query, which is where the latency and the CPU go.

  ghassanstore_l1_hits_total / (hits + misses)
      Hit ratio of the in-process cache. A low ratio means the working set
      does not fit in LRU_CACHE_MB; raise it (or lower the page size).

  ghassanstore_worker_queue_depth{pool="read"}
      A non zero queue depth means the read pool is saturated. The read pool
      is deliberately small, because every extra thread competes with the
      Drogon I/O threads for the same one and a half CPUs.

  ghassanstore_request_duration_micros_max
      Longest request since the process started. A value in the seconds
      points at a blocking database call on a worker thread.

  ghassanstore_max_rss_kb
      Peak resident set size. Compare it with the 2 GB container limit.

  cpu.stat nr_throttled
      Non zero means the container hit its CPU quota and requests were
      delayed by the scheduler. This is the hard ceiling of the free tier:
      raise the container CPU limit or reduce the work per request.
EOF
