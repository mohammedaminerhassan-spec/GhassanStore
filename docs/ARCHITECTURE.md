# GhassanStore — Architecture

> Single source of truth for the system design. Update this file whenever a
> decision in §9 (Decision Log) changes.

**Stack:** C++20 / Drogon 1.9.13 (backend) · Kotlin / Jetpack Compose (Android) ·
PostgreSQL 15 · Redis 7 · Docker · Nginx · Cloudflare Tunnel · Oracle Cloud Free Tier

---

## 1. System Topology

```
                     ┌─────────────────────────────────────────────┐
  Android App  ──────┤  Cloudflare Tunnel (cloudflared)            │
  (Kotlin/Compose)   └───────────────────┬─────────────────────────┘
                                         │
                    ┌────────────────────▼────────────────────┐
                    │  Nginx :80 (in-container)               │
                    │  TLS · HTTP/2 · gzip · rate-limit       │
                    │  body-limit 64M (16M /media/upload)     │
                    └────────────────────┬────────────────────┘
                                         │
      ┌──────────────────────────────────▼──────────────────────────────────┐
      │  Drogon backend :8080                                               │
      │  N io-loops (DROGON_THREADS = OCPU)                                 │
      │                                                                     │
      │  controllers ──► services ──► orm / cache                           │
      │       │              │              │                               │
      │       ▼              ▼              ▼                               │
      │  ┌─────────────────────────┐   ┌────────────┐   ┌────────────────┐  │
      │  │ 7 bounded worker pools │   │ LRU L1     │   │ Postgres 15    │  │
      │  │ (in-process, fastest)   │   │ (16 shards)│   │ (Drogon ORM)   │  │
      │  └───────────┬─────────────┘   └─────┬──────┘   └───────▲────────┘  │
      └──────────────┼───────────────────────┼──────────────────┼───────────┘
                     │                       │                  │
                     ▼                       ▼                  │
      ┌──────────────────────────────────────────────────┐      │
      │  Redis 7                                          │      │
      │  • L2 cache (version-keyed)                       │      │
      │  • durable job queue (LPUSH/BRPOP)                ├──────┘
      │  • pub/sub (invalidation, WS fan-out)             │
      └──────────────────────────────────────────────────┘
                     │
                     ▼
      External: FCM · Gemini · Groq · Agora · PayPal · Google/Facebook OAuth
```

---

## 2. Backend Architecture

### 2.1 Layers

| Layer | Location | Rule |
|---|---|---|
| Controllers | `backend/src/controllers/` | HTTP only: parse → validate → delegate. **No SQL in controllers.** |
| Services | `backend/src/services/` | Business logic, transactions, external calls (FCM, Gemini, Groq, PayPal, Agora). |
| ORM / DB | Drogon `orm::DbClient` | All queries via ORM or parameterized SQL. Migrations in `database/*.sql`, ordered, recorded in `schema_migrations`. |
| Utils | `backend/src/utils/` | Worker pools, offload helpers, cache, JWT, HTTP client — stateless where possible. |

### 2.2 Threading model

1. **io-loops never block.** Every blocking operation (DB, external HTTP, file
   I/O, CPU-heavy work) is offloaded through `utils/RequestOffload.h`:
   - `offloadResponse()` → async response
   - `offloadCallback()` → fire-and-forget with callback
   - `offloadShared()` → `weak_ptr` owner guard (no use-after-free)
2. **Saturation policy:** full queue ⇒ **HTTP 503 + `Retry-After: 2`** (never
   unbounded growth, never io-loop stall).
3. **7 named pools** (`utils/WorkerPools.h`), each with thread count + bounded
   capacity (env-tunable, clamped):

   | Pool | Purpose | Default cap |
   |---|---|---|
   | `critical` | auth, payments | 1024 |
   | `cpu` | hashing, JSON, moderation | 512 |
   | `ai` | Gemini/Groq calls | 128 |
   | `notification` | FCM fan-out | 2048 |
   | `media` | uploads, thumbnails | 256 |
   | `webhook` | PayPal webhooks | 1024 |
   | `analytics` | event ingestion | 1000 |

4. Periodic jobs via Drogon `runEvery()` (e.g. `main.cc:253` → WS/auth token
   cleanup every 300 s), heavy sweeps pushed to `analyticsPool`.

### 2.3 Queue design (decision §9-1)

- **Fast path = in-process bounded MPMC queue** (`AsyncWorker`): zero
  serialization, zero network hop — the "lightning" path.
- **Durable path = Redis `LPUSH`/`BRPOP`** for jobs that must survive a
  process restart (payment webhooks, notification batches, media post-processing).
  One consumer loop per pool category; retries with bounded attempts; failed
  jobs → dead-letter list `dlq:<type>`.
- **No Kafka/RabbitMQ/NATS** — unjustified weight on free tier.
- Observability: queue depth + saturation counters exposed at `GET /metrics`.

### 2.4 Memory discipline (zero-leak rules)

1. **No raw `new`/`delete` anywhere** — enforced by review + CI grep. RAII only.
2. Globals are `std::shared_ptr` created with `make_shared`; services hold
   collaborators as `unique_ptr`.
3. Callbacks crossing threads capture `weak_ptr` owners (`RequestOffload.h`).
4. **Every cache is bounded**: LRU (16 shards) in front of Redis L2;
   `ai_cache`, ban cache — all with TTL/eviction.
5. WebSocket connection maps **must erase on disconnect**; periodic sweep
   (`ChatWsController::periodicCleanup()`, every 300 s) is a backstop, not the
   primary mechanism.
6. No `shared_ptr` cycles: parent→child `shared_ptr`, child→parent `weak_ptr`.
7. Build with **`-fsanitize=address,undefined`** job in CI (ASAN/UBSAN CMake
   presets); Release uses `-O3 -flto` + `--gc-sections`.
8. `USE_MIMALLOC=ON` for ARM (Ampere) production images — allocator throughput.
9. RSS + queue depth gauges on `/metrics`; alert if RSS grows monotonically.

### 2.5 Caching

```
request ──► L1: in-process sharded LRU (bounded, ~ms)
                │ miss
                ▼
            L2: Redis (version-keyed: product:<id>:v, reel:<id>:v)
                │ miss
                ▼
            Postgres ──► populate L2 ──► populate L1
```

Invalidation: bump the version key on write (all writers already do this via
`getProductVersion`/`getReelVersion`). No hard-coded TTLs as the only
invalidation mechanism.

### 2.6 Database

- PostgreSQL 15, pool size `DB_CONNS` (clamped 1–50) — **must be ≤
  `max_connections` ÷ app replicas**.
- Migrations: `database/02_*.sql … 10_*.sql`, applied in order, backup-first
  (`migrate-prod.sh`), tracked in `schema_migrations`.
- Money: `NUMERIC(12,2)` (migration `08_money_type.sql`) — never float.
- Free-tier tuning: `shared_buffers = 25% RAM`, `effective_cache_size = 50% RAM`,
  `work_mem` modest (sorts spill), `effective_io_concurrency` for cloud disks.
- Reads that are hot and derivable (feed, trending) go through the cache layer,
  not repeated table scans.

### 2.7 API conventions

- **Single namespace `/api/v1/...`.** Legacy `/api/ai/...` aliases are
  deprecated (§9-4): marked, logged, removed after one release.
- Every response carries `X-Request-ID`; the same ID appears in server logs
  (correlation end-to-end).
- Errors: uniform envelope `{ "error": <code>, "message": <human>, "request_id": ... }`.
- Auth: JWT access + refresh rotation (`refresh_tokens` table), push-token
  registration via `POST /api/v1/auth/push/register`.
- Idempotency: payment and order state transitions are guarded server-side.

### 2.8 Merchant dashboard — `GET /api/v1/analytics/overview`

`AnalyticsController::overview` (per-merchant, JWT-scoped, `analyticsPool`,
LRU-cached 60 s per merchant+period, `X-Cache: HIT|MISS`).

- `?period=day|week|month|year` → hourly / daily / daily / monthly buckets,
  zero-filled via `generate_series` + `LEFT JOIN` (single series query).
- `event_type` is normalized with `lower()` at read time **and** at write time
  (`feed/signal` + `analytics/track` insert `lower($2)`) — the old
  `view`/`VIEW` case split is fixed going forward.
- Queries: (1) series + current totals, (2) previous equal-length window
  (growth %), (3) top-5 products by views, (4) catalog counts + currency.
  Events are attributed via `JOIN products` (no `merchant_id` column on
  `analytics_events`); `11_analytics_dashboard.sql` adds the `event_at` index
  for range scans.
- Response: `{period, generated_at, totals{views,clicks,favorites,orders,
  revenue,currency,products,active_products,new_products},
  rates{ctr,conversion}, growth{views,clicks,favorites,orders,revenue},
  series[{date,views,clicks,favorites,orders,revenue}], top_products[...]}`.
- Android: `AiApiService.getDashboardOverview` →
  `DashboardAnalyticsRepository` → `DashboardViewModel` (reloads on period
  change and throttled-refresh on `AnalyticsWebSocketClient.liveEvents`) →
  `DashboardScreen` renders real KPI cards with growth badges, real Canvas
  series, CTR/conversion insights, and a top-products rail. Legacy
  `GET /api/v1/ai/analytics/report` is kept for the AI screens.

---

## 3. Deployment — Oracle Cloud Free Tier

### 3.1 Instance

| Choice | Spec | When |
|---|---|---|
| **`VM.Standard.A1.Flex` (Ampere ARM)** | up to 4 OCPU / 24 GB — always-free | **primary target** |
| `VM.Standard.E2.1.Micro` (x64) | 1 OCPU / 1 GB | fallback only |

- Images are multi-arch (`linux/amd64,arm64`) — `cd-backend.yml` already builds both.
- Bootstrap: `.github/deploy/oracle/cloud-init.yaml` (Docker, UFW, fail2ban).

### 3.2 On-VM layout

```
Oracle A1 VM
├── nginx          (127.0.0.1:8088 → TLS termination via tunnel)
├── backend ×2     (compose replicas, 2 GB / 2 CPU each limit)
├── postgres 15    (local-db profile, tuned, bound to 127.0.0.1)
├── redis 7        (requirepass, maxmemory 256mb allkeys-lru)
├── cloudflared    (tunnel → nginx)
└── cron           (backup-prod.sh daily, log rotation)
```

- Swap **off**; container memory limits sized to VM RAM with headroom for
  Postgres `shared_buffers`.
- Backups: `database/backup-prod.sh` → off-VM storage, weekly restore drill.

### 3.3 Capacity envelope

Drogon on 4 OCPU serves thousands of RPS on JSON endpoints; Postgres on the
same VM is the realistic bottleneck, mitigated by the two-tier cache.
Design target: **5–20k DAU** on always-free resources.

---

## 4. Android Architecture

### 4.1 Layers (single module today, packages enforce boundaries)

```
ui/ (Compose screens, ViewModels, navigation)
  └── StateFlow<UiState>  ◄── events ──  Screen
        ▲
domain/ (use cases, repository interfaces, models)     ← pure Kotlin, no Android
        ▲
data/  (Retrofit services, DTOs, Room, WebSocket, FCM, WorkManager)
        ▲
core/  (di, network, security, localization, util)
```

**Unidirectional data flow:** Screen collects `StateFlow<UiState>`; user events
flow down through use cases; repositories expose `Flow`/suspend results.

### 4.2 Key subsystems

| Subsystem | Implementation |
|---|---|
| DI | Hilt (`@HiltAndroidApp`), modules in `core/di/` |
| Networking | Retrofit + OkHttp + Moshi; **token refresh Authenticator** (mutex, 30 s fail-fast, recursion guard); separate `refresh_client` and `ws_client` |
| Offline | Room = source of truth + `RemoteMediator` (Paging 3); `SyncWorker` via WorkManager |
| Realtime | `ChatWebSocketClient` / `AnalyticsWebSocketClient` (generation-based backoff reconnect) |
| Images | Coil 3 — custom fetcher resolving relative URLs + injecting `Bearer` for `/media/private/` |
| Push | FCM → 4 channels (calls, follows, messages, social) → deep links (`DeepLinkManager`) |
| Calls | Agora RTC + `CallSignaling` over WS |

### 4.3 Leak policy (enforced in review)

1. **No static `Context`/`Activity` references** — only `@ApplicationContext`.
2. **No process-lifetime coroutines holding state**: every `CoroutineScope`
   (e.g. `ApplicationScope`, `CallSessionManager`) has an owner and is
   cancelled on logout/teardown.
3. **No static `MediaPlayer`/`ExoPlayer`**: `VoicePlayerManager` and
   `ExoPlayerManager` must release on `onCleared()`/scope cancellation.
4. `ExoPlayerCache` `SimpleCache` stays bounded; Coil
   `strongReferencesEnabled(false)` + generous disk cache.
5. LeakCanary on debug builds — zero accepted leaks at release cut.

### 4.4 Performance rules

- Compose: immutable UI models (`@Immutable`), `collectAsStateWithLifecycle`,
  no allocations in composition hot paths.
- Paging 3 everywhere lists can grow (products, reels, comments, orders).
- R8 full mode + baseline profile for cold start.
- Build variants: debug (ngrok/localhost guard enforced by Gradle) vs release
  (`https://api.ghassanstore.ma/`), signing from `secrets.properties`.

### 4.5 UI/UX principles

- Material 3, dynamic color; **RTL-first** — Arabic primary, FR/EN via
  `core/localization` (all strings through `AppStrings`).
- Every async surface has four states: skeleton → content → empty → error,
  plus persistent `OfflineBanner`.
- Accessibility: 48dp targets, `contentDescription` on all iconography,
  TalkBack pass on auth + checkout flows.
- Dark theme is a first-class variant, not an afterthought.

### 4.6 Modularization (planned — §9-5)

```
:app
:core:designsystem   :core:network   :core:data   :core:domain
:feature:auth   :feature:shop   :feature:reels   :feature:chat
:feature:seller :feature:orders :feature:settings
```

Do this when build times or merge conflicts force it — not before.

---

## 5. Quality Gates (CI — `.github/workflows/ci.yml`)

| Job | Gate |
|---|---|
| `android-lint` | `lintDebug` + `lintVitalRelease` |
| `android-test` | unit tests (Robolectric/Roborazzi screenshots) |
| `android-build` | debug APK + release AAB, ephemeral keystore |
| `backend-sanitize` | secret scan, **ASAN build**, Release build |
| `backend-tidy` | clang-tidy |
| `security-scan` | Gitleaks (full history) + Trivy (FS + image) |

Release rule: **no build with a debug/localhost/ngrok BASE_URL**
(`build.gradle.kts` guard task refuses it).

---

## 6. Security Baseline

- JWT secret must be 64-hex in prod (`ENV=prod`); dev fallback only in dev.
- CORS allow-list: `ghassanstore.ma` / `api.ghassanstore.ma` in prod.
- Security headers on every response: `X-Content-Type-Options`, `X-Frame-Options`.
- Secrets live in `.env` (gitignored) + CI secrets; `ci.yml` fails if tracked.
- Rate limiting at nginx (per-IP) + app-level token buckets for auth endpoints.
- Non-root container user; UFW + fail2ban on the VM.

---

## 7. Feature Roadmap

| # | Feature | Depends on |
|---|---|---|
| 1 | Price-drop alerts + wishlist | `notifications`, version-keyed cache |
| 2 | Offline-first cart (conflict-free sync) | WorkManager, Room |
| 3 | Seller AI copilot (descriptions, pricing) | `AiController`, Gemini |
| 4 | Delivery tracking map | `MapViewComposable`, `delivery_companies` |
| 5 | Merchant analytics dashboard ✅ DONE | `analytics_events`, live WS |
| 6 | Reviews & ratings | `products`, moderation pipeline |
| 7 | Referral / loyalty program | `payments`, `notifications` |
| 8 | Live shopping (Agora RTM + WS) | existing call + WS infra |
| 9 | PWA storefront | same `/api/v1` backend |
| 10 | QR store cards | `QrCodeUtils`, `products` |

---

## 8. Repository Conventions

- One module today (`:app`); backend follows `controllers/services/utils`.
- Commit style: `feat:` / `fix:` / `chore:` prefix (see `git log`).
- Desktop scripts (`run-server.bat` etc.) must resolve paths relative to the
  script location — no absolute machine paths.
- No binaries committed (`ngrok.exe` is a violation to remove).
- This file is updated in the same PR as any §9 decision change.

---

## 9. Decision Log

| # | Decision | Rationale |
|---|---|---|
| 1 | **Queue = in-process bounded pools + Redis durable (LPUSH/BRPOP)** | In-process path has zero serialization cost (fastest); Redis covers restart-survival for critical jobs without Kafka's weight on free tier. |
| 2 | **Postgres over NoSQL** | Relational money/orders/auth data; Drogon ORM gives type-safe queries; free tier has one strong VM — one database, done right. |
| 3 | **Redis = L2 cache + queue + pub/sub only** | Postgres stays the source of truth; Redis never authoritative for money. |
| 4 | **Single API namespace `/api/v1`; legacy `/api/ai` deprecated** | One contract per client generation; aliases logged, then removed after one release. |
| 5 | **Android stays single-module until build pain forces split** | Premature modularization costs more than it saves at current team/size. |
| 6 | **Oracle target = Ampere A1 (4 OCPU / 24 GB)** | Best always-free capacity; multi-arch images already built. |
| 7 | **No message broker (Kafka/RabbitMQ)** | Workloads fit in-process pools + Redis; ops cost unjustified. |
