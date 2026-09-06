# Oracle Cloud Free Tier setup — Ghassanstore (one-time, ~1 hour)

> **Prerequisite you don't have yet:** Oracle account (needs a bank card for
> verification — no charge on Free Tier). Everything below waits for that.
> Until then the project keeps running locally via Cloudflare + compose.

## 1. Account + network (console)

1. Sign up Oracle Cloud Free Tier → compartment `ghassanstore`.
2. VCN `ghassan-vcn` (10.0.0.0/16) + public subnet + Internet Gateway + route.
3. Security list: ingress **22** (your IP only), **80**, **443** (0.0.0.0/0).

## 2. VM (Compute → Create instance)

- Image: **Ubuntu 24.04 minimal**, Shape: **Ampere A1** (2 OCPU / 12GB).
- Paste `deploy/oracle/cloud-init.yaml` as initialization script.
- Add your **public** SSH key. Note the public IP.

## 3. Block Volume (50GB free)

1. Create 50GB volume in the same AD → attach to the VM (iSCSI).
2. On the VM:
   ```sh
   sudo mkfs.ext4 /dev/sdb   # check the device name first with lsblk!
   echo '/dev/sdb /mnt ext4 defaults 0 2' | sudo tee -a /etc/fstab
   sudo mount -a
   sudo mkdir -p /mnt/pgdata /mnt/uploads /mnt/logs
   sudo chown -R 999:999 /mnt/pgdata
   ```

## 4. App checkout + secrets (on the VM, once)

```sh
cd /home/ubuntu/ghassanstore
# copy ONLY the compose overlay + nginx + database + entrypoint (no secrets in git!):
# git clone <repo> .   (or scp the 4 paths like cd-backend.yml does)
nano .env   # paste values — template:
```

`.env` template (fill from your local `.env`, then ROTATE the dev passwords):

```sh
ENV=prod
POSTGRES_PASSWORD=<64-hex-NEW>
REDIS_PASSWORD=<64-hex-NEW>
DATABASE_URL=postgresql://ghassan:<POSTGRES_PASSWORD>@db:5432/ghassanstore
JWT_SECRET=<64-hex-NEW, openssl rand -hex 32>
GEMINI_API_KEY=...
GROQ_API_KEY=...
AGORA_APP_ID=... AGORA_APP_CERTIFICATE=...
FCM_PROJECT_ID=ghassanstore-1c431
FCM_SERVICE_ACCOUNT_JSON='<single-line-json>'
PAYPAL_CLIENT_ID=... PAYPAL_SECRET=... PAYPAL_MODE=live PAYPAL_WEBHOOK_ID=...
FACEBOOK_APP_ID=... FACEBOOK_APP_SECRET=...
GOOGLE_CLIENT_ID=...
BASE_URL=https://api.ghassanstore.ma
```

## 5. First boot (order matters)

```sh
export BACKEND_IMAGE=ghcr.io/<owner>/ghassanstore-backend:<tag>  # from a CD run
docker compose -f deploy/oracle/docker-compose.oracle.yml up -d db
sleep 15
DATABASE_URL="postgresql://ghassan:<PW>@localhost:5432/ghassanstore" \
  ./backend/database/migrate-prod.sh   # backup-first, idempotent
docker compose -f deploy/oracle/docker-compose.oracle.yml up -d
curl -fsS http://localhost:8088/api/v1/health/ready
```

## 6. Edge (TLS) — pick one

- **A (recommended):** Cloudflare Tunnel `cloudflared` on the VM pointing to
  `http://localhost:8088` + DNS `api.ghassanstore.ma` (TLS+HSTS at Cloudflare).
- **B:** Nginx + certbot on the VM (needs ports 80/443 + DNS first).

## 7. Backups (weekly cron on the VM)

```sh
(crontab -l; echo "0 3 * * 0 pg_dump \"postgresql://ghassan:PASS@localhost:5432/ghassanstore\" | gzip > /mnt/logs/pg-\$(date +\%F).sql.gz") | crontab -
```

## 8. Activate CD (only now)

1. Repo Settings → Secrets: `ORACLE_SSH_HOST/USER/KEY/DEPLOY_DIR` (+ Play secrets).
2. Actions → `CD Backend` → Run workflow → type `true`.
3. Same for `CD Android` when the store listing is ready.
