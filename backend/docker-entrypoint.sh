#!/bin/sh
set -e
for d in /app/logs /app/uploads /app/uploads/products /app/uploads/private /app/uploads/tmp /app/static \
         ./logs ./uploads ./uploads/products ./uploads/private ./uploads/tmp; do
  mkdir -p "$d" || { echo "[entrypoint] FATAL: cannot create $d"; exit 1; }
done
if [ "$(id -u)" = "0" ]; then
  APP_UID=$(id -u app 2>/dev/null || echo "")
  for d in /app/logs /app/uploads /app/static; do
    if [ -n "$APP_UID" ] && [ "$(stat -c %u "$d" 2>/dev/null)" != "$APP_UID" ]; then
      chown -R app:app "$d" 2>/dev/null || true
    fi
  done
  chmod ug+rwX,o-rwx /app/logs 2>/dev/null || true
  chmod ug+rwX,o+rX /app/uploads /app/static 2>/dev/null || true
  for d in /app/uploads/products; do
    [ -d "$d" ] && chmod ug+rwX,o+rX "$d" 2>/dev/null || true
  done
  for d in /app/uploads/private /app/uploads/tmp; do
    [ -d "$d" ] && chmod ug+rwX,o-rwx "$d" 2>/dev/null || true
  done
fi
for d in /app/uploads /app/uploads/products /app/uploads/private /app/uploads/tmp /app/logs; do
  if [ ! -w "$d" ]; then
    echo "[entrypoint] FATAL: $d is not writable by $(id -un) - media uploads would fail with storage_unavailable"
    exit 1
  fi
done
for d in /app/uploads/tmp ./uploads/tmp; do
  if [ -d "$d" ]; then
    find "$d" -maxdepth 1 -type f -name '*.part' -mmin +1440 -delete 2>/dev/null || true
  fi
done
if [ ! -f config.json ] && [ -f config.json.template ]; then
  echo "[entrypoint] config.json missing - copying from config.json.template"
  cp config.json.template config.json
fi
if [ -n "$DATABASE_URL" ]; then
  echo "[entrypoint] DATABASE_URL is configured."
else
  echo "[entrypoint] DATABASE_URL not set - main.cc falls back to dev config."
fi
LATEST_MIGRATION="64_comments_moderation_and_seq_index.sql"
if [ -n "$DATABASE_URL" ] && command -v psql >/dev/null 2>&1; then
  ledger_latest=$(PGCONNECT_TIMEOUT=5 psql "$DATABASE_URL" -tAX -c \
    "SELECT CASE WHEN to_regclass('public.migration_ledger') IS NULL THEN ''
                 ELSE COALESCE((SELECT filename FROM migration_ledger WHERE filename='$LATEST_MIGRATION'),'')
            END" 2>/dev/null) && ledger_rc=0 || ledger_rc=$?
  if [ "$ledger_rc" != "0" ]; then
    echo "[entrypoint] migration ledger check skipped (database unreachable at boot)"
  elif [ "$ledger_latest" != "$LATEST_MIGRATION" ]; then
    echo "[entrypoint] WARNING: migration_ledger does not contain $LATEST_MIGRATION - database may be behind the expected schema. Run backend/database/migrate-prod.sh." >&2
  fi
fi
case "${USE_MIMALLOC:-ON}" in
  1|[Oo][Nn]|[Tt][Rr][Uu][Ee]|[Yy][Ee][Ss])
    if [ -r /usr/lib/libmimalloc.so.2 ]; then
      export LD_PRELOAD="/usr/lib/libmimalloc.so.2${LD_PRELOAD:+:$LD_PRELOAD}"
      echo "[entrypoint] mimalloc allocator enabled"
    else
      echo "[entrypoint] WARNING: USE_MIMALLOC is enabled but libmimalloc.so.2 is missing; using system allocator" >&2
    fi
    ;;
  *)
    echo "[entrypoint] system allocator selected"
    ;;
esac
run_as_app() {
  if [ "$(id -u)" = "0" ]; then
    export HOME=/home/app
    export USER=app
    export LOGNAME=app
    if command -v setpriv >/dev/null 2>&1; then
      for d in /app/uploads /app/uploads/products /app/uploads/private /app/logs; do
        if ! setpriv --reuid=app --regid=app --init-groups test -w "$d"; then
          echo "[entrypoint] FATAL: $d is not writable by app after privilege drop - refusing to start" >&2
          exit 1
        fi
      done
      exec setpriv --reuid=app --regid=app --init-groups "$@"
    elif command -v su >/dev/null 2>&1; then
      exec su -s /bin/sh app -c '"$@"' -- "$@"
    else
      echo "[entrypoint] FATAL: running as root without setpriv or su; refusing to start server as root" >&2
      exit 1
    fi
  fi
  exec "$@"
}
if [ $# -gt 0 ] && [ "${1#-}" = "$1" ] && [ "$1" != "./ghassanstore_backend" ] && [ "$1" != "ghassanstore_backend" ]; then
  echo "[entrypoint] Running custom command: $*"
  run_as_app "$@"
fi

if [ "$1" = "./ghassanstore_backend" ] || [ "$1" = "ghassanstore_backend" ]; then
  shift
fi

echo "[entrypoint] Starting GhassanStore Backend..."
run_as_app ./ghassanstore_backend "$@"
