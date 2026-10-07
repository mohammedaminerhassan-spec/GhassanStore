#!/bin/sh
set -eu

UPLOAD_DIR="${UPLOAD_DIR:-/app/uploads/products}"
BACKEND="${STORAGE_BACKEND:-local}"
REMOTE="${RCLONE_REMOTE:-edge}"
BUCKET_OCI="${OCI_BUCKET:-ghassanstore-reels}"
BUCKET_R2="${R2_BUCKET:-ghassanstore}"
BUCKET_SB="${SUPABASE_BUCKET:-reels}"

if [ "$BACKEND" = "local" ] || [ -z "$BACKEND" ]; then
  echo "[r2-sync] STORAGE_BACKEND=local — nothing to sync (serving via nginx)."
  exit 0
fi
if [ "$BACKEND" = "firebase" ]; then
  echo "[r2-sync] STORAGE_BACKEND=firebase — direct upload from Android, nothing to sync."
  exit 0
fi

command -v rclone >/dev/null 2>&1 || { echo "[r2-sync] FATAL: rclone not found." >&2; exit 1; }
[ -d "$UPLOAD_DIR" ] || { echo "[r2-sync] SKIP: $UPLOAD_DIR missing."; exit 0; }

case "$BACKEND" in
  oci)
    [ -n "${OCI_S3_ENDPOINT:-}" ] || { echo "[r2-sync] FATAL: OCI_S3_ENDPOINT empty." >&2; exit 1; }
    echo "[r2-sync] sync $UPLOAD_DIR -> $REMOTE:$BUCKET_OCI/products/"
    rclone sync "$UPLOAD_DIR" "$REMOTE:$BUCKET_OCI/products/" \
      --transfers 4 --checkers 8 --fast-list \
      --immutable --max-delete 5 --size-only \
      --exclude "*.part" --exclude "*.tmp"
    ;;
  r2)
    [ -n "${R2_ENDPOINT:-}" ] || { echo "[r2-sync] FATAL: R2_ENDPOINT empty." >&2; exit 1; }
    echo "[r2-sync] sync $UPLOAD_DIR -> $REMOTE:$BUCKET_R2/products/"
    rclone sync "$UPLOAD_DIR" "$REMOTE:$BUCKET_R2/products/" \
      --transfers 4 --checkers 8 --fast-list \
      --immutable --max-delete 5 --size-only \
      --exclude "*.part" --exclude "*.tmp"
    ;;
  supabase)
    [ -n "${SUPABASE_URL:-}" ] || { echo "[r2-sync] FATAL: SUPABASE_URL empty." >&2; exit 1; }
    echo "[r2-sync] sync $UPLOAD_DIR -> $REMOTE:$BUCKET_SB/"
    rclone sync "$UPLOAD_DIR" "$REMOTE:$BUCKET_SB/" \
      --transfers 4 --checkers 8 --fast-list \
      --immutable --max-delete 5 --size-only \
      --exclude "*.part" --exclude "*.tmp"
    ;;
  *)
    echo "[r2-sync] FATAL: unknown STORAGE_BACKEND=$BACKEND (local|oci|firebase|r2|supabase)." >&2
    exit 1
    ;;
esac

echo "[r2-sync] OK $(date -u +%FT%TZ)"
