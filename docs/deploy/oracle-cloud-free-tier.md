# Oracle Cloud Free Tier — backend CI/CD

The `Oracle Cloud backend CD` workflow builds and publishes a multi-architecture container image after a successful `CI` run on `main`. Images target both `linux/amd64` and `linux/arm64` (including Oracle Ampere A1). The image is stored in GHCR with an immutable commit-SHA tag and a moving `:main` tag; build cache, SBOM and provenance are enabled.

## GitHub configuration

Create the GitHub environment **`oracle-production`** (Settings → Environments) and add these environment secrets:

- `ORACLE_HOST`: Oracle VM IP address or DNS hostname.
- `ORACLE_USER`: SSH user that can run Docker (prefer a dedicated deploy user with narrowly scoped sudo/Docker access).
- `ORACLE_SSH_PRIVATE_KEY`: private key for that user.
- `ORACLE_KNOWN_HOSTS`: the *verified* SSH host-key line for the host. For non-default ports use the `[host]:port key-type key` format. Verify its fingerprint through a trusted Oracle-console path; do not trust an unverified `ssh-keyscan` result.

Add these repository variables (Settings → Secrets and variables → Actions → Variables):

- `ORACLE_APP_DIR`: absolute remote directory, for example `/opt/ghassanstore/backend`.
- `ORACLE_SSH_PORT`: optional; defaults to `22`.
- `ORACLE_DEPLOY_ENABLED`: set to `true` only when you want each successful main-branch CI run to deploy automatically. Leave it unset/false to publish images without touching the VM.

The workflow uses the short-lived `GITHUB_TOKEN` with package read access for the remote pull, then logs out. No long-lived GHCR personal access token is required.

## One-time Oracle VM preparation

1. Create an Oracle Cloud VM and allow inbound SSH. Install Docker Engine and a current Docker Compose v2 plugin. For a public API, prefer a Cloudflare Tunnel; otherwise configure a trusted HTTPS reverse proxy and Oracle security-list/host-firewall rules. The Compose file binds Nginx to `127.0.0.1:8088`, not directly to the public interface.
2. Create `ORACLE_APP_DIR` and prepare `ORACLE_APP_DIR/.env` on the VM **without committing or uploading it to GitHub**. At minimum it must define `DATABASE_URL` (use the intended Neon/PostgreSQL connection string), a strong `REDIS_PASSWORD`, and a cryptographically random 64-hex-character `JWT_SECRET`. Set `DEPLOY_ENV=prod`, `ORACLE_CLOUD=1`, and conservative CPU/RAM limits appropriate for the VM. The defaults in Compose cap the backend at 1.5 CPU and 2 GiB RAM; adjust them to the actual instance size rather than assuming the Free Tier can handle unbounded traffic.
3. Add the production Firebase service-account JSON to `ORACLE_APP_DIR/fcm-service.json` only if FCM is configured. The workflow creates an empty placeholder only when the file is absent; it never overwrites a real key. Keep this file private.
4. For the optional Cloudflare Tunnel service, set `TUNNEL_TOKEN` and `DEPLOY_WITH_CLOUDFLARE_TUNNEL=1` in `.env`, then configure the Cloudflare public hostname to forward to `http://nginx:80`. Do not publish port 8080 or Redis/PostgreSQL directly to the Internet. Keep the backend, uploads and Redis on the private Docker network.
5. Confirm the deployment user can run `docker` and that the database URL points to the intended non-local database. The deployment refuses SSH host keys that do not match `ORACLE_KNOWN_HOSTS`.

The workflow copies only `docker-compose.yml` and `nginx.conf` during a normal deploy. It deliberately preserves the remote `.env`, uploads, logs and Firebase credentials.

## First deployment and database migrations

Open Actions → **Oracle Cloud backend CD** → Run workflow on `main`.

- Set `deploy=true` to perform the deployment.
- Leave `apply_migrations=false` unless you have confirmed that the target database needs this migration chain.
- Set `apply_migrations=true` only for the intended initial migration run after validating the target database. This runs `backend/database/migrate-prod.sh` in a disposable PostgreSQL client container. The script makes a pre-migration `pg_dump` backup by default and fails closed for local-looking database URLs. The backup is written under `ORACLE_APP_DIR/database/backup-pre-migrate-*.sql` with owner-only permissions.

**Important:** the legacy production script applies the numbered chain as an initial setup, so do not re-run it on a database that already has these migrations applied. The checkbox defaults to false and automatic deployments never run migrations. If you are unsure which schema is deployed, inspect/backup the database and reconcile migration state before enabling it. A database restore is a separate, deliberate operator action; the workflow does not automatically restore database data.

## What a deployment does

1. Builds and publishes the source commit that passed main-branch CI for amd64 and ARM64, including build cache, SBOM and provenance.
2. SSHes only to the host whose key has been pinned in `ORACLE_KNOWN_HOSTS`.
3. Validates the Compose configuration, makes sure Redis is healthy, and pulls the exact SHA-tagged image.
4. Replaces the backend container and waits for its configured health check. If it fails and a prior image exists, it re-tags and restarts the previous image; the workflow still reports failure.
5. Restarts Nginx so it does not retain the replaced backend container IP, optionally starts the Cloudflare Tunnel profile, and prints Compose service status without printing secrets.

With `ORACLE_DEPLOY_ENABLED=true`, deployment starts automatically only after the `CI` workflow reports success for `main`. Otherwise, image publication continues but the production deploy job remains skipped. Manual dispatch is restricted to `main`.

## Operations and limits

- Keep production database backups outside the VM too; the local pre-migration backup is a safety net, not disaster recovery.
- Monitor disk usage for `uploads`, `logs`, Docker images and database backup SQL files. Define a separate off-host backup/retention policy.
- The container health check verifies process/API liveness, not every third-party provider. Google/Firebase login, FCM delivery, email, PayPal, Neon and object-storage upload still need sandbox credentials and their own end-to-end checks.
- CI benchmarks on a small disposable database are not production capacity claims. Run gradual load tests on the actual VM and watch CPU, peak RSS, Redis persistence, disk I/O and PostgreSQL latency before increasing concurrency limits.
