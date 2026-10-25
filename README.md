# GhassanStore — High-Performance Social Commerce Platform

[![Backend](https://img.shields.io/badge/Backend-C%2B%2B20%20%7C%20Drogon-00599C?logo=cplusplus)](https://drogon.org)
[![Android](https://img.shields.io/badge/Mobile-Android%20%7C%20Kotlin%20%7C%20Jetpack%20Compose-3DDC84?logo=android)](https://developer.android.com)
[![Database](https://img.shields.io/badge/Database-PostgreSQL%20%7C%20Redis-4169E1?logo=postgresql)](https://www.postgresql.org)
[![CI](https://img.shields.io/badge/CI-GitHub%20Actions-2088FF?logo=githubactions)](./.github/workflows)

**GhassanStore** is a full-stack social commerce ecosystem: a high-performance e-commerce catalog merged with a vertical-video Reels feed, real-time chat (WebSocket), voice/video calls (Agora RTC), and an AI assistant/moderation layer (Groq). It is engineered to run on very small cloud VMs — the reference deployment is an **Oracle Cloud Free Tier** instance (1–2 OCPU, ~2 GB RAM) — while keeping latency, memory and CPU flat under load.

## System Architecture

```
                  +----------------------------------------+
                  |        Android Client (Kotlin)         |
                  | Jetpack Compose | Room | Media3 | Hilt |
                  +-------------------+--------------------+
                                      | HTTPS / WSS
                                      v
                  +----------------------------------------+
                  |       Nginx Edge Reverse Proxy         |
                  +-------------------+--------------------+
                                      v
                  +----------------------------------------+
                  |   Backend (C++20, Drogon/Trantor)      |
                  |  Fast path on event loop (cache hits)  |
                  |  15 worker pools + admission control   |
                  +----+--------------+-------------+-----+
                       v              v             v
                 +----------+  +-----------+  +-----------+
                 | PostgreSQL|  |  Redis 7  |  | S3 object |
                 |  (Neon)   |  | (L2 + WS |  |  storage  |
                 +----------+  |  pub/sub) |  +-----------+
                               +-----------+
```

## What Makes It Fast (Backend Engineering)

The backend is written in modern C++20 on the Drogon asynchronous framework. Every design decision targets one goal: **serve each request with the least CPU, memory and I/O possible** on a tiny machine.

- **Two-tier caching.** L1 is an in-process, 16-shard LRU cache (`utils/Cache`). Values are stored as `shared_ptr<const string>`, so a cache hit serves a 40 KB feed payload with **zero copies**. L2 is Redis, used as the shared tier, WebSocket pub/sub and the durable reel-view batch ledger, with an integrated circuit breaker and health-epoch tracking.
- **Fast path on the event loop.** Requests answerable from L1 are served directly on the Drogon I/O thread (`serveFastOrOffload`) without ever occupying a worker-pool thread or a database connection.
- **Request coalescing (singleflight).** Concurrent identical reads (e.g. 200 users loading the same feed page) collapse into **one** database query and one payload (`utils/Coalescer`), with a `FlightGuard` so followers can never be stranded.
- **Admission control (`utils/Governor`).** Every route declares a work class — Light (256), Normal (64), Heavy (4), Bulk (1) concurrent budgets by default. Requests over budget are refused in microseconds with 503 + `Retry-After`, which keeps resident memory and p99 flat under overload instead of growing a queue.
- **15 dedicated worker pools** (`utils/WorkerPools`) with per-pool bounded queues, an aggregate thread budget derived from the cgroup CPU quota, and graceful drain on shutdown.
- **Zero-waste logging.** A buffered stdout sink (32 KB chunks) plus a flood guard that suppresses repeated identical log lines, so logging never dominates the syscall budget under load.
- **Batched database pruning.** Expiry deletes run in bounded batches with pauses, avoiding long transactions and WAL spikes on the small instance.
- **Versioned cache keys.** Product/reel caches are namespaced by version counters; a write bumps the version and invalidates the namespace logically — no cross-shard flush needed.

Throughput, cache hit ratios, fast-path share and Governor rejections are observable live via the `/metrics` endpoint, and `backend/load-test.sh` reproduces the numbers on any machine.

## Backend Subsystems

| Area | Highlights |
|---|---|
| **Auth** (`AuthController`) | JWT HS256 access (15 min) + refresh (7 d), PBKDF2-SHA256 password hashing (600k iterations), timing-equalized login (dummy hash for unknown accounts), verified-email flows |
| **Products** (`ProductController`) | Cursor-paginated catalogue, packed pagination cache entries, LIKE-escaped search, AI-generated product copy (Groq) |
| **Reels** (`ReelController`) | Public/merchant feeds with cursor pagination, durable + idempotent view counting (Redis debounce ledger → PostgreSQL batches), moderation frames |
| **Chat** (`ChatWsController`) | Sharded WebSocket connection registry, message idempotency, conversation sequence cursors, media messages, FCM push fallback |
| **Payments** (`PaymentController`) | PayPal subscriptions + webhooks with refund integrity constraints |
| **Media** (`MediaController`) | Direct-to-object-store uploads via presigned URLs (the backend never receives media bytes), quota + orphan-purge lifecycle (`utils/MediaCleanup`) |
| **AI & Moderation** | Separate assistant/moderation Groq budgets, async moderation runner with claim leases |
| **Ops** | `/health`, `/metrics`, analytics dashboard aggregates, scheduled maintenance jobs |

## Database

PostgreSQL (Neon) with a single base schema (`backend/database/schema.sql`) plus **45 numbered, idempotent migrations** (`02_hardening.sql` … `45_durable_reel_view_batches.sql`) applied by `backend/database/migrate-prod.sh`, with `schema_migrations` as the version ledger and rollback support. Hardening migrations cover money types, constraint checks, partial and covering indexes, denormalized counters with triggers, and FTS backfill.

## Android Client

A 100% native Kotlin application using **Clean Architecture + MVVM**:

- **UI:** Jetpack Compose, Material 3, VerticalPager reels feed, shimmer placeholders, theme system
- **Data:** Room offline-first cache with cursor pagination, Retrofit + Moshi, OkHttp WebSocket layer with sync engine, Coil (`AsyncImage`) with sized requests
- **Media:** Media3 ExoPlayer with `ReelPlayerBudget` — a semaphore capping simultaneous active players (3) to prevent decoder exhaustion on mid-range devices
- **DI & tooling:** Dagger Hilt, R8/ProGuard rules, Room schema export, Firebase (FCM) messaging

The app is built to be battery- and memory-friendly: bounded player count, sized image requests, and no polling (WebSocket + push driven).

## Deployment

- `backend/docker-compose.yml` — backend + Redis + Nginx, tuned limits (CPU/memory caps, mimalloc, thread counts)
- `backend/.env.example` — the full, documented environment template (**no real credentials are stored in this repository**)
- `backend/database/migrate-prod.sh` — production migrations with safety guards
- `docs/deploy` — deployment notes
- Reference sizing: 1.5 CPU / 2 GB RAM container; DB pool, worker threads and Governor budgets are all env-configurable

## CI/CD (`.github/workflows`)

- **ci.yml:** workflow/action lint (actionlint), shell syntax checks, Android compile + unit tests, backend Docker build, unit tests and integration tests against real Redis/PostgreSQL services, load-test smoke
- **deploy-oracle.yml:** production deployment pipeline to Oracle Cloud

## Configuration & Secrets

All configuration is environment-driven; copy `backend/.env.example` to `backend/.env` and fill in your own values (JWT secret must be 64 hex chars — `openssl rand -hex 32`; the server refuses weak/missing secrets in production). Google services (`google-services.json`) are **not** committed; CI uses a syntactic placeholder only.

## Repository Layout

```
├── app/                      # Android client (Kotlin, Jetpack Compose)
│   └── src/main/java/com/example/
│       ├── app/  core/  data/  domain/  ui/
├── backend/
│   ├── src/
│   │   ├── controllers/      # HTTP + WebSocket controllers
│   │   ├── services/         # Auth, Password, FCM, Groq, Agora, Email
│   │   ├── utils/            # Cache, Coalescer, Governor, WorkerPools, ...
│   │   └── main.cc
│   ├── database/             # schema.sql + 45 migrations + scripts
│   ├── tests/                # runtime smoke + integration tests
│   ├── Dockerfile / docker-compose.yml / nginx.conf
├── docs/deploy/              # deployment documentation
└── .github/workflows/        # CI + Oracle deploy pipelines
```

## Security Notes

- JWT verification uses constant-time HMAC comparison and cleans secret material from memory
- Password hashing: PBKDF2-SHA256, 600k iterations (OWASP-aligned), with transparent rehash-on-login for older hashes
- Login is timing-equalized (unknown accounts burn the same PBKDF2 cost as wrong passwords)
- Content moderation pipeline for products, reels and chat media
- Production startup refuses weak JWT secrets, unsupported storage modes and mismatched FCM credentials

## License

See [LICENSE](./LICENSE).
