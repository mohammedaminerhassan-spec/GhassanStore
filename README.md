<img src="app/src/main/res/drawable/ghassanstore-banner.png" alt="GhassanStore — A high-performance commerce and social-commerce platform" width="100%" style="width: calc(100% + 128px); max-width: none; margin-left: -64px; margin-right: -64px; margin-top: -32px;" />

<div align="center">

<a href="https://developer.android.com"><img src="https://img.shields.io/badge/Android-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android" /></a>
<a href="https://kotlinlang.org"><img src="https://img.shields.io/badge/Kotlin-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" /></a>
<a href="https://developer.android.com/jetpack/compose"><img src="https://img.shields.io/badge/Jetpack%20Compose-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" /></a>
<a href="https://isocpp.org"><img src="https://img.shields.io/badge/C%2B%2B17%2F20-00599C?style=flat-square&logo=cplusplus&logoColor=white" alt="C++17/20" /></a>
<a href="https://drogonframework.github.io/drogon-docs"><img src="https://img.shields.io/badge/Drogon-1E293B?style=flat-square&logo=cplusplus&logoColor=white" alt="Drogon" /></a>
<a href="https://www.postgresql.org"><img src="https://img.shields.io/badge/PostgreSQL-4169E1?style=flat-square&logo=postgresql&logoColor=white" alt="PostgreSQL" /></a>
<a href="https://neon.tech"><img src="https://img.shields.io/badge/Neon-00E599?style=flat-square&logo=postgresql&logoColor=black" alt="Neon" /></a>
<br/>
<a href="https://redis.io"><img src="https://img.shields.io/badge/Redis-DC382D?style=flat-square&logo=redis&logoColor=white" alt="Redis" /></a>
<a href="https://nginx.org"><img src="https://img.shields.io/badge/NGINX-009639?style=flat-square&logo=nginx&logoColor=white" alt="NGINX" /></a>
<a href="https://www.docker.com"><img src="https://img.shields.io/badge/Docker-2496ED?style=flat-square&logo=docker&logoColor=white" alt="Docker" /></a>
<a href="https://www.oracle.com/cloud/"><img src="https://img.shields.io/badge/Oracle%20Cloud-F80000?style=flat-square&logo=oracle&logoColor=white" alt="Oracle Cloud" /></a>
<a href="https://firebase.google.com"><img src="https://img.shields.io/badge/Firebase-FFCA28?style=flat-square&logo=firebase&logoColor=black" alt="Firebase" /></a>
<a href="https://docs.agora.io/en"><img src="https://img.shields.io/badge/Agora-7C3AED?style=flat-square&logo=agora&logoColor=white" alt="Agora" /></a>
<a href="https://developer.paypal.com"><img src="https://img.shields.io/badge/PayPal-00457C?style=flat-square&logo=paypal&logoColor=white" alt="PayPal" /></a>

<p>
  <sub>Native Android commerce &amp; social-video client paired with a non-blocking C++20/Drogon backend.</sub>
</p>

<p>
  <a href="#introduction">Introduction</a> ·
  <a href="#repository-structure">Repository Structure</a> ·
  <a href="#system-architecture-and-workflows">Architecture &amp; Workflows</a> ·
  <a href="#libraries-and-technologies">Libraries &amp; Tech</a> ·
  <a href="#infrastructure-deep-dive">Infrastructure</a> ·
  <a href="#license-and-author">License</a>
</p>

</div>

---

## Introduction

**GhassanStore** is a full-stack social-commerce marketplace engineered for low latency, predictable memory usage, and high concurrency. It combines a native **Kotlin + Jetpack Compose** Android application (`com.example.ghassanstore`, API 24–36) with an independent **C++20 / Drogon** backend service designed to run efficiently on constrained ARM64 hosts such as **Oracle Cloud Always Free (`VM.Standard.A1.Flex`, 2 OCPU / 12 GB RAM)** as well as managed PostgreSQL platforms like **Neon**.

Rather than relying on garbage-collected runtimes or heavy microservices, the backend runs as a single, statically-tuned native binary behind **NGINX**, using **mimalloc**, **simdjson**, **15 bounded worker pools**, **single-flight request coalescing**, and a two-tier **L1 LRU + L2 Redis** cache. On the client side, the Android app separates consumer browsing (**Personal Mode**) from seller operations (**Professional Mode**), supports offline-first persistence with **Room (v21)**, streams short-form vertical video (**Reels**) with shared disk caching, and delivers real-time messaging and **Agora** voice/video calls even when the app is terminated.

---

## Repository Structure

```text
GhassanStore/
├── app/                                            # Native Android client module
│   ├── schemas/                                    # Exported Room database schema snapshots (v5–v21)
│   └── src/main/
│       ├── AndroidManifest.xml                     # Permissions, App Links, FCM service, full-screen call intent
│       ├── res/                                    # Drawables, raw splash video, Cairo fonts, XML strings & themes
│       └── java/com/example/
│           ├── MainActivity.kt                     # Single-activity host, App Link parser, on-demand permissions
│           ├── app/GhassanStoreApplication.kt      # Hilt bootstrap, Coil disk cache, WorkManager, Crashlytics
│           ├── core/
│           │   ├── di/                             # Hilt modules (4 OkHttp clients, Retrofit, Room, Repositories)
│           │   ├── localization/                   # Multi-language dictionary (Arabic, Amazigh, English, French)
│           │   ├── security/                       # AES256-GCM EncryptedSharedPreferences & token lock
│           │   └── util/                           # Media URL resolution, GeoUtils, connectivity & formatting
│           ├── domain/                             # Clean domain models, 16 repository interfaces, use cases
│           ├── data/
│           │   ├── ai/                             # Retrofit API services, Moshi DTOs & AI repositories
│           │   ├── calls/                          # CallSessionManager, CallSignaling, CallRepository
│           │   ├── database/                       # ShopDatabase (Room v21), DAOs, entities & migrations
│           │   ├── media/                          # ExoPlayerCache, AgoraCallManager, FFmpegEngine, VoiceRecorder
│           │   ├── push/                           # MyFirebaseMessagingService, CallActionReceiver, DeepLinkManager
│           │   ├── repository/                     # ShopRepository facade & 8 specialized stores
│           │   ├── sync/                           # WorkManager background sync & foreground Reel upload worker
│           │   └── websocket/                      # Unified ChatWebSocketClient & inbox persister
│           └── ui/
│               ├── navigation/                     # Screen routes, AppNavigation NavHost, role-gated bottom bar & drawer
│               ├── components/                     # Reusable UI cards, ShareSheetModal, shimmering & buttons
│               ├── screens/                        # 33 Compose screens (Home, Catalogue, Reels, Chat, Calls, Pro Mode, etc.)
│               ├── theme/                          # Material 3 color tokens, dark/light themes & typography
│               └── viewmodel/                      # 18 Hilt ViewModels managing screen state & flows
│
├── backend/                                        # C++20 Drogon backend & deployment stack
│   ├── CMakeLists.txt                              # Native C++20 build configuration
│   ├── Dockerfile                                  # 3-stage Ubuntu 24.04 multi-arch build (amd64 & arm64)
│   ├── docker-compose.yml                          # Full stack (backend, nginx, redis, local-db, pgbouncer, tunnels)
│   ├── docker-compose.prod.yml                     # Production overrides tuned for 2-OCPU ARM64
│   ├── docker-entrypoint.sh                        # Runtime directory ownership & privilege drop to non-root user
│   ├── nginx.conf                                  # Reverse proxy, micro-caching, rate limiting & WebSocket upgrade
│   ├── config.json.template                        # Drogon HTTP listener & thread configuration
│   ├── .env.example                                # Environment variable contract
│   ├── database/
│   │   ├── schema.sql                              # Full PostgreSQL baseline schema
│   │   ├── 02_..49_professional_mode.sql           # Append-only SQL migrations (indexes, FTS, counters, account modes)
│   │   ├── migrate-prod.sh                         # Idempotent production migration runner
│   │   └── backup-prod.sh                          # Automated PostgreSQL backup script
│   └── src/
│       ├── main.cc                                 # Config validation, DB/Redis setup, periodic cleanup & signal drain
│       ├── controllers/                            # 16 HTTP & WebSocket controllers (Auth, Products, Reels, Chat, Calls, AI, PayPal, Health)
│       ├── services/                               # AuthService, PasswordService, FcmService, AgoraService, EmailService, AI client
│       └── utils/                                  # HttpClient, Governor, WorkerPools, Coalescer, LruCache, RedisCache, JwtUtil, MediaCleanup
│
├── gradle/                                         # Gradle wrapper & libs.versions.toml centralized dependency catalog
├── .github/                                        # Contributing guide, security policy, changelog & issue/PR templates
├── build.gradle.kts · settings.gradle.kts          # Root Gradle build & module configuration
├── LICENSE-MIT · LICENSE-APACHE                    # Dual open-source licensing
└── README.md                                       # Project documentation
```

---

## System Architecture and Workflows

### 1. Request Routing, Caching & Database Access

Every client HTTP request passes through **NGINX**, which terminates edge rate limits, gzip compression, and short-lived micro-caching for anonymous catalog reads. Inside **Drogon**, event-loop threads never block on database or network I/O; instead, requests are admitted through the **Governor** and dispatched to **15 bounded worker pools** (`readPool`, `criticalPool`, `chatPool`, `aiPool`, `moderationPool`, etc.). Hot feed queries check the in-process **L1 LRU cache**, coalesce concurrent misses via a **single-flight Coalescer**, fall back to **Redis L2**, and only then query **PostgreSQL** through **PgBouncer** transaction pooling.

```mermaid
flowchart LR
    A[Android App] --> B[NGINX Edge]
    B --> C[Drogon Event Loop]
    C --> D[Governor & Worker Pools]
    D --> E[L1 LRU + Coalescer]
    E --> F[(Redis L2)]
    E --> G[(PgBouncer / PostgreSQL)]
```

### 2. Real-Time Messaging, Agora Calls & Background Wakeup

Messaging runs over a unified **WebSocket (`/api/v1/ws/chat`)** backed by REST fallbacks and per-conversation sequence numbers (`conversation_seq`) plus idempotency keys so messages are never duplicated or lost on flaky mobile networks. Chat supports text, voice recordings, GPS locations, product cards, images, and files.

For **Voice and Video Calls**, the caller initiates a session over REST (`CallController`), which writes the call record to PostgreSQL, generates an **Agora RTC token** locally via `AgoraService`, and dispatches a **high-priority data-only FCM push** via `FcmService`. Because the payload is data-only with `priority: HIGH`, Android wakes `MyFirebaseMessagingService` even if the app is completely closed, firing a full-screen incoming call notification (`USE_FULL_SCREEN_INTENT`) so the recipient can accept or decline immediately before joining the Agora RTC channel.

```mermaid
flowchart LR
    Caller[Caller Device] -->|REST Initiate + Agora Token| API[Drogon Backend]
    API -->|Store Call + Push Token| DB[(PostgreSQL)]
    API -->|High-Priority Data FCM| FCM[Firebase Cloud Messaging]
    FCM -->|Wake App from Killed State| Callee[Callee Device]
    Caller <-->|Audio / Video Stream| Agora[Agora RTC Cloud]
    Callee <-->|Audio / Video Stream| Agora
```

### 3. Media Upload, Deep Linking & Account Mode Separation

- **Media & Reel Pipeline:** Images and videos are uploaded either directly to **S3/R2-compatible object storage** via backend-signed **SigV4 presigned URLs** (keeping heavy media bytes out of backend RAM) or through the multipart upload endpoint. New listings and Reels commit immediately as `pending`, then run through an asynchronous moderation pool (`ModerationRunner`) before becoming publicly visible.
- **Verified App Links:** Shared product and reel links (`https://ghassanstore.ma/product/{id}` and `/reel/{id}`) are handled by `AndroidManifest.xml` (`autoVerify="true"`), `/.well-known/assetlinks.json`, and `MainActivity` so links opened from external apps launch directly into the corresponding screen inside GhassanStore.
- **Personal vs. Professional Mode:** Newly registered users default to `account_type = 'personal'` (consumer navigation: Home, Reels, Stores, Profile). Activating **Professional Mode** (`POST /api/v1/auth/professional-mode`) upgrades the account in PostgreSQL with store branding and unlocks product/reel publishing (`+`), analytics, content management, and delivery partner tools.

---

## Libraries and Technologies

### Android Client

| Library / Framework | Version | Purpose in GhassanStore |
| :--- | :--- | :--- |
| **Kotlin & Coroutines** | `2.2.10` / `1.10.2` | Primary language and structured concurrency across UI, repositories, and network I/O |
| **Jetpack Compose & Material 3** | BOM `2024.12.01` / `1.13.0` | Declarative UI across 33 screens, dynamic theming, RTL support, and animations |
| **Navigation Compose** | `2.8.5` | Type-safe route graph, bottom bar visibility, drawer navigation, and deep-link routing |
| **Hilt (Dagger)** | `2.60.1` | Compile-time dependency injection for ViewModels, repositories, network clients, and workers |
| **Room** | `2.7.0` | Local SQLite persistence (v21, WAL mode, migrations v5–v21) for offline products, reels, chats, and notifications |
| **Paging 3** | `3.3.6` | Memory-efficient keyset/cursor pagination for product feeds and Reels |
| **Retrofit, OkHttp & Moshi** | `2.11.0` / `4.12.0` / `1.15.2` | REST networking, 4 isolated OkHttp clients (API, token refresh, WebSocket, presigned storage), and KSP JSON adapters |
| **Coil** | `3.0.4` | Async image loading with dedicated memory and disk caches |
| **Media3 (ExoPlayer & Transformer)** | `1.7.1` | Smooth Reels playback with shared 200 MB LRU disk cache and client-side video compression |
| **CameraX & ML Kit / ZXing** | `1.6.2` / `17.3.0` / `3.5.3` | Live QR/barcode scanning (`CameraX` + `ML Kit`) and product QR generation (`ZXing`) |
| **OSMDroid & Play Location** | `6.1.20` / `21.3.0` | Interactive store/product maps and GPS coordinate resolution |
| **Agora RTC SDK** | `4.4.1` | Real-time low-latency voice and video calling |
| **Firebase (Auth, FCM, Crashlytics)** | BOM `33.7.0` | Push notifications, call wakeup payloads, social auth bridge, and crash reporting |
| **Credential Manager** | `1.6.0` | Native Google One-Tap / Sign-In flow |
| **AndroidX Security Crypto** | `1.1.0` | AES256-GCM encrypted token and session storage (`EncryptedSharedPreferences`) |
| **WorkManager** | `2.12.0` | Periodic background sync and resilient foreground Reel upload outbox |
| **Multiplatform Markdown Renderer & Timber** | `0.34.0` / `5.0.1` | Formatted AI assistant responses and structured debug/release logging |
| **JUnit, Robolectric, Roborazzi, Mockito, Truth** | `4.13.2` / `4.16.1` / `1.59.0` | JVM unit tests, Compose screenshot regression tests, and mocking |

### C++20 Backend & Infrastructure

| Library / Tool | Purpose in GhassanStore |
| :--- | :--- |
| **Drogon (`v1.9.14`) + Trantor** | High-throughput asynchronous C++20 HTTP & WebSocket server framework |
| **mimalloc** | Microsoft's high-performance allocator (`LD_PRELOAD`) reducing heap fragmentation and memory footprint |
| **simdjson & JsonCpp** | SIMD-accelerated JSON parsing for incoming payloads and structured JSON tree serialization |
| **libcurl (HTTP/2 + Keep-Alive)** | Persistent `thread_local` HTTP/2 connection reuse for external API calls (FCM, PayPal, AI, Resend) |
| **OpenSSL** | TLS verification, HMAC-SHA256 JWT signing, Agora token signing, SigV4 presigning, and Base64 encoding |
| **Argon2** | Memory-hard password hashing (`Argon2id`) with automatic PBKDF2 legacy rehash upgrades |
| **libpq** | Direct asynchronous/pooled PostgreSQL driver |
| **hiredis & redis-plus-plus (`1.3.15`)** | High-speed C++ Redis client for L2 caching, view counters, and distributed rate/cache keys |
| **xxHash & fmt** | Fast non-cryptographic cache key hashing and type-safe string formatting |

---

## Infrastructure Deep Dive

- **Redis 7.2:** Operates as a `384 MB` bounded L2 cache (`volatile-lru` with AOF persistence) shared across worker pools. It stores serialized product/reel pages, cache version keys for instant invalidation, and a durable reel-view batching queue that flushes aggregated view counts to PostgreSQL periodically rather than hitting the database on every video impression.
- **NGINX 1.27:** Sits in front of Drogon as the single ingress point. It enforces strict per-IP connection and request rate limits, buffers up to `17 MB` uploads, terminates WebSocket upgrades (`/api/v1/ws/chat` and `/v1/ws`), strips internal headers, and serves short-TTL micro-cached responses for anonymous catalog traffic.
- **PostgreSQL 15.7 & PgBouncer:** PostgreSQL acts as the system of record across **49 append-only SQL migrations**, featuring GIN full-text search vectors (`search_vector`), trigram indexes, trigger-maintained denormalized counters, and cursor-friendly composite indexes. **PgBouncer** runs in `transaction` pooling mode (`MAX_CLIENT_CONN=200`, `DEFAULT_POOL_SIZE=20`) to protect PostgreSQL from connection exhaustion under traffic spikes.
- **Docker Compose & Oracle Cloud ARM64:** A three-stage `Ubuntu 24.04` Dockerfile compiles Drogon, `redis-plus-plus`, and the backend binary with `-O2` release flags and strips debug symbols, then drops privileges to a non-root `app` user at runtime. Container CPU and memory limits in `docker-compose.yml` are explicitly balanced for **Oracle Cloud Always Free (`2 OCPU / 12 GB ARM64`)** so the backend, database, Redis, and NGINX coexist without OOM kills or CPU starvation.

---

## License and Author

**Author & Maintainer:** Mohammed Amine Rhassan ([mohammedaminerhassan-spec](https://github.com/mohammedaminerhassan-spec))

This project is dual-licensed under the [MIT License](LICENSE-MIT) and the [Apache License 2.0](LICENSE-APACHE). You may choose either license when using or contributing to this codebase. See [CONTRIBUTING](.github/CONTRIBUTING.md), [Code of Conduct](.github/CODE_OF_CONDUCT.md), [SECURITY](.github/SECURITY.md), and [CHANGELOG](.github/CHANGELOG.md) for project policies.
