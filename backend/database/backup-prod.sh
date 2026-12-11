#!/bin/sh
set -e
umask 077
if [ -z "$DATABASE_URL" ]; then
  echo "[backup] FATAL: DATABASE_URL is not set — refusing to run." >&2
  exit 1
fi
case "$DATABASE_URL" in
  *-pooler.*|*"pgbouncer"*)
    echo "[backup] FATAL: DATABASE_URL looks like a Neon TRANSACTION POOLER endpoint (-pooler.)." >&2
    echo "[backup] pg_dump requires the DIRECT endpoint — remove '-pooler' from the host and retry." >&2
    exit 1 ;;
esac
if [ "${ALLOW_LOCAL_DB:-0}" = "1" ]; then
  echo "[backup] ALLOW_LOCAL_DB=1: accepting a same-host database URL (Oracle single-VM layout)."
else
  case "$DATABASE_URL" in
    *@db:5432/*|*@localhost*|*@127.0.0.1*)
      echo "[backup] FATAL: refusing to back up a LOCAL database in prod mode." >&2
      echo "[backup] Set ALLOW_LOCAL_DB=1 for the single-VM Oracle deployment." >&2
      exit 1 ;;
  esac
fi
command -v pg_dump >/dev/null 2>&1 || { echo "[backup] FATAL: pg_dump not found." >&2; exit 1; }
command -v pg_restore >/dev/null 2>&1 || { echo "[backup] FATAL: pg_restore not found (needed to verify the dump)." >&2; exit 1; }
case "$DATABASE_URL" in
  *-pooler.*|*"pgbouncer"*)
    echo "[backup] FATAL: DATABASE_URL looks like a Neon TRANSACTION POOLER endpoint (-pooler.)." >&2
    echo "[backup] pg_dump requires the DIRECT endpoint — remove '-pooler' from the host and retry." >&2
    exit 1 ;;
esac
SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
STAMP=$(date -u +%Y%m%dT%H%M%SZ)
BACKUP_DIR="${BACKUP_DIR:-/var/backups/ghassanstore}"
MEDIA_DIR="${MEDIA_DIR:-$SCRIPT_DIR/../uploads}"
RETENTION="${RETENTION:-14}"
case "$RETENTION" in
  ''|*[!0-9]*|0|0[0-9]*) echo "[backup] FATAL: RETENTION must be a positive integer without leading zeros (got '$RETENTION')." >&2; exit 1 ;;
esac
mkdir -p "$BACKUP_DIR"
DB_SHAPE=$(printf '%s' "$DATABASE_URL" | sed -e 's#://[^@]*@#://***@#' -e 's#?.*$##')
echo "[backup] source: $DB_SHAPE"
echo "[backup] 1/3 pg_dump → $BACKUP_DIR/db-$STAMP.dump"
PGOPTIONS="-c statement_timeout=0" pg_dump "$DATABASE_URL" -F c -f "$BACKUP_DIR/db-$STAMP.dump"
echo "[backup] db OK ($(wc -c < "$BACKUP_DIR/db-$STAMP.dump") bytes)"
MEDIA_INCLUDED=0
if [ -d "$MEDIA_DIR" ]; then
  echo "[backup] 2/3 media tar → $BACKUP_DIR/media-$STAMP.tar.gz"
  tar -czf "$BACKUP_DIR/media-$STAMP.tar.gz" -C "$(dirname "$MEDIA_DIR")" "$(basename "$MEDIA_DIR")"
  echo "[backup] media OK ($(wc -c < "$BACKUP_DIR/media-$STAMP.tar.gz") bytes)"
  MEDIA_INCLUDED=1
else
  echo "[backup] WARNING: MEDIA_DIR not found ($MEDIA_DIR) — this is a DB-ONLY backup." >&2
  echo "[backup] WARNING: object-storage bytes (S3-compatible presigned uploads) are NOT included; back them up bucket-side." >&2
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
ls -1 "$BACKUP_DIR"/db-*.dump 2>/dev/null | sort -r | tail -n +"$((RETENTION + 1))" | while IFS= read -r old; do
  case "$old" in
    "$BACKUP_DIR"/*) rm -f -- "$old" ;;
  esac
done
ls -1 "$BACKUP_DIR"/media-*.tar.gz 2>/dev/null | sort -r | tail -n +"$((RETENTION + 1))" | while IFS= read -r old; do
  case "$old" in
    "$BACKUP_DIR"/*) rm -f -- "$old" ;;
  esac
done
echo "[backup] ALL DONE ($STAMP). Copy $BACKUP_DIR off-host (RPO 24h)."
if [ "$MEDIA_INCLUDED" != "1" ]; then
  echo "[backup] NOTE: DB-ONLY backup — no media archive was included (see WARNING above); object-storage bytes must be backed up bucket-side."
fi
echo "[backup] Restore: pg_restore -d \$DATABASE_URL db-<stamp>.dump + tar -xzf media-<stamp>.tar.gz"
