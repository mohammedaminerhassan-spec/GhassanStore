#!/bin/sh
set -e
# P0 FIX: ensure writable dirs exist even if image/volume mount is empty (USER app cannot mkdir /app)
mkdir -p /app/logs /app/uploads /app/uploads/products /app/uploads/private /app/uploads/tmp ./logs ./uploads ./uploads/products ./uploads/private ./uploads/tmp 2>/dev/null || true
# P1 FIX: sweep stale chunked-upload orphans (*.part older than 24h) left by a
# crash. Mirrors the in-process sweepStaleUploadTmp() in main.cc so orphans are
# dropped even if the binary exits before reaching it.
for d in /app/uploads/tmp ./uploads/tmp; do
  if [ -d "$d" ]; then
    find "$d" -maxdepth 1 -type f -name '*.part' -mmin +1440 -delete 2>/dev/null || true
  fi
done
# NOTE: config.json holds ONLY Drogon listeners/threads/log settings (see
# config.json.template — it has no DB_* placeholders). The DB connection is
# built in main.cc directly from DATABASE_URL env, NOT from config.json.
# So there is intentionally no DB_HOST/DB_PORT templating here (dead code removed).
# Just ensure a config.json exists for drogon::app().loadConfigFile().
if [ ! -f config.json ] && [ -f config.json.template ]; then
  echo "[entrypoint] config.json missing — copying from config.json.template (DB via DATABASE_URL, not config.json)"
  cp config.json.template config.json
fi
if [ -n "$DATABASE_URL" ]; then
  echo "[entrypoint] DATABASE_URL is set — main.cc will parse it (host/db logged at startup, password never logged)"
else
  echo "[entrypoint] DATABASE_URL not set — main.cc falls back to dev local DB (prod refuses to start without DATABASE_URL)"
fi

echo "[entrypoint] Starting backend..."
exec ./ghassanstore_backend
