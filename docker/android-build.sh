#!/usr/bin/env bash
# =============================================================================
#  Container entrypoint for the GhassanStore Android build image.
#
#  Responsibilities
#    1. pick up the Gradle task(s) from the command line (default: assembleDebug)
#    2. point AGP at the in-container Android SDK (the repo copy of
#       local.properties points at a Windows path)
#    3. load the signing material that compose.yaml mounts as a secret
#    4. run Gradle
#    5. export the produced APKs / AABs into /out
#
#  Everything that is specific to ONE machine stays outside the image.
# =============================================================================
set -Eeuo pipefail

WORKSPACE="${WORKSPACE:-/workspace}"
OUT_DIR="${OUT_DIR:-/out}"
SDK_DIR="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
SIGNING_FILE="${SIGNING_PROPERTIES_FILE:-/run/secrets/signing}"
KEYSTORE_SECRET="${KEYSTORE_SECRET_FILE:-/run/secrets/keystore}"

log()  { printf '\033[1;34m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m[warn]\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[1;31m[fail]\033[0m %s\n' "$*" >&2; exit 1; }

cd "$WORKSPACE"

# ---------------------------------------------------------------------------
# 1. Which Gradle task(s)?
# ---------------------------------------------------------------------------
if [ "$#" -gt 0 ]; then
    GRADLE_TASKS=("$@")
else
    GRADLE_TASKS=("assembleDebug")
fi
log "gradle task(s): ${GRADLE_TASKS[*]}"

# ---------------------------------------------------------------------------
# 2. local.properties
#
#    AGP reads sdk.dir from local.properties first and only falls back to
#    ANDROID_HOME.  The repository copy is Windows-only, so it is regenerated
#    unless the caller bind-mounted their own.
# ---------------------------------------------------------------------------
if [ ! -f local.properties ] || ! grep -qs '^sdk.dir=' local.properties; then
    log "generating local.properties (sdk.dir=${SDK_DIR})"
    printf 'sdk.dir=%s\n' "$SDK_DIR" > local.properties
fi

if [ ! -d "${SDK_DIR}/platforms" ]; then
    die "Android SDK not found at ${SDK_DIR} - the image is broken."
fi

# ---------------------------------------------------------------------------
# 3. Signing material
#
#    The secret file is a plain shell-style KEY=VALUE file:
#        STORE_PASSWORD=...
#        KEY_ALIAS=...
#        KEY_PASSWORD=...
#    It is sourced with `set -a` so every entry becomes an exported variable,
#    which is exactly what app/build.gradle.kts reads.
#
#    NOTE: the values are read AFTER the caller had a chance to export them,
#    so the secret file wins.  Remove the secret to fall back to plain
#    environment variables.
# ---------------------------------------------------------------------------
if [ -f "$SIGNING_FILE" ]; then
    log "loading signing material from ${SIGNING_FILE}"
    # A UTF-8 BOM (Windows editors add one) would be parsed as part of the
    # first key name and break the whole file, so strip it before sourcing.
    SIGNING_TMP="$(mktemp)"
    sed '1s/^\xEF\xBB\xBF//' "$SIGNING_FILE" > "$SIGNING_TMP"
    # shellcheck disable=SC1090
    set -a; . "$SIGNING_TMP"; set +a
    rm -f "$SIGNING_TMP"
    log "  STORE_PASSWORD=${STORE_PASSWORD:+set} KEY_ALIAS=${KEY_ALIAS:-<unset>} KEY_PASSWORD=${KEY_PASSWORD:+set}"
fi

if [ -z "${KEYSTORE_PATH:-}" ] && [ -f "$KEYSTORE_SECRET" ]; then
    KEYSTORE_PATH="$KEYSTORE_SECRET"
    export KEYSTORE_PATH
fi

# ---------------------------------------------------------------------------
# 4. Optional build-time overrides that Gradle only reads as project
#    properties (not as environment variables).
# ---------------------------------------------------------------------------
GRADLE_EXTRA_ARGS=()
if [ -n "${ENABLE_MINIFY:-}" ]; then
    GRADLE_EXTRA_ARGS+=("-PENABLE_MINIFY=${ENABLE_MINIFY}")
    log "ENABLE_MINIFY=${ENABLE_MINIFY}"
fi
if [ -n "${ALLOW_TUNNEL_RELEASE:-}" ]; then
    GRADLE_EXTRA_ARGS+=("-PALLOW_TUNNEL_RELEASE=${ALLOW_TUNNEL_RELEASE}")
fi
if [ -n "${CERT_PINS:-}" ]; then
    log "CERT_PINS provided (${#CERT_PINS} chars)"
fi

# A release build without an explicit URL silently falls back to the
# production host, which is almost never what a local build wants.  Make the
# choice explicit instead of guessing.
case " ${GRADLE_TASKS[*]} " in
    *elease*)
        export RELEASE_BASE_URL="${RELEASE_BASE_URL:-https://api.ghassanstore.ma/}"
        log "RELEASE_BASE_URL=${RELEASE_BASE_URL}"
        if [ ! -f "${KEYSTORE_PATH:-/nonexistent}" ]; then
            warn "no keystore at '${KEYSTORE_PATH:-<unset>}' - a release build will fail to sign."
        fi
        ;;
esac

# ---------------------------------------------------------------------------
# 5. Build
# ---------------------------------------------------------------------------
log "starting Gradle ..."
if ! ./gradlew --no-daemon --stacktrace --console=plain \
        "${GRADLE_EXTRA_ARGS[@]+"${GRADLE_EXTRA_ARGS[@]}"}" \
        "${GRADLE_TASKS[@]}"; then
    warn "Gradle failed. Common causes:"
    warn "  * app/google-services.json missing  -> mount it, see compose.yaml"
    warn "  * app/secrets.properties missing     -> mount it, see compose.yaml"
    warn "  * release build: keystore or password missing -> check the compose secrets"
    warn "  * release build: BASE_URL rejected   -> set RELEASE_BASE_URL to a production host"
    exit 1
fi

# ---------------------------------------------------------------------------
# 6. Export the artifacts
# ---------------------------------------------------------------------------
log "exporting artifacts to ${OUT_DIR}"
mkdir -p "$OUT_DIR"

ARTIFACTS=()
while IFS= read -r -d '' f; do
    ARTIFACTS+=("$f")
done < <(find app/build/outputs/apk app/build/outputs/bundle -type f \
              \( -name '*.apk' -o -name '*.aab' \) -print0 2>/dev/null || true)

if [ "${#ARTIFACTS[@]}" -eq 0 ]; then
    die "the build succeeded but produced no APK/AAB - nothing to export."
fi

for f in "${ARTIFACTS[@]}"; do
    cp -f "$f" "$OUT_DIR/"
done

# A small manifest so the exported files are self-describing.
{
    echo "built_at=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    echo "workspace=${WORKSPACE}"
    echo "tasks=${GRADLE_TASKS[*]}"
    echo "version_code=$(grep -E '^VERSION_CODE' version.properties 2>/dev/null | cut -d= -f2 || echo '?')"
    echo "version_name=$(grep -E '^VERSION_NAME' version.properties 2>/dev/null | cut -d= -f2 || echo '?')"
    echo "build_number=${BUILD_NUMBER:-none}"
    echo "release_base_url=${RELEASE_BASE_URL:-unset}"
    echo "files:"
    for f in "${ARTIFACTS[@]}"; do
        echo "  $(basename "$f")  $(du -h "$f" | cut -f1)"
    done
} > "$OUT_DIR/BUILD_INFO.txt"

echo
log "done:"
while IFS= read -r -d '' f; do
    printf '    %-46s %8s\n' "$(basename "$f")" "$(du -h "$f" | cut -f1)"
done < <(find "$OUT_DIR" -type f -name '*.apk' -print0 2>/dev/null || true)
printf '    %-46s %8s\n' "BUILD_INFO.txt" "$(du -h "$OUT_DIR/BUILD_INFO.txt" | cut -f1)"
echo
