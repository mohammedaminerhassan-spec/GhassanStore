# Backend runtime validation and latency benchmark

These scripts are intended for a **disposable local Docker environment or CI only**. They never apply schema changes to the production database and they do not load the production backend/.env file.

## What CI runs

1. Validates the Docker Compose YAML/interpolation and runs opt-in C++ utility tests for UTF-8 truncation, JSON parsing/writing, JWT verification, PBKDF2 hashing/verification, Governor admission/RAII release, and CircuitBreaker cooldown. The removed in-memory ReelViewBatcher is intentionally not unit-tested; its replacement is covered by the Redis/PostgreSQL integration tests.
2. Executes the production Redis Lua scripts against a real Redis service and tests the durable PostgreSQL batch protocol, duplicate replay, queue capacity reservation, migrations 43–45, moderation leases, competing workers, expired-lease recovery, stale-token fencing, and malformed-frame rejection.
3. Builds the backend Docker image and runs the C++ unit-test target in the build stage.
4. Starts a fresh PostgreSQL instance, applies database/schema.sql plus the ordered numbered migrations, seeds only ci-* fixtures, and starts the built backend with backend/.env.test.example.
5. Sweeps every HTTP route declared in controller headers. Each route records status counts, response size, mean latency and p50/p95/p99/max latency. Reads use a few repeated requests; write routes in the broad sweep are deliberately unauthenticated so that an accidentally reachable mutation cannot modify fixtures.
6. Runs dedicated authenticated workflows against disposable fixtures: auth/me, product and Reel detail, comments read, admin stats, public payment plans, follow/unfollow persistence, like/unlike persistence, call initiation/accept/end, order creation, idempotent order retry, stock accounting and buyer cancellation.
7. Verifies Reel-view deduplication and asynchronous count persistence, keyless moderation fails closed, local Agora token generation, PayPal returns an explicit unavailable result without credentials, local media upload fallback, authenticated WebSocket handshake, and the Redis-outage view counter guard.
8. Runs 100 read-only product-feed and 100 read-only Reel-feed requests at concurrency 8, then captures container resource snapshots.

Artifacts include backend-endpoint-benchmark.json, a human-readable benchmark summary, the feed-load outputs, the Redis outage report, readiness, container logs, a docker stats snapshot, and a per-second container resource timeseries (CPU, memory, network/block I/O). Use per-endpoint samples and status counts, not only the overall mean, when comparing changes.

## Run locally

From the repository root:

    docker build -f backend/Dockerfile -t ghassanstore-backend:ci --build-arg BUILD_JOBS=2 backend
    python -m pip install "psycopg[binary]==3.2.9" "redis==5.2.1" "websockets==14.2"
    bash backend/tests/run-runtime-smoke.sh ghassanstore-backend:ci

The script uses its own temporary Docker network, PostgreSQL container and Redis container, then removes those containers and the network. Ensure the local machine has Docker, Python 3.12-compatible packages, curl, and enough free RAM for the production build plus two database services. Ports 15432 and 18080 are used by default; override them with BENCH_DB_PORT and BENCH_HTTP_PORT if needed.

## Secrets and external service checks

backend/.env.test.example contains deterministic test-only values and empty third-party credentials. Its JWT/database passwords are not production secrets. Never copy it to a deployment. The run script pins the application to the disposable database and Redis services even when an optional local override is present.

For opt-in sandbox work, create backend/.env.test.local (it is gitignored) with sandbox/test credentials only. Set RUN_EXTERNAL_SANDBOX_TESTS=1 to attempt configured Groq moderation and create an uncaptured PayPal sandbox order; the local pending subscription row is then removed. This may use provider quota and must not be pointed at production credentials. By default those keys are blanked and no real provider request is made. Agora token generation itself is local signing; a placeholder app ID/certificate only tests the token-building path, not connectivity to Agora's service.

Set RUN_STORAGE_SANDBOX_TESTS=1 only with a disposable object-storage bucket and all STORAGE_UPLOAD_* values. The harness only requests a presigned URL and removes the temporary database reservation/asset row; it does not upload an object. Do not use a production bucket. Google/Firebase login, FCM delivery, email delivery, and external Neon integrations are not claimed as end-to-end successful by the default CI because each requires a dedicated test identity or provider-side fixture. Their routes are still included in the HTTP smoke sweep, and secret-less failure paths are measured where safe.

## Interpreting performance

This is a bounded CI smoke/benchmark, not a claim of production capacity. The per-route sample count is small; p95/p99 are directional. The 100-request probes only cover read-only feeds at concurrency 8. For sizing a real deployment, run a staged load test at multiple concurrency levels against production-like data, record CPU/RSS and PostgreSQL query statistics, and test restart/failure scenarios. Do not publish speed claims such as “faster than Rust Actix” unless both frameworks are measured on the same hardware, payloads, database, TLS, and concurrency.
