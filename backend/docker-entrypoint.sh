#!/bin/sh
set -e
# P0 FIX: ensure writable dirs exist even if image/volume mount is empty (USER app cannot mkdir /app)
mkdir -p /app/logs /app/uploads /app/uploads/products /app/uploads/private ./logs ./uploads ./uploads/products ./uploads/private 2>/dev/null || true
# Generate config.json from DATABASE_URL at container start — no hardcoded password in git
# Supports: postgresql://user:pass@host:port/dbname  (Neon, Oracle, local)

if [ -n "$DATABASE_URL" ]; then
  echo "[entrypoint] Generating config.json from DATABASE_URL"
  # Use python to parse URL safely
  python3 - << 'PY'
import os, json, urllib.parse
url = os.environ.get("DATABASE_URL","")
tmpl_path = "config.json.template"
out_path = "config.json"
# Defaults for local docker-compose
defaults = {"host":"db","port":5432,"dbname":"ghassanstore","user":"ghassan","passwd":os.environ.get("POSTGRES_PASSWORD", "dev_only_change_me")}
if url:
    try:
        p = urllib.parse.urlparse(url)
        if p.hostname: defaults["host"]=p.hostname
        if p.port: defaults["port"]=p.port
        if p.username: defaults["user"]=urllib.parse.unquote(p.username)
        if p.password: defaults["passwd"]=urllib.parse.unquote(p.password)
        if p.path and len(p.path)>1: defaults["dbname"]=p.path.lstrip("/")
    except Exception as e:
        print(f"[entrypoint] WARN: failed to parse DATABASE_URL: {e}")

# Load template and substitute
try:
    with open(tmpl_path) as f:
        txt = f.read()
    for k,v in defaults.items():
        txt = txt.replace("${DB_HOST}", defaults["host"]) if "${DB_HOST}" in txt else txt
    # do all at once
    txt = txt.replace("${DB_HOST}", defaults["host"]).replace("${DB_PORT}", str(defaults["port"])).replace("${DB_NAME}", defaults["dbname"]).replace("${DB_USER}", defaults["user"]).replace("${DB_PASS}", defaults["passwd"])
    with open(out_path,"w") as out:
        out.write(txt)
    print(f"[entrypoint] config.json -> host={defaults['host']} port={defaults['port']} db={defaults['dbname']} user={defaults['user']}")
except Exception as e:
    print(f"[entrypoint] ERROR generating config: {e}")
    raise
PY
else
  echo "[entrypoint] DATABASE_URL not set, using existing config.json (test mode)"
  if [ ! -f config.json ] && [ -f config.json.template ]; then
    echo "[entrypoint] Creating config.json from template with defaults"
    sed -e "s/\${DB_HOST}/db/g" -e "s/\${DB_PORT}/5432/g" -e "s/\${DB_NAME}/ghassanstore/g" -e "s/\${DB_USER}/ghassan/g" -e "s/\${DB_PASS}/${POSTGRES_PASSWORD:-dev_only_change_me}/g" config.json.template > config.json
  fi
fi

echo "[entrypoint] Starting backend..."
exec ./ghassanstore_backend
