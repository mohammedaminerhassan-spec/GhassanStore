#!/bin/sh
# docker-entrypoint.sh — GhassanStore Backend
set -e

# 1. Ensure required runtime directories exist
mkdir -p /app/logs /app/uploads /app/uploads/products /app/uploads/private /app/uploads/tmp /app/static ./logs ./uploads ./uploads/products ./uploads/private ./uploads/tmp 2>/dev/null || true

# 2. Fix ownership/permissions if running as root
if [ "$(id -u)" = "0" ]; then
  chown -R app:app /app/logs /app/uploads /app/static 2>/dev/null || true
  chmod -R a+rwX /app/logs /app/uploads /app/static 2>/dev/null || true
fi

# 3. Clean up stale upload fragments older than 24h
for d in /app/uploads/tmp ./uploads/tmp; do
  if [ -d "$d" ]; then
    find "$d" -maxdepth 1 -type f -name '*.part' -mmin +1440 -delete 2>/dev/null || true
  fi
done

# 4. Ensure config.json exists
if [ ! -f config.json ] && [ -f config.json.template ]; then
  echo "[entrypoint] config.json missing - copying from config.json.template"
  cp config.json.template config.json
fi

# 5. Check DATABASE_URL presence
if [ -n "$DATABASE_URL" ]; then
  echo "[entrypoint] DATABASE_URL is configured."
else
  echo "[entrypoint] DATABASE_URL not set - main.cc falls back to dev config."
fi

# Helper to run command as user 'app' if started as root
run_as_app() {
  if [ "$(id -u)" = "0" ]; then
    if command -v setpriv >/dev/null 2>&1; then
      exec setpriv --reuid=app --regid=app --init-groups "$@"
    elif command -v su >/dev/null 2>&1; then
      exec su -s /bin/sh app -c '"$@"' -- "$@"
    fi
  fi
  exec "$@"
}

# 6. Execute custom command if passed (e.g. bash / sh / maintenance script)
if [ $# -gt 0 ] && [ "${1#-}" = "$1" ] && [ "$1" != "./ghassanstore_backend" ] && [ "$1" != "ghassanstore_backend" ]; then
  echo "[entrypoint] Running custom command: $*"
  run_as_app "$@"
fi

if [ "$1" = "./ghassanstore_backend" ] || [ "$1" = "ghassanstore_backend" ]; then
  shift
fi

echo "[entrypoint] Starting GhassanStore Backend..."
run_as_app ./ghassanstore_backend "$@"
