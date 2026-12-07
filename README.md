<img src="app/src/main/res/drawable/ghassanstore-banner.png" alt="GhassanStore — A high-performance commerce and social-commerce platform" width="100%" style="width: calc(100% + 128px); max-width: none; margin-left: -64px; margin-right: -64px; margin-top: -32px;" />

<div align="center">

# GhassanStore

**Commerce · Social Video · Real-Time Communication · AI-Assisted Merchant Workflows**

<img src="https://img.shields.io/badge/Android-API%2024--36-3DDC84?style=flat&labelColor=2B2B2B&logo=android&logoColor=white" alt="Android API 24-36" />
<img src="https://img.shields.io/badge/Kotlin-2.2.10-7F52FF?style=flat&labelColor=2B2B2B&logo=kotlin&logoColor=white" alt="Kotlin 2.2.10" />
<img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=flat&labelColor=2B2B2B&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose / Material 3" />
<img src="https://img.shields.io/badge/C%2B%2B-20%20Standard-00599C?style=flat&labelColor=2B2B2B&logo=cplusplus&logoColor=white" alt="C++20" />
<img src="https://img.shields.io/badge/Drogon-v1.9.14-20232A?style=flat&labelColor=2B2B2B" alt="Drogon v1.9.14" />
<img src="https://img.shields.io/badge/PostgreSQL-15.7-4169E1?style=flat&labelColor=2B2B2B&logo=postgresql&logoColor=white" alt="PostgreSQL 15.7" />
<br/>
<img src="https://img.shields.io/badge/Redis-7.2-DC382D?style=flat&labelColor=2B2B2B&logo=redis&logoColor=white" alt="Redis 7.2" />
<img src="https://img.shields.io/badge/Docker-Compose-2496ED?style=flat&labelColor=2B2B2B&logo=docker&logoColor=white" alt="Docker Compose" />
<img src="https://img.shields.io/badge/NGINX-1.27-009639?style=flat&labelColor=2B2B2B&logo=nginx&logoColor=white" alt="NGINX 1.27" />
<img src="https://img.shields.io/badge/Firebase-FCM%20%2B%20Auth-FFCA28?style=flat&labelColor=2B2B2B&logo=firebase&logoColor=white" alt="Firebase Auth and FCM" />
<img src="https://img.shields.io/badge/CMake-3.18%2B-064F8C?style=flat&labelColor=2B2B2B&logo=cmake&logoColor=white" alt="CMake 3.18+" />
<img src="https://img.shields.io/badge/Ubuntu-24.04-E95420?style=flat&labelColor=2B2B2B&logo=ubuntu&logoColor=white" alt="Ubuntu 24.04" />

*Nativized Android client and a C++20/Drogon service with bounded concurrency, offline-capable local data, and provider integrations isolated behind services.*

</div>

GhassanStore is a merchant marketplace with short-form vertical video (Reels), social interactions, persistent messaging, audio/video calling, orders and PayPal payments, merchant analytics, and an AI feature family — a Kotlin/Jetpack Compose Android app backed by a separately deployed C++20 service.

| Surface | Highlights |
|---|---|
| Android app | `com.example.ghassanstore` · minSdk 24 · target/compileSdk 36 · version 1.0.0 |
| Backend API | `/api/v1` · 16 controllers · 94 HTTP routes · 4 WebSocket paths |
| Server data | PostgreSQL 15.7 (managed Neon or local profile) · Redis 7.2 cache |
| Tracked codebase | 210 Kotlin files · 34 C++ sources + 47 headers · 49 SQL files |

**Contents:** [Product Scope](#product-scope) · [System Architecture](#system-architecture) · [Android Application](#android-application) · [Backend Platform](#backend-platform) · [Data Architecture](#data-architecture) · [Integrations](#ai-and-external-integrations) · [Security](#security-and-reliability) · [Infrastructure](#infrastructure-topology) · [Technology Stack](#technology-stack) · [Repository Structure](#repository-structure) · [Testing](#testing-and-quality) · [License](#license)

---

## Product Scope

| Area | Capabilities |
|---|---|
| Commerce | Catalog and product details, categories, merchant profiles, barcode/QR lookup, favorites, product management, orders |
| Merchant workspace | Dashboard and marketplace analytics, content management, subscription tiers, PayPal billing |
| Social video | Vertical Reels feed, Reel editor, upload tracking, views/likes/comments, follower graph, moderation queue |
| Messaging | Conversations, text/voice/file/product/location messages, typing state, read receipts, presence, idempotent sends |
| Live communication | Voice/video calls, incoming-call overlay + foreground service, call signaling, backend-issued Agora tokens |
| Notifications | In-app notifications, FCM push (messages, follows, social, incoming calls), deep links |
| AI features | Assistant chat, product/image analysis, semantic search, recommendations, feed ranking, sales coach, price range, smart notifications, moderation |
| Payments & identity | PayPal create/capture/subscriptions/webhooks · email, Google/Facebook (via Firebase Auth), phone-OTP recovery, email verification, JWT access/refresh |

Provider-backed capabilities require the corresponding backend credentials; see [Integrations](#ai-and-external-integrations).

---

## System Architecture

```mermaid
flowchart TB
    subgraph CLIENT["Android application"]
        UI["Jetpack Compose UI<br/>32 NavHost destinations"]
        VM["ViewModels + ShopRepository facade"]
        DOMAIN["Domain contracts + use cases"]
        STORES["Stores: auth / products / reels / social / messaging / media / sync"]
        ROOM[("Room v20<br/>on-device database")]
        REST["Retrofit / OkHttp<br/>4 configured clients"]
        WS1["WebSocket chat<br/>/api/v1/ws/chat"]
        WS2["WebSocket calls<br/>/v1/ws"]
        MEDIA["Media3 + CameraX · Coil 3"]
        PUSH["Firebase Cloud Messaging"]
        UI --> VM --> DOMAIN --> STORES
        VM --> STORES
        STORES <--> ROOM
        STORES --> REST
        STORES --> WS1
        MEDIA --> STORES
        PUSH --> VM
    end

    subgraph EDGE["Edge / ingress"]
        TUNNEL["Cloudflare Tunnel or ngrok<br/>(optional Compose profiles)"]
        NGINX["NGINX 1.27<br/>proxy, limits, cache, headers"]
        TUNNEL --> NGINX
    end

    subgraph API["C++ backend (Drogon / Trantor)"]
        CTRL["16 controllers<br/>94 HTTP + 4 WS paths"]
        SVC["Services: auth, passwords, FCM, Groq, Agora tokens, email"]
        POOLS["15 worker pools + Governor<br/>admission, coalescing, circuit breakers"]
        CACHE["In-process LRU cache<br/>+ optional Redis L2"]
        JOBS["Periodic jobs: cleanups, reel-view flush,<br/>moderation recovery, memory trim"]
        CTRL --> SVC
        CTRL --> POOLS
        SVC --> POOLS
        POOLS --> CACHE
        JOBS --> CTRL
    end

    subgraph STORE["Persistence"]
        PG[("PostgreSQL 15.7<br/>schema.sql + migrations 02-48")]
        REDIS[("Redis 7.2<br/>cache L2, pub/sub, view pipeline")]
        S3[("S3-compatible storage<br/>optional presigned upload")]
    end

    subgraph EXT["External providers"]
        GROQ["Groq API"]
        FIRE["Firebase / Google / Facebook verification"]
        PAYPAL["PayPal REST"]
        RESEND["Resend email"]
        AGORA["Agora RTC media plane"]
    end

    REST --> TUNNEL
    WS1 --> TUNNEL
    WS2 --> TUNNEL
    NGINX --> CTRL
    SVC --> PG
    POOLS --> PG
    CACHE <--> REDIS
    SVC --> GROQ
    SVC --> FIRE
    SVC --> PAYPAL
    SVC --> RESEND
    SVC -. "token signed locally" .-> AGORA
    MEDIA -. "presigned PUT (optional)" .-> S3
```

**How a request flows:** Compose screens observe ViewModel state → domain contracts/use cases and the `ShopRepository` facade coordinate data (note: `ProductRepositoryInterface` is header-only, products go through `ShopRepository`/`ProductStore`) → stores combine REST, Room, cursor paging and offline queues → Retrofit/Moshi for REST, manual `org.json` for WebSocket/refresh → NGINX (gzip, 17 MB body, rate/connection limits, shared cache for anonymous product/reel GETs, WebSocket upgrade) → Drogon controllers offload blocking work to bounded pools under Governor admission control, with single-flight coalescing and circuit-breaker-guarded providers → PostgreSQL system of record, Redis as L2 cache. Media bytes stay on backend local disk by default; direct-to-bucket upload happens only with a complete presign configuration. Agora media never transits the backend — it only signs tokens locally.

**Key flows**

- **Public feed:** anonymous `GET /products|reels` may hit the NGINX cache (10 s list / 30 s detail); the client sends no bearer token on viewer-independent GETs. Misses go cache → coalescer → read pool → PostgreSQL.
- **Reel upload:** probe with `MediaMetadataRetriever`, prepare with the Media3 Transformer engine (class `FFmpegEngine` — no FFmpeg/JNI): passthrough ≤ 6 MB in-spec, else portrait H.264/AAC ≤ 480×854 @ 30 fps. Direct presigned PUT (dedicated storage client) or multipart fallback; Room outbox + WorkManager resume, thumbnail + 3 moderation frames (5 %/50 %/90 %), backend quota + media-asset registration + frame moderation.
- **Chat:** WebSocket `new_message` with a client idempotency key → 16-shard WS controller persists with per-conversation sequence → live fan-out; a process-wide inbox persister stores incoming messages in Room even with no chat screen open.
- **Call:** `POST /calls/initiate` → callee reached via call-signaling WS + FCM full-screen notification → token from backend → Agora RTC directly. Stale ringing calls expire periodically.
- **Session refresh:** 401 → lock-guarded `Authenticator` rotates via bare refresh client, persists in encrypted storage, retries once; 30 s fail-fast backoff prevents 401 storms.

---

## Android Application

### Layers

| Layer | Packages | Role |
|---|---|---|
| Bootstrap | `app/`, `MainActivity.kt` | Hilt app, manual WorkManager (Hilt factory), Coil loader, crash capture, deep links, splash overlay |
| Presentation | `ui/screens/`, `ui/components/`, `ui/navigation/`, `ui/theme/` | 35 screen files: 32 NavHost destinations + splash overlay + call overlay + OTP component; Material 3, Cairo type |
| State | `ui/viewmodel/` (18), `ui/state/` | Root VMs in `AppNavigation`, others per-screen; `ShopPayPalController` / `ShopAiCoachController` / `ShopReelUploadTracker` inside `ShopViewModel` |
| Domain | `domain/model/`, `domain/repository/`, `domain/usecase/` | Core + AI models, 16 repository interfaces (7 core + 9 AI), messaging/merchant/notification/PayPal use cases, 9 AI use cases |
| Data | `data/repository/`, `data/ai/`, `data/media/`, `data/calls/`, `data/push/`, `data/websocket/`, `data/sync/`, `data/database/` | `ShopRepository` facade → `AuthStore`, `ProductStore`, `MerchantStore`, `ReelStore`, `SocialStore`, `MessagingStore`, `MediaStore`, `SyncStore`; standalone draft/engagement/orders repositories |
| Core | `core/di/`, `core/security/`, `core/localization/`, `core/domain/`, `core/util/` | Hilt + 4 OkHttp clients, encrypted storage, in-code ar/am/en/fr localization (Arabic = RTL), `Result`/`AppError`, geo/phone/QR/media utils |

### Screens and navigation

Signed-out routes: Login, Forgot Password, Email Verification, Privacy Policy. Splash is a pre-navigation video overlay (`res/raw/splash_market.mp4`), **not** a NavHost destination; `CallIncomingOverlay` mounts over the whole app. Bottom bar (Home · Explore · Add · Dashboard · Profile) appears only when signed in; modal drawer on Home only. Verified app links: `ghassanstore.ma` / `api.ghassanstore.ma` payment·product·reel paths + `ghassanstore://payment/success|cancel`.

| Group | Destinations |
|---|---|
| Auth | Login, Forgot Password (email + Firebase phone OTP), Email Verification, Privacy Policy |
| Commerce | Home, Product Details, Categories, Favorites, Merchants, Merchant Profile, Barcode Detail, QR Scanner, Orders |
| Merchant | Dashboard, Content Management, Add Product, Subscription, Delivery Companies, Edit Profile |
| Reels/social | Explore (vertical feed), Reel View, Reel Editor, Reel Tracking |
| Chat/calls | Messages, Chat, Voice Call, Video Call (+ incoming overlay) |
| AI | AI Chat (analytics/coach also inside Dashboard, Home, Notifications) |
| Account | Profile, Settings, Account Settings, Subscription, Privacy Policy |

### Local data and synchronization

Room `ghassanstore_db` **v20**, WAL, exported schemas in `app/schemas/`, migrations v5→v20. Two DAOs: monolithic `ShopDao` (~250 methods incl. atomic incoming-message insert, reel outbox) and `AiCacheDao`. Entities: `products`, `reels`, `reel_outbox`, `merchants`, `local_credentials`, `chat_history` (AI), `comments`, `messages` (idempotency key + conversation seq), `conversations`, `followers`, `local_notifications`, `ai_cache`. Paging: Room `PagingSource`+`Pager`, server keyset via `X-Next-Cursor`/`X-Has-More`, and manual one-page syncs with stored cursors. Orders are **not** Room entities — per-account JSON in secure storage + server sync. WorkManager (custom Hilt init): 15 min periodic sync (token/queue flush, AI-cache prune, media trim, reel resume, one-page sync) + per-reel foreground upload workers; boot/connectivity receiver re-triggers sync.

### Networking and real-time

Services: `AiApiService` (main surface), `AuthApiService`, `AiContentModerationService`, `PayPalApiService`, `OrderApiService`; Moshi generated adapters only (no reflection).

| OkHttp client | Purpose |
|---|---|
| Main API | 10 s/30 s (uploads 60 s/180 s), dispatcher 96, correlation + auth interceptors, pinning, authenticator; bearer only for first-party hosts, never on public auth paths or anonymous feed GETs |
| Refresh | Bare 15 s, pinned, interceptor-free; authenticator only |
| WebSocket | 15 s connect, no read timeout, 25 s ping, pinned; shared by both sockets |
| Storage | No auth interceptor, 300 s, no call timeout; presigned direct PUTs |

Certificate pinning comes from `BuildConfig.CERT_PINS` and is **off when unset** (release build warns for production targets without pins). Two sockets, separate policies:

| Socket | Endpoint | Events / behavior |
|---|---|---|
| `ChatWebSocketClient` | `/api/v1/ws/chat` | New message, typing, read receipt, presence, live events; backoff+jitter ≤ 30 s, foreground-only, `401`/`4401` = session expiry |
| `CallSignaling` | `/v1/ws` | Call incoming/accepted/declined/ended/missed/failed; backoff 2 s → 15 s; state in `CallSessionManager` |

### Media, codes, maps, calls, push

- **Playback:** ExoPlayer built inline in Explore (no `ExoPlayerManager` — only `ReelPlayerBudget`, semaphore of 3) over a shared 200 MB `SimpleCache` (50 MB low-RAM); Coil 3 loader (pinned fetcher, bearer only for first-party `/media/private/`, 150 MB disk cache).
- **Capture:** CameraX **only** for QR scanning (preview + analysis); picking via system contracts; Agora captures in-call media; `MediaRecorder` voice notes.
- **Codes/maps:** ML Kit scanning (QR, CODE_128/39, EAN_13/8, UPC_A/E, CODABAR, CODE_93) + ZXing QR generation/parsing; OSMDroid MAPNIK with 64 MB tile cache; Play Services fused location + Nominatim reverse-geocoding; mikepenz Markdown in AI chat.
- **Calls:** Agora communication profile, 640×360@15/800 kbps; app id/channel/token/uid from the backend token endpoint; `CallForegroundService` during calls.
- **Push:** FCM channels `calls/follows/messages/social`; full-screen incoming-call notifications with Accept/Decline; deep links to Follow/Reel/Product/Chat. Local crash files (last 10) alongside Crashlytics.

---

## Backend Platform

Single C++20 executable (`RelWithDebInfo` default; Debug/Release/ASAN/UBSAN defined), CMake-built. `main.cc` validates config at startup (JWT-secret strength fatal in prod, strict moderation flag, storage-mode gate, FCM project check), creates the DB client (managed/pooled URLs, 30 s statement timeout direct-only), starts pools, runs periodic jobs (log flush 1 s · reel-view flush 1 s · call expiry + memory trim 30 s · moderation recovery 60 s · cleanups 5–10 min · retention pruning 6 h), and handles CORS/correlation/`OPTIONS` plus signal drain.

| Layer | Location | Responsibility |
|---|---|---|
| Controllers | `src/controllers/` (16) | Thin HTTP/WS handlers; most offload blocking bodies via `RequestOffload`, several direct |
| Services | `src/services/` (6) | `AuthService` (provider verification, rotating refresh families + reuse detection), `PasswordService` (Argon2id-preferred, PBKDF2, dummy hash, rehash-on-login), `FcmService` (OAuth-cached pushes), `GroqService` (separate assistant/moderation keys), `AgoraService` (local token signing), `EmailService` (Resend) |
| Utilities | `src/utils/` (25 headers, 9 impls) | Config, JWT HS256 + verify cache, LRU/Redis cache, Governor, pools, offload, coalescer, circuit breakers, simdjson/JsonCpp JSON, media cleanup/presign (hand-rolled SigV4), libcurl client, structured logging, ban guard |

**Execution model.** 15 pools (`cpu, critical, call, admin, health, read, chat, notification, media, webhook, moderation, ai, auth, analytics, metrics`), each bounded (`*_THREADS`, `*_QUEUE_CAPACITY`, hardware-clamped). Governor classes Light/Normal/Heavy/Bulk (`GOVERNOR_*_LIMIT`; Compose sets 256/64/4/1) reject with `503` + `Retry-After: 2` via RAII tickets; `RequestOffload` adds an L1 cache fast-path and `/metrics` counters; the coalescer single-flights identical feed work; circuit breakers cover Firebase/Google/Facebook verification, Resend, and all Groq families. JSON parsing is simdjson (`JsonIn`/`FastJson`), residue JsonCpp; responses via `JsonWrite`/`RowJson`. The Redis layer includes the durable reel-view pipeline (claim → PG flush → acknowledge, replay-guarded by `views_last_batch_seq`); all Redis paths are compile-gated (`HAVE_HIREDIS`), in-memory build stays functional.

### API surface (`/api/v1`, 94 HTTP + 4 WS paths)

| Controller | Routes |
|---|---|
| Auth (16) | `POST auth/login, register, google-login, facebook-login, firebase-login, logout, refresh, verify-email, request-password-reset, verify-reset-code, reset-password, push/register` · `GET auth/me, check-email` · `DELETE auth/account` · `POST agora/token` |
| Products (5) | `GET, POST products` · `GET, PUT, DELETE products/{id}` |
| Orders (5) | `POST, GET orders` · `GET orders/{id}` · `PATCH, POST orders/{id}/status` |
| Payments (6) | `GET payments/plans, subscription/status` · `POST payments/create-order, capture-order, subscription/cancel, webhook` |
| Reels (6) | `GET, POST reels` · `GET, PATCH, DELETE reels/{id}` · `POST reels/{id}/view` |
| Social (12) | `POST users/follow` · `DELETE users/follow/{id}` · `GET users, users/following` · `GET notifications` · `POST notifications/{id}/read, read-all` · `DELETE notifications/{id}` · `GET, POST reels/{id}/comments` · `DELETE reels/{reelId}/comments/{commentId}` · `POST reels/{id}/like` |
| Conversations (5) | `GET conversations` · `GET, POST conversations/{id}/messages` · `POST conversations/{id}/read` · `POST conversations/{userId}` |
| Chat WS (4 paths) | `WS /api/v1/ws/chat`, `/v1/ws`, `/ws/chat`, `/api/v1/ws/analytics` — 16 shards, heartbeat/idle, optional Redis fan-out |
| Calls (4) | `POST calls/initiate` · `POST calls/{id}/respond, end` · `GET calls/history` |
| Media (4) | `POST media/upload, presign, complete` · `GET media/private/{id}` |
| AI (12) | `POST ai/products/analyze, feed/ranked, feed/signal, search, recommendations, vision/analyze, analytics/track, products/price-range` · `GET ai/product/{id}/score, search/autocomplete, search/trending, analytics/report` |
| Moderation/chat (5) | `POST moderation/check, ai/moderate-content, ai/analyze-images, ai/salescoach/chat, ai/groq/chat` |
| Analytics (1) · Admin (9) | `GET analytics/overview` · `GET admin/stats, users, revenue, products/pending, reels/pending`, `POST admin/{products, reels}/{id}/approve, reject` |
| Health (3) · Metrics (1) | `GET health, health/live, health/ready` (ready probes DB+Redis) · `GET /metrics` (private-gated) |

---

## Data Architecture

**PostgreSQL** — `schema.sql` consolidated snapshot (`pgcrypto`, `uuid-ossp`, `pg_trgm`) + append-only migrations **02–48**. Live groups: identity (`merchants`+counters, `auth_identities`, `refresh_tokens`, `refresh_token_reuse`, email/reset tokens, `push_tokens`) · catalog/social (`products`, `reels`, `comments`, `reel_likes`, `followers`) · messaging (`conversations` seq, `messages` scoped idempotency, `conversation_reads`) · commerce (`orders`, `subscriptions`, `payments`, `user_upload_bytes`) · media (`media_assets`) · platform (`notifications`, `calls`, `analytics_events`, `maintenance_jobs`, `schema_migrations`). Highlights: GIN full-text `search_vector` trigger (re-scoped mig 48) + trigram; trigger-maintained counters with reconcile fn (16/35); covering cursor indexes (33/39/40); `numeric` money (08); durable view batches (45). Dropped along the chain — server `ai_cache`/`chat_history` (31), `delivery_*` (41) — are not live. Ops scripts: ledger migration runner + backup (`migrate-prod.sh`, `backup-prod.sh`).

**Redis 7.2** — cache L2 (`volatile-lru`, 384 MB, AOF everysec), reel-view queue, optional WS pub/sub (`WS_MULTI_INSTANCE`). **Android Room** is a separate on-device store (see above) — not interchangeable with PostgreSQL.

---

## AI and External Integrations

AI spans Android contracts/use cases/repositories/ViewModels and backend `/ai/*` on Groq; no model weights ship in-repo (provider-side inference, per-capability model settings). Recommendations self-describe as `heuristic-v1`, non-authoritative.

| Provider | Purpose | Client surface | Backend surface |
|---|---|---|---|
| Groq | Assistant, vision, moderation | AI repositories/services | chat/completions, separate assistant+moderation keys, breakers |
| Firebase | Auth (email/phone/Google/Facebook), FCM, Crashlytics+NDK | Auth/Messaging/Crashlytics SDKs | FCM v1 + OAuth cache; ID-token verification |
| Google Identity | Google sign-in | Credential Manager + Google ID | Certificate verification |
| Facebook | Sign-in via Firebase (no FB SDK) | `FacebookAuthProvider` OAuth | Graph `debug_token` — reads `FACEBOOK_APP_ID/SECRET`, **not yet wired** in Compose/`.env.example` |
| Agora | RTC voice/video | full-sdk, backend-issued tokens | Local token signing only |
| PayPal | Checkout + subscriptions | create/capture/plans | REST + webhook, idempotent records |
| Resend | Transactional email | — | Send path + breaker |
| S3-compatible | Optional direct upload | Presigned PUT (storage client) | Hand-rolled SigV4; `501`+fallback until configured |
| Neon | Managed PostgreSQL | — | Pooled/SSL URL; `NEON_REALTIME_*` parsed but consumer-less in `src/` |

Configuration is environment-grouped in `backend/.env.example` (DB, JWT, Redis, Groq, FCM, Agora, PayPal, Google, Resend, storage, pools/queues/governor, retention, WebSocket). Provider secrets live server-side only; clients receive short-lived tokens and presigned URLs.

---

## Security and Reliability

| Boundary | Mechanisms |
|---|---|
| Android storage | EncryptedSharedPreferences (AES256-GCM); critical keys fail-closed, UI prefs separated; no-plaintext fallback |
| Transport | Cleartext off (incl. `ghassanstore.ma`), system anchors, `allowBackup=false`; optional SPKI pinning via `CERT_PINS` when configured |
| Sessions | Refresh rotation + reuse detection; single-flight client refresh with fail-fast; tokens withheld from public paths, 3rd-party hosts, storage client |
| Passwords | Argon2id (in image) / PBKDF2 600k fallback, rehash-on-login, dummy hash |
| API/edge | JWT + fail-closed ban guard (L1→Redis→DB); moderation fails closed; NGINX rate zones (login 10 r/s, media 30 r/s, AI 5 r/s, API 200 r/s), security headers, private-cache bypass |
| Uploads | Daily quota (512 MB default), magic-byte checks, registration + orphan sweeps; private media internal-only, product media 30 d immutable |
| Runtime | Bounded queues + `503` admission, governor classes, container ceilings + health gates, staged shutdown; structured logs, `/metrics` gated, Crashlytics + local crash files |

---

## Infrastructure Topology

Single-host Compose stack (health-gated: NGINX ← backend ← Redis). PostgreSQL runs either as the `local-db` profile (tuned flags, loopback-only, PgBouncer transaction pooling) or as managed Neon by URL.

| Service | Image | Profile | CPU / mem | Health |
|---|---|---|---|---|
| backend | built multi-arch (`amd64`+`arm64`) | default | 1.0 / 2G | `/health/live` 10 s×6 |
| nginx | `nginx:1.27-alpine` | default | 0.25 / 256M | `/health/live` 15 s×3 |
| redis | `redis:7.2-alpine` | default | 0.25 / 512M | `PING` 5 s×10 |
| db | `postgres:15.7-alpine` | `local-db` | 0.75 / 2G | `pg_isready` 5 s×15 |
| pgbouncer | `edoburu/pgbouncer:1.22.1-p0` | `local-db` | 0.1 / 128M | `pg_isready` |
| cloudflare | `cloudflare/cloudflared:2025.1.1` | `cloudflare-tunnel` | 0.25 / 256M | version probe |
| cloudflare-quick | same | `cloudflare-quick` | 0.25 / 256M | — (ephemeral URL) |
| ngrok | `ngrok/ngrok:alpine` | `ngrok-tunnel` | 0.25 / 128M | — |

Image: 3-stage Ubuntu 24.04 (Drogon v1.9.14 + redis-plus-plus 1.3.15 compiled in, soname checks, mimalloc default ON via entrypoint preload + privilege drop root→`app`). `docker-compose.prod.yml` is tuning-only for a 2-OCPU/12 GB Oracle A1 host (pins backend 1.0 CPU/2G, lowers threads/queues; no build/ports/TLS — Tunnel terminates TLS). NGINX: gzip, 17 MB body, 120 s proxy (60 s AI, 3600 s WS), 150 MB cache zone, strict headers, `/metrics` private-only. Scripts: `start-stack.bat`, `load-test.sh`, `perf-profile.sh`, `database/migrate-prod.sh`, `database/backup-prod.sh`.

---

## Technology Stack

Versions as pinned in `gradle/libs.versions.toml`, `backend/CMakeLists.txt`/`Dockerfile`, and Compose images. Native library versions are the Ubuntu 24.04 packages (runtime sonames noted).

### Languages and build

| Technology | Version | Role |
|---|---|---|
| [C++](https://isocpp.org) | 20 | Backend |
| [Kotlin](https://kotlinlang.org) | 2.2.10 | Android |
| [Java](https://openjdk.org) | 17 (JVM target) | Android compile |
| [CMake](https://cmake.org) | ≥ 3.18 | Native build |
| [Gradle](https://gradle.org) + [AGP](https://developer.android.com/build) | wrapper · 9.0.1 | Android build (built-in Kotlin) |
| [KSP](https://kotlinlang.org/docs/ksp-overview.html) | 2.2.10-2.0.2 | Room/Moshi/Hilt codegen |
| Gradle plugins | Roborazzi 1.59.0 · Secrets 2.0.1 · Google Services 4.4.2 · Crashlytics 3.0.3 | Screenshot tests, secrets, Firebase |
| [SQL](https://www.postgresql.org/docs/) | PostgreSQL dialect | Snapshot + migrations 02–48 |
| Bash | — | Ops/entrypoint scripts |

### Android UI and architecture

| Technology | Version | Role |
|---|---|---|
| [Android](https://developer.android.com) | API 24–36 | Platform (min 24, target/compile 36) |
| [Jetpack Compose](https://developer.android.com/compose) | BOM 2024.12.01 | UI, ui-graphics, tooling-preview (debug) |
| [Material 3](https://m3.material.io) + Material Components | via BOM · 1.13.0 | Design system, icons core/extended |
| [Navigation Compose](https://developer.android.com/develop/ui/compose/navigation) | 2.8.5 | NavHost, 32 destinations |
| [Lifecycle](https://developer.android.com/jetpack/androidx/releases/lifecycle) | 2.8.7 | runtime-ktx/compose, viewmodel-compose |
| [Activity Compose](https://developer.android.com/jetpack/androidx/releases/activity) · [Core KTX](https://developer.android.com/kotlin/ktx) · [SplashScreen](https://developer.android.com/develop/ui/views/launch/splash-screen) · [ProfileInstaller](https://developer.android.com/topic/performance/baselineprofiles) | 1.9.3 · 1.15.0 · 1.0.1 · 1.4.1 | Activity/Compose glue, splash, baseline profiles |
| [Hilt](https://developer.android.com/training/dependency-injection/hilt-android) / Dagger | 2.60.1 (+ nav/work 1.3.0) | DI, application scope |
| [Cairo](https://fonts.google.com/specimen/Cairo) | bundled TTF | Six weights for typography |

### Android data, networking, concurrency

| Technology | Version | Role |
|---|---|---|
| [Room](https://developer.android.com/jetpack/androidx/releases/room) | 2.7.0 | DB v20 (runtime/ktx/paging/compiler) |
| [Paging](https://developer.android.com/topic/libraries/architecture/paging/v3-overview) | 3.3.6 | Pager (runtime/compose) |
| [Retrofit](https://github.com/square/retrofit) | 2.11.0 | REST (+ Moshi converter) |
| [OkHttp](https://github.com/square/okhttp) | 4.12.0 | HTTP/WS, logging interceptor |
| [Moshi](https://github.com/square/moshi) | 1.15.2 | JSON via KSP adapters |
| [Coil](https://coil-kt.github.io/coil) | 3.0.4 | Images (compose + OkHttp fetcher) |
| [Kotlin Coroutines](https://kotlinlang.org/docs/coroutines-overview.html) | 1.10.2 | core/android/test + Play-Services bridge |
| [WorkManager](https://developer.android.com/topic/libraries/architecture/workmanager) | 2.12.0 | Sync + upload workers |
| [Security Crypto](https://developer.android.com/jetpack/androidx/releases/security) | 1.1.0 | Encrypted token storage |
| [Multiplatform Markdown Renderer](https://github.com/mikepenz/multiplatform-markdown-renderer) | 0.34.0 | AI chat (core + M3) |
| [Timber](https://github.com/JakeWharton/timber) | 5.0.1 | Logging |

### Android media, location, codes, communication

| Technology | Version | Role |
|---|---|---|
| [Media3](https://developer.android.com/media/media3) | 1.7.1 | ExoPlayer, cache/datasource, database, UI, Transformer |
| [CameraX](https://developer.android.com/media/camera/camerax) | 1.6.2 | QR preview/analysis (core/camera2/lifecycle/view) |
| [ML Kit Barcode Scanning](https://developers.google.com/ml-kit/vision/barcode-scanning) | 17.3.0 | Scan (QR/CODE/EAN/UPC/CODABAR…) |
| [ZXing](https://github.com/zxing/zxing) | 3.5.3 | QR generation + payload parsing |
| [OSMDroid](https://github.com/osmdroid/osmdroid) | 6.1.20 | MAPNIK tiles, markers, my-location |
| [Play Services Location](https://developer.android.com/training/location) | 21.3.0 | Fused last-known location |
| [Agora RTC](https://docs.agora.io/en) | 4.4.1 | Voice/video (full SDK) |
| [Firebase](https://firebase.google.com) | BOM 33.7.0 | Auth, FCM, Crashlytics (+NDK) |
| [Credential Manager](https://developer.android.com/identity/sign-in/credential-manager) + Google ID | 1.6.0 · 1.2.0 | Google sign-in |

### Backend runtime and native libraries

| Technology | Version / gating | Role |
|---|---|---|
| [Drogon](https://drogonframework.github.io/drogon-docs) | v1.9.14 | HTTP/WS framework |
| [Trantor](https://github.com/drogonframework/drogon) | bundled with Drogon | Event-driven runtime |
| [simdjson](https://github.com/simdjson/simdjson) | required (`libsimdjson19`) | Request JSON parsing |
| [JsonCpp](https://github.com/open-source-parsers/jsoncpp) | required (`libjsoncpp25`) | JSON trees |
| [libcurl](https://curl.se) | required (`libcurl4`) | Provider HTTP client |
| [OpenSSL](https://www.openssl.org) | required (`libssl3`) | TLS, HMAC/JWT, SigV4 |
| [fmt](https://fmt.dev) | required (`libfmt9`) | Formatting |
| [libpq](https://www.postgresql.org/docs/current/libpq.html) · [libuuid](https://github.com/util-linux/util-linux) | linked (`libpq5`, `libuuid1`) | PostgreSQL client, UUIDs |
| [Argon2](https://github.com/P-H-C/phc-winner-argon2) | CMake-gated, in image | Argon2id hashing |
| [hiredis](https://github.com/redis/hiredis) + [redis-plus-plus](https://github.com/sewenew/redis-plus-plus) | 1.3.15 built in image | Redis L2 client |
| [xxHash](https://github.com/Cyan4973/xxHash) | CMake-gated | Cache shard hashing |
| [mimalloc](https://github.com/microsoft/mimalloc) | CMake opt-in, image default ON | Allocator |

### Data, edge, infrastructure, providers

| Technology | Version | Role |
|---|---|---|
| [PostgreSQL](https://www.postgresql.org) | 15.7-alpine | System of record |
| [Neon](https://neon.tech) | managed option | Hosted PostgreSQL (pooled/SSL) |
| [Redis](https://redis.io) | 7.2-alpine | Cache L2, pub/sub, view pipeline |
| [PgBouncer](https://pgbouncer.github.io) | 1.22.1-p0 | Transaction pooling (local profile) |
| [Docker](https://www.docker.com) / [Docker Compose](https://docs.docker.com/compose/) | multi-arch | Container stack + profiles |
| [NGINX](https://www.nginx.org) | 1.27-alpine | Proxy, cache, limits |
| [Cloudflare Tunnel](https://developers.cloudflare.com/cloudflare-one/connections/connect-networks) | cloudflared 2025.1.1 | Public TLS ingress |
| [ngrok](https://ngrok.com) | `ngrok/ngrok:alpine` | Reserved-domain tunnel |
| [Ubuntu](https://ubuntu.com) | 24.04 | Backend build/runtime base |
| [Firebase](https://firebase.google.com) · [Google Identity](https://developers.google.com/identity) · Facebook via Firebase | BOM 33.7.0 | Auth + push + crash reporting |
| [PayPal](https://developer.paypal.com) · [Groq](https://groq.com) · [Resend](https://resend.com) · [Agora](https://docs.agora.io/en) | REST APIs | Payments, AI, email, RTC |
| [S3-compatible storage](https://docs.aws.amazon.com/AmazonS3/latest/userguide/Welcome.html) | SigV4, no SDK | Optional presigned uploads |

### Testing and diagnostics

| Technology | Version | Role |
|---|---|---|
| [JUnit](https://junit.org) (+ AndroidX JUnit/Test Core) | 4.13.2 (+ 1.3.0 / 1.6.1) | Test base |
| [Robolectric](https://robolectric.org) | 4.16.1 | JVM Android tests |
| [Roborazzi](https://github.com/takahirom/roborazzi) | 1.59.0 | Screenshot tests |
| [Mockito](https://site.mockito.org) (+ mockito-kotlin) | 5.18.0 (5.2.0) | Mocking |
| [Truth](https://truth.dev) | 1.4.4 | Assertions |
| Arch Core Testing | 2.2.0 | LiveData/coroutine test utils |
| [Compose UI Test](https://developer.android.com/jetpack/androidx/releases/compose) | via BOM | UI tests (JUnit4) |
| [LeakCanary](https://square.github.io/leakcanary) | 2.14 (debug) | Leak detection |
| [Crashlytics](https://firebase.google.com/docs/crashlytics) | via BOM | Crash reporting |

---

## Repository Structure

```text
.
├── app/
│   ├── schemas/                          # Room schemas (v20)
│   ├── src/main/
│   │   ├── java/com/example/
│   │   │   ├── app/                      # Bootstrap          core/   DI, security, localization, utils
│   │   │   ├── data/                     # Stores, AI, media, calls, push, WS, sync, Room
│   │   │   ├── domain/                   # Models, contracts, use cases
│   │   │   ├── ui/                       # Screens, components, navigation, theme, ViewModels
│   │   │   └── MainActivity.kt
│   │   ├── res/                          # Cairo font, drawables (incl. banner), splash video, xml rules
│   │   └── AndroidManifest.xml
│   ├── src/test/                         # 14 JVM tests + Roborazzi golden
│   └── build.gradle.kts                  # AGP 9, KSP, Hilt, release guards
├── backend/
│   ├── src/main.cc                       # Entry, startup validation, periodic jobs
│   ├── src/controllers/                  # 16 HTTP/WS controllers
│   ├── src/services/                     # Auth, passwords, FCM, Groq, Agora, email
│   ├── src/utils/                        # Cache, governor, pools, JSON, JWT, media, logging
│   ├── database/                         # schema.sql + 02–48 migrations + migrate/backup scripts
│   ├── CMakeLists.txt · Dockerfile       # C++20 build · 3-stage Ubuntu 24.04 image
│   ├── docker-compose.yml                # Stack (+ local-db / tunnel profiles)
│   ├── docker-compose.prod.yml           # 2-OCPU tuning override only
│   ├── nginx.conf · config.json.template · docker-entrypoint.sh
│   ├── load-test.sh · perf-profile.sh · .env.example
│   └── start-stack.bat
├── gradle/libs.versions.toml · wrapper/  # Versions, Gradle wrapper
├── .github/                              # Code of Conduct, Contributing, Security, Changelog, templates
├── LICENSE-MIT · LICENSE-APACHE          # Dual license (recipients may choose either)
├── build.gradle.kts · settings.gradle.kts · version.properties
```

---

## Testing and Quality

- **Android:** 14 JVM test files (DTO parsing, token/session persistence, repository behavior, DI wiring, AI/Auth/Product ViewModels), Robolectric example, Roborazzi screenshot golden; lint `abortOnError` on release; release assembly refuses demo mode, missing signing secrets, tunnel/non-production base URLs, or malformed cert pins, and ships one universal APK (ABI splits debug-only).
- **Backend:** opt-in CMake unit-test target (`GS_BUILD_TESTS`) covering FastJson/JsonIn/JwtUtil/PasswordService — skipped when `tests/BackendUnitTests.cc` is absent (no backend test sources committed). ASAN/UBSAN variants, `health/live|ready` probes, `load-test.sh` and `perf-profile.sh` cover runtime verification.

## License

This project is dual-licensed under the [MIT License](LICENSE-MIT) and the [Apache License 2.0](LICENSE-APACHE) — recipients may choose either set of terms.

Contributions are welcome under the same terms; please read [CONTRIBUTING](.github/CONTRIBUTING.md) and the [Code of Conduct](.github/CODE_OF_CONDUCT.md). For vulnerability reports, see [SECURITY](.github/SECURITY.md). Changes are tracked in [CHANGELOG](.github/CHANGELOG.md).

<br/>

<div align="center">
  <strong>GhassanStore</strong><br/>
  <sub>Commerce · Social Video · Real-Time Communication · AI-Assisted Workflows</sub>
</div>
