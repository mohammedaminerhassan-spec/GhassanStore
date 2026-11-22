# Oracle Cloud Free Tier — backend deployment

This is the operator guide for running the GhassanStore backend on Oracle Cloud
Always Free. It records **why** each limit and flag exists, because most of them
look arbitrary until you know the free-tier numbers they were derived from.

Everything below was checked against Oracle's Always Free documentation
(2026 revision) and against this repository's Compose files.

---

## 1. What the free tier actually gives you

| Resource | Always Free allowance | Notes |
|---|---|---|
| Compute | **2 OCPU / 12 GB** (`VM.Standard.A1.Flex`, Arm64) | Reduced from 4 OCPU / 24 GB in June 2026. Most tutorials online still say 4/24. |
| AMD micro | 2 × `VM.Standard.E2.1.Micro` (1 GB) | Too small to compile Drogon; do not use for the backend. |
| Block volume | 200 GB total, boot volume minimum ~47 GB | 100 GB boot is a good split: room for images + build cache + uploads. |
| Object Storage | 20 GB | Too small for reels. Use it for **database backups**, not media. |
| Outbound transfer | 10 TB / month | Video delivery is not the bottleneck. |
| Load balancer | 1 × 10 Mbps flexible | Not needed with Cloudflare Tunnel. |

### Idle reclamation — the real rule

Oracle may reclaim an Always Free instance it considers idle. It is idle when
**all three** of these hold over a 7-day window:

- CPU utilization, 95th percentile, **< 20%**
- Network utilization **< 20%**
- Memory utilization **< 20%** (A1 shapes only)

Consequences:

1. The number is **20%, not 80%**. Reaching 80% of two cores would mean keeping
   1.6 cores busy forever — impossible for this workload, and artificial load
   generators violate the terms of service.
2. Because the conditions are joined by **AND**, crossing **one** is enough.
   Memory is the realistic one: 20% of 12 GB is **2.4 GB**, and a real backend
   (2 GB cap) plus Postgres (2 GB cap) plus Redis (512 MB) plus the OS sits
   above that without any trickery.
3. It says *may* be reclaimed. That is a policy, not a guarantee. The actual
   protection is being able to rebuild the VM in half an hour and having
   backups **off** the VM.
4. Upgrading the tenancy to Pay As You Go is widely reported to stop the idle
   reclamation and to fix "out of host capacity" errors, but Oracle does not
   promise either in writing, and PAYG bills anything above the free limits.
   Treat it as a later option, not a fix.

---

## 2. Architecture

```
Internet
   │  HTTPS (Cloudflare edge, automatic certificate)
   ▼
Cloudflare Tunnel  ── outbound-only connection, no inbound port
   │  http://nginx:80  (private Docker network)
   ▼
nginx  ──►  backend (Drogon, :8080)
              │
              ├──► redis      (cache, WS fan-out, durable reel views)
              └──► db         (Postgres 15.7, loopback-published only)
```

Nothing is published on the public NIC except SSH. `docker-compose.yml` binds
nginx to `127.0.0.1:8088` and Postgres/Redis to `127.0.0.1` as well, so a
misconfigured firewall cannot expose them.

`docker-compose.prod.yml` is a **tuning-only** override. It deliberately does
not publish ports, does not mount certificates and does not redefine `build`.
Production TLS ends at Cloudflare; running nginx on 80/443 with a local
certificate would only add renewal work to a 2-OCPU box.

---

## 3. What to upload

Deploy the **source tree**, never the working directory as-is.

| Upload | Never upload |
|---|---|
| `backend/src`, `backend/tests`, `backend/patches` | `backend/.env` (JWT, payment and mail secrets) |
| `backend/CMakeLists.txt`, `backend/Dockerfile` | `backend/fcm-service.json` (Firebase service account) |
| `backend/docker-entrypoint.sh`, `config.json.template` | `backend/uploads/` (user media) |
| `backend/docker-compose*.yml`, `backend/nginx.conf` | `backend/logs/`, `backend/build/`, `backend/config.json` |
| `backend/database/*.sql`, `migrate-prod.sh`, `backup-prod.sh` | `backend/database/backup-*.sql` |

The source is about 1.2 MB, so a `git clone --depth 1` is fine even on a slow
link. Two directories are mandatory for the image build and must not be
stripped by a hand-made tarball:

- `backend/patches/` — applied to Drogon; `COPY` cannot be optional.
- `backend/tests/` — CI builds with `--build-arg BUILD_TESTS=ON`.

Create `.env` and `fcm-service.json` **on the server** with `nano`/`scp`, never
through git.

---

## 4. Build strategy

### Phase 1 — build on the VM (recommended first)

The VM is Arm64 and the development machine is x86_64. Native builds on the VM
avoid both cross-compilation and QEMU emulation. First build is roughly 30–45
minutes on 2 OCPU; later builds reuse the Drogon/redis++ layers.

```bash
cd /opt/ghassanstore/backend
docker compose --env-file .env --profile local-db up -d --build
```

### Phase 2 — publish images (later)

`.github/workflows/deploy-oracle.yml` builds `linux/amd64,linux/arm64` and
pushes to GHCR, then deploys over SSH with a health-gated rollback. Be aware:

- It is **manual-only** (`workflow_dispatch`), and refuses a commit that has no
  successful push-triggered CI run on `main`.
- The arm64 half runs under QEMU. Expect close to the 90-minute job timeout,
  and note that private repositories consume their CI minutes for it.
- If that becomes painful, build the arm64 image on the VM and push it to GHCR
  from there: same immutable tags and rollback, no emulation, no CI minutes.

---

## 5. First-time VM setup

1. **Create the instance.** A1.Flex, 2 OCPU, 12 GB, Ubuntu 24.04, 100 GB boot
   volume, in a region close to your users (Paris / Marseille / Madrid for
   Morocco). If you get "out of host capacity", try another availability domain
   or retry later — it is a capacity message, not an account problem.
2. **Network.** In the VCN security list allow TCP 22 from your own IP only.
   Do **not** open 80/443 when using the tunnel. Oracle's Ubuntu images also
   ship host `iptables` rules that drop everything but 22; if you ever publish
   a port, both layers must be changed.
3. **Docker.** Install Docker Engine plus the Compose v2 plugin.
4. **Source.** Add a read-only deploy key to the GitHub repository, then:
   ```bash
   sudo mkdir -p /opt/ghassanstore && sudo chown "$USER" /opt/ghassanstore
   git clone --depth 1 git@github.com:<owner>/<repo>.git /opt/ghassanstore
   ```
5. **Secrets.** `cd /opt/ghassanstore/backend`, copy `.env.example` to `.env`,
   and fill at minimum:
   ```env
   DEPLOY_ENV=prod
   ORACLE_CLOUD=1
   DATABASE_URL=postgresql://ghassan:<strong>@db:5432/ghassanstore
   POSTGRES_PASSWORD=<strong>
   POSTGRES_SSLMODE=disable
   REDIS_PASSWORD=<strong>
   JWT_SECRET=<openssl rand -hex 32>
   BASE_URL=https://api.example.com/
   STORAGE_MODE=local
   BACKEND_CPUS=1.0
   ```
   `ORACLE_CLOUD=1` is not cosmetic: `main.cc` treats it as a production flag,
   so a weak or non-hex `JWT_SECRET` becomes fatal instead of a warning.
6. **Tunnel.** Create a Cloudflare Tunnel, point its public hostname at
   `http://nginx:80`, and put the token in `.env` as `TUNNEL_TOKEN`.
   ```bash
   docker compose --env-file .env --profile cloudflare-tunnel up -d
   ```
7. **Verify.**
   ```bash
   curl -fsS http://127.0.0.1:8088/api/v1/health/live
   docker compose --env-file .env ps
   ```

---

## 6. Database

Two supported layouts:

**A. Postgres on the same VM** (simplest, no cold starts, keeps the instance
genuinely busy). Started with `--profile local-db`; `schema.sql` plus
migrations 02–46 are applied automatically the first time the volume is
created. `DATABASE_URL` points at `db:5432` or `127.0.0.1:5432`.

**B. Managed Postgres** (Neon or similar). `DATABASE_URL` points at the managed
host with `sslmode=require`. Note that free managed tiers suspend after a few
minutes of inactivity, so the first request after a quiet period is slow.

Because production scripts refuse local-looking URLs by default, layout A needs
an explicit opt-in:

```bash
# migrations (from the VM, database published on loopback)
ALLOW_LOCAL_DB=1 ./database/backup-prod.sh
docker run --rm --network host --env-file .env \
  -v "$PWD/database:/migrations" postgres:15.7-alpine \
  sh /migrations/migrate-prod.sh --allow-local
```

The guard stays in place because the alternative — silently dumping or
migrating a developer database labelled "prod" — is worse than an extra flag.

`migrate-prod.sh` replays the whole numbered chain and is **not** idempotent.
Run it on an empty database only; for an existing one, reconcile migration
state first.

### Backups

`backup-prod.sh` writes `pg_dump` (custom format) and an `uploads` tarball next
to the script, then keeps the newest 14 of each. That is not disaster recovery:
copy them off the VM (Oracle Object Storage, or any rclone target). A lost boot
volume takes the local backups with it.

```cron
15 3 * * * cd /opt/ghassanstore/backend && ALLOW_LOCAL_DB=1 DATABASE_URL=... ./database/backup-prod.sh >> logs/backup.log 2>&1
30 3 * * * rclone copy /opt/ghassanstore/backend/database/backups remote:ghassanstore-backups
```

---

## 7. Operations

- **Health:** `GET /api/v1/health/live` is what Docker and the CD workflow use.
  It proves the process serves HTTP, not that Groq/FCM/PayPal/Resend work.
- **Disk:** images, build cache, `uploads/` and local backups all share the boot
  volume. Watch `df -h`; prune with
  `docker system prune -af --filter until=168h` monthly.
- **Logs:** Docker log rotation is already capped at 10 MB × 3 per service.
- **Monitoring:** an external pinger (healthchecks.io or similar) plus
  `docker compose ps` is enough before launch. Oracle's own Monitoring agent is
  optional and costs RAM.
- **CPU budget:** the backend is capped at 1.0 OCPU, Postgres at 0.75, Redis at
  0.25, nginx at 0.25, pgbouncer at 0.1. These are ceilings, not reservations.
- **Password hashing:** 600k PBKDF2 iterations costs roughly a third of a second
  of one core per login. Do not lower it to make logins feel faster; it is the
  only brake on offline cracking.

---

## 8. Troubleshooting

| Symptom | Cause | Fix |
|---|---|---|
| `out of host capacity` | No A1 capacity in that AD | Retry later, try another AD, or upgrade to PAYG |
| `docker build` fails at `COPY patches/...` | Source tree was trimmed | Restore `backend/patches/` and `backend/tests/` |
| Backend healthy, app cannot reach it | Tunnel not running, or nginx restarted before backend | `docker compose --profile cloudflare-tunnel up -d`, then restart nginx |
| Uploads answer `storage_unavailable` | Bind-mounted `uploads/` owned by root | The entrypoint fixes ownership; check its log line |
| `permission denied (publickey)` | Wrong key or wrong user | Ubuntu images use `ubuntu`, not `root` |
| Compose: `duplicate container name` | Two files define the same tunnel service | Use only the service names in `docker-compose.yml` |

---

## 9. What changed in this repository for Oracle

- `docker-compose.yml`: CPU ceilings re-sized for 2 OCPU (backend 1.0, Postgres
  0.75, Redis 0.25, nginx 0.25, pgbouncer 0.1). The previous sum assumed four
  cores.
- `docker-compose.prod.yml`: rewritten as a tuning-only override. Removed
  `build: false` (invalid in Compose v2), the 80/443 publish with a missing
  `./certs` mount, and the duplicate `cloudflare-tunnel` service that shared a
  `container_name` with the base `cloudflare` service.
- `database/migrate-prod.sh`, `database/backup-prod.sh`: added explicit
  `--allow-local` / `ALLOW_LOCAL_DB=1` opt-in for the single-VM layout. The
  fail-closed default is unchanged.
- `.env.example`: added `ORACLE_CLOUD`, `BACKEND_CPUS=1.0`, `STORAGE_MODE=local`,
  `POSTGRES_SSLMODE=disable` guidance, `READ_THREADS=4`.
- `.github/workflows/deploy-oracle.yml`: removed the dead `workflow_run` trigger
  and the `ORACLE_DEPLOY_ENABLED` branch that could never run (the packaging job
  only runs on manual dispatch). Deployment is explicitly manual-only.
- `backend/Dockerfile`: documented the two mandatory build-context directories
  and the 2-OCPU build parallelism.
