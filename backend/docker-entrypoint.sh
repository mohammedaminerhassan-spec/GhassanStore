#!/bin/sh
# docker-entrypoint.sh — GhassanStore Backend
set -e

# 1. Ensure required runtime directories exist.
#
# /app/uploads and /app/logs are bind mounts from the host, so the
# directories baked into the image are NOT what the backend sees: Docker
# creates the host side as root, and the container then sees an empty,
# root owned directory. When the container started as the unprivileged
# "app" user the mkdir below failed, the error was swallowed and every
# media upload later died with "storage_unavailable" because
# /app/uploads/products did not exist.
#
# The container therefore starts as root, fixes the ownership here and
# drops to the unprivileged user before the server is executed.
for d in /app/logs /app/uploads /app/uploads/products /app/uploads/private /app/uploads/tmp /app/static \
         ./logs ./uploads ./uploads/products ./uploads/private ./uploads/tmp; do
  mkdir -p "$d" || { echo "[entrypoint] FATAL: cannot create $d"; exit 1; }
done

# 2. Fix ownership/permissions if running as root
if [ "$(id -u)" = "0" ]; then
  chown -R app:app /app/logs /app/uploads /app/static 2>/dev/null || true
  # Logs stay private, but nginx runs as a different user and must be able to
  # read the media files it serves, so uploads keep o+rX.
  chmod -R ug+rwX,o-rwx /app/logs 2>/dev/null || true
  chmod -R ug+rwX,o+rX /app/uploads /app/static 2>/dev/null || true
fi

# 2b. The backend writes every uploaded byte below /app/uploads and its
# log files below /app/logs. A directory it cannot write to is a broken
# deployment, not a warning: the API answers every upload with
# "storage_unavailable" and the app silently loses product images.
for d in /app/uploads /app/uploads/products /app/uploads/private /app/uploads/tmp /app/logs; do
  if [ ! -w "$d" ]; then
    echo "[entrypoint] FATAL: $d is not writable by $(id -un) - media uploads would fail with storage_unavailable"
    exit 1
  fi
done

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

# Activate the allocator selected at image build time. The library is shipped
# in the runtime image and is deliberately preloaded before the app process so
# its malloc/free/realloc implementations are actually used. Set
# USE_MIMALLOC=OFF at build or runtime to keep glibc's allocator.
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

# Helper to run command as user 'app' if started as root
run_as_app() {
  if [ "$(id -u)" = "0" ]; then
    # HOME has to follow the user, not the process that started it.
    #
    # libpq looks for the client certificate in $HOME/.postgresql/
    # postgresql.crt. Started as root, HOME is /root, and the unprivileged
    # "app" user cannot read it, so every database connection failed with
    # "could not open certificate file /root/.postgresql/postgresql.crt:
    # Permission denied" and the API answered every request with a
    # timeout.
    export HOME=/home/app
    export USER=app
    export LOGNAME=app
    if command -v setpriv >/dev/null 2>&1; then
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
