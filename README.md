<img src="app/src/main/res/drawable/ghassanstore-banner.png" alt="GhassanStore — A high-performance commerce and social-commerce platform" width="100%" style="width: calc(100% + 128px); max-width: none; margin-left: -64px; margin-right: -64px; margin-top: -32px;" />

<div align="center">

<a href="https://developer.android.com"><img src="https://img.shields.io/badge/Android-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android" /></a>
<a href="https://kotlinlang.org"><img src="https://img.shields.io/badge/Kotlin%202.2.10-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin 2.2.10" /></a>
<a href="https://developer.android.com/jetpack/compose"><img src="https://img.shields.io/badge/Jetpack%20Compose-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" /></a>
<a href="https://isocpp.org"><img src="https://img.shields.io/badge/C%2B%2B20-00599C?style=flat-square&logo=cplusplus&logoColor=white" alt="C++20" /></a>
<a href="https://drogonframework.github.io/drogon-docs"><img src="https://img.shields.io/badge/Drogon%20v1.9.14-20232A?style=flat-square" alt="Drogon v1.9.14" /></a>
<a href="https://www.postgresql.org"><img src="https://img.shields.io/badge/PostgreSQL%2015.7-4169E1?style=flat-square&logo=postgresql&logoColor=white" alt="PostgreSQL 15.7" /></a>
<br/>
<a href="https://redis.io"><img src="https://img.shields.io/badge/Redis%207.2-DC382D?style=flat-square&logo=redis&logoColor=white" alt="Redis 7.2" /></a>
<a href="https://www.docker.com"><img src="https://img.shields.io/badge/Docker-2496ED?style=flat-square&logo=docker&logoColor=white" alt="Docker" /></a>
<a href="https://nginx.org"><img src="https://img.shields.io/badge/NGINX%201.27-009639?style=flat-square&logo=nginx&logoColor=white" alt="NGINX 1.27" /></a>
<a href="https://firebase.google.com"><img src="https://img.shields.io/badge/Firebase-FFCA28?style=flat-square&logo=firebase&logoColor=white" alt="Firebase" /></a>
<a href="https://docs.agora.io/en"><img src="https://img.shields.io/badge/Agora-099DFD?style=flat-square&logo=agora&logoColor=white" alt="Agora" /></a>
<a href="https://groq.com"><img src="https://img.shields.io/badge/Groq-F55036?style=flat-square" alt="Groq" /></a>

*Nativized Android client and a C++20/Drogon service with bounded concurrency, offline-capable local data, and provider integrations isolated behind services.*

</div>

GhassanStore is a merchant marketplace with short-form vertical video (Reels), social interactions, persistent messaging, audio/video calling, orders and PayPal payments, merchant analytics, and AI-assisted workflows — a Kotlin/Jetpack Compose Android app backed by a separately deployed C++20 service (`com.example.ghassanstore`, API 24–36, version 1.0.0).

**Contents:** [What it does](#what-it-does) · [Architecture](#architecture) · [Android app](#android-app) · [Backend](#backend) · [Data & integrations](#data-and-integrations) · [Security & infrastructure](#security-and-infrastructure) · [Technology stack](#technology-stack) · [Repository structure](#repository-structure) · [In short](#in-short)

---

## What it does

| Area | Capabilities |
|---|---|
| Commerce | Catalog, product details, categories, merchants, barcode/QR lookup, favorites, product management, orders |
| Merchant workspace | Dashboard and marketplace analytics, content management, subscriptions, PayPal billing |
| Social video | Vertical Reels feed, Reel editor, upload tracking, likes/comments/views, followers, moderation |
| Messaging & calls | Conversations, text/voice/file/product/location messages, typing/read/presence; voice/video calls with Agora |
| Notifications | In-app notifications and FCM push (messages, follows, social, incoming calls) with deep links |
| AI | Assistant chat, product/image analysis, semantic search, recommendations, feed ranking, sales coach, smart notifications, moderation |
| Payments & identity | PayPal orders/subscriptions/webhooks · email, Google/Facebook sign-in via Firebase, phone-OTP recovery, email verification, JWT access/refresh |

## Architecture

```mermaid
flowchart LR
    A["Android App<br/>Kotlin · Compose · Room"]
    B["NGINX<br/>proxy · cache · limits"]
    C["Drogon Backend · C++20<br/>controllers · services · workers"]
    D[("PostgreSQL")]
    E[("Redis")]
    F["Providers<br/>Groq · Firebase · PayPal · Agora · Resend"]
    G[("S3 storage<br/>(optional)")]
    A --> B --> C
    C --> D
    C --> E
    C --> F
    C -.-> G
```

**How it works**

- **Android:** Compose screens → ViewModels → domain contracts/use cases and the `ShopRepository` facade (auth, products, reels, social, messaging, media, sync stores) → Retrofit/Moshi for REST, two WebSockets (chat `/api/v1/ws/chat`, calls `/v1/ws`), Room for offline data.
- **Edge:** NGINX terminates proxying duties — gzip, 17 MB body limit, rate/connection limits, shared cache for anonymous product/reel GETs, WebSocket upgrades; Cloudflare Tunnel or ngrok optionally front it.
- **Backend:** Drogon controllers offload blocking work to 15 bounded worker pools under Governor admission control (reject `503` early), with single-flight coalescing, an in-process cache, and circuit breakers around providers.
- **Data & providers:** PostgreSQL is the system of record, Redis is cache L2 plus the durable reel-view queue; Groq/Firebase/PayPal/Resend stay behind services, Agora media flows directly between clients (backend only signs tokens), and media bytes stay local unless S3 presigning is fully configured.
- **Key flows:** feed reads can be served from NGINX/in-process cache → coalescer → read pool; Reel uploads go through Media3 preparation (class `FFmpegEngine`, no FFmpeg), a Room outbox with WorkManager retries, then backend quota + frame moderation; chat messages carry idempotency keys and per-conversation sequences; calls start via REST + FCM full-screen intent, then join Agora directly; 401s trigger single-flight token refresh with fail-fast backoff.

## Android app

| Layer | Where | Role |
|---|---|---|
| Bootstrap | `app/`, `MainActivity.kt` | Hilt app, manual WorkManager, Coil loader, crash capture, deep links |
| Presentation | `ui/screens/`, `ui/components/`, `ui/navigation/`, `ui/theme/` | 32 NavHost destinations (+ splash/call overlays), Material 3, Cairo type |
| State | `ui/viewmodel/` (18 VMs) | Screen state/actions; PayPal/AI-coach/upload-tracking controllers inside `ShopViewModel` |
| Domain | `domain/` | Core + AI models, 16 repository interfaces, messaging/merchant/notification/PayPal + 9 AI use cases |
| Data | `data/` | `ShopRepository` facade over 8 stores; AI, media, calls, push, WebSocket, sync, Room |
| Core | `core/` | DI + 4 OkHttp clients, encrypted storage, ar/am/en/fr localization, errors/results, utilities |

**Screens:** Login · Forgot Password · Email Verification | Home · Product Details · Categories · Favorites · Merchants · Orders | Dashboard · Content Management · Add Product · Subscription | Explore (Reels) · Reel Editor · Reel Tracking | Messages · Chat · Voice/Video Call | AI Chat · Profile · Settings

**Local data:** Room v20 (`products, reels, reel_outbox, merchants, messages, conversations, comments, followers, local_notifications, ai_cache` + credentials/AI-chat), WAL, migrations v5→v20; paging via Room sources, server keyset cursors, and manual syncs. Orders live as per-account JSON in secure storage + server sync. WorkManager syncs every 15 min and uploads reels in the foreground.

**Transport & media:** Retrofit services for REST; 4 OkHttp clients (main, refresh-only, WebSocket, unauthenticated storage for presigned PUTs); optional SPKI pinning via `CERT_PINS`. Media3 ExoPlayer (shared cache) and Transformer for Reel preparation (≤ 480×854 @ 30 fps, passthrough ≤ 6 MB), CameraX for QR only, ML Kit scanning + ZXing generation, OSMDroid maps, Play location, Coil images, Agora calls with backend-issued tokens, FCM push with full-screen incoming calls.

## Backend

| Layer | Where | Role |
|---|---|---|
| Entry | `src/main.cc` | Startup validation (JWT strength, storage gate, FCM check), DB client, periodic jobs (cleanups, view flush, moderation recovery, memory trim), drain on signal |
| Controllers | `src/controllers/` (16) | Thin HTTP/WS handlers; most offload blocking work via `RequestOffload` |
| Services | `src/services/` (6) | Auth + rotating refresh families, passwords (Argon2id/PBKDF2), FCM, Groq, Agora token signing, Resend email |
| Utilities | `src/utils/` | JWT, LRU/Redis cache, Governor, pools, coalescer, breakers, simdjson/JsonCpp, media/presign (SigV4), libcurl client, logging |

| API area | Surface |
|---|---|
| Auth & identity (16) | login, register, Google/Facebook/Firebase sign-in, refresh, email verification, password reset, `/me`, push registration, Agora token |
| Commerce (16) | products CRUD, orders + status, PayPal plans/create/capture/subscription/webhook |
| Reels & social (18) | reels CRUD + views, comments, likes, follow/unfollow, notifications |
| Messaging & calls (9 + WS) | conversations/messages/read, call initiate/respond/end/history, WebSocket chat + signaling |
| AI & admin (27) | analyze, semantic search, recommendations, ranking, vision, sales-coach chat, price range, analytics, admin moderation queue |
| Media & ops (8) | upload/presign/complete, private media, health (live/ready), gated `/metrics` |

Total: **94 HTTP routes + 4 WebSocket paths** under `/api/v1`.

## Data and integrations

**PostgreSQL** — `schema.sql` snapshot + append-only migrations 02–48: merchants/products/reels, conversations/messages, orders/payments/subscriptions, media assets, push tokens, auth/refresh families, analytics, maintenance jobs. Full-text GIN search, trigram indexes, trigger-maintained counters, cursor feed indexes, scoped idempotency uniques. **Redis 7.2** — cache L2, reel-view pipeline, optional WS pub/sub. **Room** stays on-device, separate from PostgreSQL.

| Provider | Purpose | Notes |
|---|---|---|
| Groq | AI assistant, vision, moderation | Separate assistant/moderation keys, breaker-guarded |
| Firebase | Auth, FCM push, Crashlytics | Google/Facebook sign-in mediated by Firebase Auth |
| Agora | Voice/video RTC | Tokens signed locally by backend; media is peer-to-cloud |
| PayPal | Checkout & subscriptions | REST + webhooks, idempotent payment records |
| Resend | Transactional email | Verification and password-reset mail |
| S3-compatible | Optional direct uploads | Presigned PUTs; local disk is the default byte store |
| Neon | Managed PostgreSQL | `NEON_REALTIME_*` is parsed but currently has no consumer in `src/` |

## Security and infrastructure

- Encrypted Android storage (AES256-GCM, fail-closed critical keys), cleartext off, `allowBackup=false`, tokens withheld from public auth paths, third-party hosts and the storage client; optional certificate pinning.
- JWT rotation with reuse detection, Argon2id/PBKDF2 password hashing, fail-closed ban guard and moderation gate, upload quotas and magic-byte validation, private media served only internally.
- Bounded queues everywhere with `503` admission rejection, container CPU/memory ceilings, health-gated startup, structured logs, gated `/metrics`, Crashlytics plus local crash files.

| Service | Image | Profile | CPU / mem |
|---|---|---|---|
| backend | built multi-arch | default | 1.0 / 2G |
| nginx | `nginx:1.27-alpine` | default | 0.25 / 256M |
| redis | `redis:7.2-alpine` | default | 0.25 / 512M |
| db | `postgres:15.7-alpine` | `local-db` | 0.75 / 2G |
| pgbouncer | `edoburu/pgbouncer:1.22.1-p0` | `local-db` | 0.1 / 128M |
| cloudflare | `cloudflared:2025.1.1` | `cloudflare-tunnel` | 0.25 / 256M |
| cloudflare-quick | `cloudflared:2025.1.1` | `cloudflare-quick` | 0.25 / 256M |
| ngrok | `ngrok/ngrok:alpine` | `ngrok-tunnel` | 0.25 / 128M |

Three-stage Ubuntu 24.04 image (Drogon v1.9.14 built in, mimalloc on, privilege-dropping entrypoint); `docker-compose.prod.yml` only retunes threads/queues/limits for a 2-OCPU ARM host.

## Technology stack

### Languages and build

| Technology | Version | Role |
|---|---|---|
| [C++](https://isocpp.org) | 20 | Backend |
| [Kotlin](https://kotlinlang.org) | 2.2.10 | Android |
| [Java](https://openjdk.org) | 17 (JVM target) | Android compile |
| [CMake](https://cmake.org) · [Gradle](https://gradle.org) + [AGP](https://developer.android.com/build) | ≥ 3.18 · wrapper · 9.0.1 | Native + Android builds |
| [KSP](https://kotlinlang.org/docs/ksp-overview.html) | 2.2.10-2.0.2 | Room/Moshi/Hilt codegen |
| Gradle plugins | Roborazzi 1.59.0 · Secrets 2.0.1 · Google Services 4.4.2 · Crashlytics 3.0.3 | Tests, secrets, Firebase |

### Android

| Technology | Version | Role |
|---|---|---|
| [Android](https://developer.android.com) | API 24–36 | Platform |
| [Jetpack Compose](https://developer.android.com/compose) + [Material 3](https://m3.material.io) | BOM 2024.12.01 · Material 1.13.0 | UI, design system |
| [Navigation Compose](https://developer.android.com/develop/ui/compose/navigation) · [Lifecycle](https://developer.android.com/jetpack/androidx/releases/lifecycle) · Activity Compose · Core KTX | 2.8.5 · 2.8.7 · 1.9.3 · 1.15.0 | Navigation, lifecycle state |
| [Hilt](https://developer.android.com/training/dependency-injection/hilt-android) / Dagger | 2.60.1 (+nav/work 1.3.0) | Dependency injection |
| [Room](https://developer.android.com/jetpack/androidx/releases/room) · [Paging](https://developer.android.com/topic/libraries/architecture/paging/v3-overview) | 2.7.0 · 3.3.6 | On-device DB v20, paged data |
| [Retrofit](https://github.com/square/retrofit) · [OkHttp](https://github.com/square/okhttp) · [Moshi](https://github.com/square/moshi) | 2.11.0 · 4.12.0 · 1.15.2 | REST, HTTP/WS, JSON |
| [Coil](https://coil-kt.github.io/coil) · [Coroutines](https://kotlinlang.org/docs/coroutines-overview.html) · [WorkManager](https://developer.android.com/topic/libraries/architecture/workmanager) | 3.0.4 · 1.10.2 · 2.12.0 | Images, async, background work |
| [Media3](https://developer.android.com/media/media3) · [CameraX](https://developer.android.com/media/camera/camerax) | 1.7.1 · 1.6.2 | Playback/preparation; QR camera |
| [ML Kit](https://developers.google.com/ml-kit/vision/barcode-scanning) · [ZXing](https://github.com/zxing/zxing) · [OSMDroid](https://github.com/osmdroid/osmdroid) · Play Location | 17.3.0 · 3.5.3 · 6.1.20 · 21.3.0 | Scan/generate codes, maps, location |
| [Firebase](https://firebase.google.com) · [Agora](https://docs.agora.io/en) · Credential Manager | BOM 33.7.0 · 4.4.1 · 1.6.0 | Auth/push/crash, RTC, Google sign-in |
| [Security Crypto](https://developer.android.com/jetpack/androidx/releases/security) · [Markdown Renderer](https://github.com/mikepenz/multiplatform-markdown-renderer) · [Timber](https://github.com/JakeWharton/timber) | 1.1.0 · 0.34.0 · 5.0.1 | Secure storage, AI-chat markdown, logging |

### Backend and infrastructure

| Technology | Version | Role |
|---|---|---|
| [Drogon](https://drogonframework.github.io/drogon-docs) + Trantor | v1.9.14 | HTTP/WS framework + runtime |
| [simdjson](https://github.com/simdjson/simdjson) · [JsonCpp](https://github.com/open-source-parsers/jsoncpp) | required (image sonames) | Request parsing, JSON trees |
| [libcurl](https://curl.se) · [OpenSSL](https://www.openssl.org) · [fmt](https://fmt.dev) | required | Provider HTTP, TLS/JWT/SigV4, formatting |
| [libpq](https://www.postgresql.org/docs/current/libpq.html) · libuuid | linked | PostgreSQL client, UUIDs |
| [Argon2](https://github.com/P-H-C/phc-winner-argon2) · [hiredis](https://github.com/redis/hiredis) + [redis-plus-plus](https://github.com/sewenew/redis-plus-plus) · [xxHash](https://github.com/Cyan4973/xxHash) · [mimalloc](https://github.com/microsoft/mimalloc) | gated; in image | Hashing, Redis L2, shard hashing, allocator |
| [PostgreSQL](https://www.postgresql.org) · [Neon](https://neon.tech) · [Redis](https://redis.io) · [PgBouncer](https://pgbouncer.github.io) | 15.7 · managed · 7.2 · 1.22.1 | Database, cache, pooling |
| [Docker](https://www.docker.com) / Compose · [NGINX](https://www.nginx.org) · [Cloudflare Tunnel](https://developers.cloudflare.com/cloudflare-one/connections/connect-networks) · [ngrok](https://ngrok.com) · [Ubuntu](https://ubuntu.com) | multi-arch · 1.27 · 2025.1.1 · alpine · 24.04 | Containers, proxy, ingress, base OS |
| [Groq](https://groq.com) · [PayPal](https://developer.paypal.com) · [Resend](https://resend.com) | REST APIs | AI, payments, email |
| [JUnit](https://junit.org) · [Robolectric](https://robolectric.org) · [Roborazzi](https://github.com/takahirom/roborazzi) · [Mockito](https://site.mockito.org) · [Truth](https://truth.dev) | 4.13.2 · 4.16.1 · 1.59.0 · 5.18.0 · 1.4.4 | Tests (14 JVM files + screenshot golden), LeakCanary (debug) |

## Repository structure

```text
.
├── app/                                # Android: ui / domain / data / core, Room schemas, tests
├── backend/
│   ├── src/main.cc                     # Entry, validation, periodic jobs
│   ├── src/controllers/                # 16 HTTP/WS controllers
│   ├── src/services/                   # Auth, passwords, FCM, Groq, Agora, email
│   ├── src/utils/                      # Cache, governor, pools, JSON, JWT, media, logging
│   ├── database/                       # schema.sql + migrations 02–48 + migrate/backup scripts
│   ├── CMakeLists.txt · Dockerfile     # C++20 build · 3-stage Ubuntu image
│   ├── docker-compose.yml              # Stack (+ local-db / tunnel profiles)
│   ├── docker-compose.prod.yml         # 2-OCPU tuning override
│   ├── nginx.conf · config.json.template · docker-entrypoint.sh
│   └── .env.example                    # Configuration surface (names only)
├── .github/                            # Code of Conduct, Contributing, Security, Changelog, templates
├── LICENSE-MIT · LICENSE-APACHE        # Dual license
├── gradle/libs.versions.toml           # All Android versions in one catalog
└── build.gradle.kts · settings.gradle.kts · version.properties
```

## In short

- Native Android marketplace + social video, in Kotlin/Compose with Room-backed offline data.
- C++20/Drogon backend with bounded worker pools, admission control, PostgreSQL + Redis, and provider isolation.
- Real-time chat and calls, orders and PayPal billing, and a Groq-backed AI feature family for merchants.
- Single-host Docker deployment behind NGINX, with optional Cloudflare/ngrok ingress.

## License

Dual-licensed under the [MIT License](LICENSE-MIT) and the [Apache License 2.0](LICENSE-APACHE) — recipients may choose either set of terms. Contributions welcome under the same terms: [CONTRIBUTING](.github/CONTRIBUTING.md) · [Code of Conduct](.github/CODE_OF_CONDUCT.md) · [SECURITY](.github/SECURITY.md) · [CHANGELOG](.github/CHANGELOG.md)
