#!/bin/sh
set -e

mkdir -p /app/logs /app/uploads /app/uploads/products /app/uploads/private /app/uploads/tmp /app/static ./logs ./uploads ./uploads/products ./uploads/private ./uploads/tmp 2>/dev/null || true

if [ "$(id -u)" = "0" ]; then
  chown -R app:app /app/logs /app/uploads /app/static 2>/dev/null || true
  chmod -R a+rwX /app/logs /app/uploads /app/static 2>/dev/null || true
fi

for d in /app/uploads/tmp ./uploads/tmp; do
  if [ -d "$d" ]; then
    find "$d" -maxdepth 1 -type f -name '*.part' -mmin +1440 -delete 2>/dev/null || true
  fi
done

if [ ! -f config.json ] && [ -f config.json.template ]; then
  echo "[entrypoint] config.json missing - copying from config.json.template (DB via DATABASE_URL, not config.json)"
  cp config.json.template config.json
fi
if [ -n "$DATABASE_URL" ]; then
  echo "[entrypoint] DATABASE_URL is set - main.cc will parse it (host/db logged at startup, password never logged)"
else
  echo "[entrypoint] DATABASE_URL not set - main.cc falls back to dev local DB (prod refuses to start without DATABASE_URL)"
fi

if [ "$(id -u)" = "0" ]; then
  echo "[entrypoint] Starting backend as app..."
  exec setpriv --reuid=app --regid=app --init-groups ./ghassanstore_backend
fi

echo "[entrypoint] Starting backend..."
exec ./ghassanstore_backend