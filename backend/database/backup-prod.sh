#!/bin/sh
set -e

if [ -z "$DATABASE_URL" ]; then
  echo "[backup] FATAL: DATABASE_URL is not set — refusing to run." >&2
  exit 1
fi
case "$DATABASE_URL" in
  *@db:5432/*|*@localhost*|*@127.0.0.1*)
    echo "[backup] FATAL: refusing to back up a LOCAL database in prod mode." >&2
    exit 1 ;;
esac

command -v pg_dump >/dev/null 2>&1 || { echo "[backup] FATAL: pg_dump not found." >&2; exit 1; }

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
STAMP=$(date -u +%Y%m%dT%H%M%SZ)
BACKUP_DIR="${BACKUP_DIR:-$SCRIPT_DIR/backups}"
MEDIA_DIR="${MEDIA_DIR:-$SCRIPT_DIR/../uploads}"
RETENTION="${RETENTION:-14}"
mkdir -p "$BACKUP_DIR"

DB_SHAPE=$(printf '%s' "$DATABASE_URL" | sed -e 's#://[^@]*@#://***@#' -e 's#?.*$##')
echo "[backup] source: $DB_SHAPE"

echo "[backup] 1/3 pg_dump → $BACKUP_DIR/db-$STAMP.dump"
pg_dump "$DATABASE_URL" -F c -f "$BACKUP_DIR/db-$STAMP.dump"
echo "[backup] db OK ($(wc -c < "$BACKUP_DIR/db-$STAMP.dump") bytes)"

if [ -d "$MEDIA_DIR" ]; then
  echo "[backup] 2/3 media tar → $BACKUP_DIR/media-$STAMP.tar.gz"
  tar -czf "$BACKUP_DIR/media-$STAMP.tar.gz" -C "$(dirname "$MEDIA_DIR")" "$(basename "$MEDIA_DIR")"
  echo "[backup] media OK ($(wc -c < "$BACKUP_DIR/media-$STAMP.tar.gz") bytes)"
else
  echo "[backup] 2/3 SKIP: media dir not found ($MEDIA_DIR)"
fi

echo "[backup] 3/3 verify"
pg_restore --list "$BACKUP_DIR/db-$STAMP.dump" > /dev/null \
  && echo "[backup] db dump verified (readable TOC)" \
  || { echo "[backup] FATAL: dump verification failed." >&2; exit 1; }
if [ -f "$BACKUP_DIR/media-$STAMP.tar.gz" ]; then
  tar -tzf "$BACKUP_DIR/media-$STAMP.tar.gz" > /dev/null \
    && echo "[backup] media tar verified" \
    || { echo "[backup] FATAL: media tar verification failed." >&2; exit 1; }
fi

echo "[backup] retention: keep newest $RETENTION of each kind"
ls -1t "$BACKUP_DIR"/db-*.dump 2>/dev/null | tail -n +"$((RETENTION + 1))" | xargs -r rm -f
ls -1t "$BACKUP_DIR"/media-*.tar.gz 2>/dev/null | tail -n +"$((RETENTION + 1))" | xargs -r rm -f

echo "[backup] ALL DONE ($STAMP). Copy $BACKUP_DIR off-host (RPO 24h)."
echo "[backup] Restore: pg_restore -d \$DATABASE_URL db-<stamp>.dump + tar -xzf media-<stamp>.tar.gz"
