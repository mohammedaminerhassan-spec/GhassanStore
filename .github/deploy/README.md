# Deploy map — Ghassanstore

## Today (active): local + Cloudflare tunnel

`docker compose up` in `backend/` + `cloudflared` tunnel. Debug Android points
at the tunnel URL (`gradle.properties` → `DEBUG_BASE_URL`). Nothing here changes.

## Tomorrow (dormant files, ready when you are)

| Path | What | State |
|---|---|---|
| `deploy/oracle/docker-compose.oracle.yml` | Prod overlay for Ampere A1 (GHCR image, volumes, caps) | ✅ ready, unused |
| `deploy/oracle/cloud-init.yaml` | VM bootstrap (docker, UFW, fail2ban) | ✅ ready, unused |
| `deploy/oracle/oracle-setup.md` | One-time setup guide (account → backups) | ✅ ready |
| `.github/workflows/cd-backend.yml` | Build multi-arch → GHCR → SSH rollout + migrate | 💤 `workflow_dispatch` only |
| `.github/workflows/cd-android.yml` | Signed AAB → Play track | 💤 `workflow_dispatch` only |
| `backend/database/migrate-prod.sh` | Backup-first prod migrations | ✅ usable today (Neon!) |
| `docs/NEON_MIGRATION.md` | Apply 05/06 to current Neon | 🔥 do this now |

Blocked on (not code): Oracle account + bank card, GH Secrets, Play Console access.
