# GhassanStore v1 — High-Performance E-Commerce & Social Commerce Ecosystem

[![Engine](https://img.shields.io/badge/Backend-C%2B%2B20%20%7C%20Drogon-00599C?logo=cplusplus)](https://drogon.org)
[![Android](https://img.shields.io/badge/Mobile-Android%20%7C%20Kotlin%20%7C%20Jetpack%20Compose-3DDC84?logo=android)](https://developer.android.com)
[![Database](https://img.shields.io/badge/Database-PostgreSQL%20(Neon)%20%7C%20Redis-4169E1?logo=postgresql)](https://neon.tech)
[![Streaming](https://img.shields.io/badge/RTC-Agora%20RTC%20%7C%20ExoPlayer%20Media3-099CEC)](https://agora.io)
[![License](https://img.shields.io/badge/Architecture-Enterprise%20Reactive%20Non--Blocking-orange)](#system-architecture)

---

## 1. Executive Overview

**GhassanStore v1** is an enterprise-grade, high-throughput social commerce platform engineered for ultra-low latency, massive concurrency, and exceptional resource efficiency. It seamlessly merges a high-performance e-commerce catalog with an Instagram-grade vertical video feed (Reels), real-time peer-to-peer audio/video calls, bidirectional encrypted chat, and an AI-driven merchant assistant.

The backend is built in pure **modern C++20 using the Drogon asynchronous framework** on top of the Trantor non-blocking event-driven runtime. It is engineered from first principles to sustain **100,000+ concurrent active sessions** on lightweight cloud infrastructure (such as an Oracle Cloud Free Tier 2–4 vCPU virtual machine) with near-zero memory footprint, sub-millisecond response times, zero heap allocation churn on the critical path, and strict deterministic memory bounds.

The mobile client is a 100% native **Android application written in Kotlin using Jetpack Compose**, Clean Architecture, MVI/MVVM design patterns, Dagger Hilt dependency injection, Room offline-first caching, and Google Media3 ExoPlayer with optimized hardware decoder budgeting.

```
                      +------------------------------------------+
                      |         Android Client (Kotlin)          |
                      |   Jetpack Compose * Room * Media3 RTC    |
                      +--------------------+---------------------+
                                           |
                              HTTPS / WSS  | (TLS 1.3 / HTTP/2)
                                           v
                      +------------------------------------------+
                      |        Nginx Edge Reverse Proxy          |
                      |  SSL Termination * Static Cache * Rate   |
                      +--------------------+---------------------+
                                           |
                                 UNIX Socket / Loopback
                                           v
                      +------------------------------------------+
                      |       Drogon C++20 Core Backend          |
                      |  Non-Blocking Event Loop * 15 ThreadPools|
                      |  Zero-Copy LRU Splice * Singleflight Coa |
                      +----+-------------------+------------+----+
                           |                   |            |
             +-------------+                   |            +-------------+
             v                                 v                          v
+--------------------------+     +--------------------------+     +--------------------------+
|  PostgreSQL 16 (Neon)    |     |      Redis 7 Cluster     |     |   Agora / FCM / Groq     |
| Connection Pool (Sync)   |     | In-Memory Cache & Burst  |     | External RTC & Push APIs |
+--------------------------+     +--------------------------+     +--------------------------+
```

---

## 2. Core Architectural Highlights & Performance Engineering

### 2.1. Ultra-Low Memory & Zero-Copy Primitives
- **Node Relinking via `std::list::splice`:** All hot LRU caches (JWT verification cache, product cache, reels metadata cache) eliminate memory allocation churn during cache hits. Instead of erasing and reallocating nodes, cache entries are relinked to the head of the LRU queue in $O(1)$ time with **zero heap allocations and zero deallocations**, preventing memory fragmentation and keeping RAM consumption minimal even under millions of requests.
- **Shared In-Memory Payloads:** Cache entries store immutable `std::shared_ptr<const std::string>` instances. When multiple client threads query identical feeds or products, they receive a reference to the same immutable byte buffer, eliminating data duplication in RAM.
- **Singleflight Request Coalescing (`Coalescer`):** When thousands of users request the exact same catalog page or reels cursor during traffic spikes, the backend executes the Neon PostgreSQL query exactly once. Up to **2,048 simultaneous followers** are collapsed onto the single leader execution and fulfilled directly from the leader's payload, reducing database load and thread overhead by orders of magnitude.
- **Adaptive Concurrency Governor (`Governor`):** Protects the backend against cascading failures. Incoming traffic is classified into priority tiers (`Light` up to 8,192, `Normal` up to 1,024, `Heavy` up to 64, `Bulk` up to 16) with RAII slot management and instant load shedding, ensuring the service never crashes or exhausts memory during DDoS or flash sales.
- **Specialized Worker Isolation (`WorkerPools`):** Dedicated worker thread pools isolate CPU-bound tasks (Argon2id password hashing, image validation) from I/O operations (PostgreSQL database queries), real-time WebSockets, push notifications, and external AI calls. The event loop remains 100% non-blocking.

---

## 3. Repository File Structure

```
Ghassanstore/
|-- README.md                               # Comprehensive Project Technical Documentation
|-- build.gradle.kts                        # Root Gradle Build Configuration
|-- settings.gradle.kts                     # Gradle Subproject Registrations
|-- gradle.properties                       # JVM & Kotlin Compiler Flags
|-- gradlew / gradlew.bat                   # Gradle Wrapper Scripts
|
|-- app/                                    # Native Android Mobile Application
|   |-- build.gradle.kts                    # Android Plugins, Dependencies & BuildConfig
|   |-- proguard-rules.pro                  # R8/Proguard Code Shrinking Rules
|   `-- src/
|       `-- main/
|           |-- AndroidManifest.xml         # Android Permissions, Services & Activities
|           |-- java/com/example/
|           |   |-- core/                   # Cross-Cutting Core Utilities
|           |   |   |-- network/            # Network State Monitors & Connectivity
|           |   |   `-- util/               # Media URL Resolvers & String Sanitizers
|           |   |
|           |   |-- data/                   # Data Access & Repository Layer
|           |   |   |-- ai/                 # AI & Groq LLM Client DTOs
|           |   |   |-- auth/               # Auth Token Store & Session State
|           |   |   |-- database/           # Room Database, DAOs & Entities
|           |   |   |   |-- ShopDatabase.kt # Main Room Database Definition
|           |   |   |   |-- ProductDao.kt   # Catalog SQLite Queries
|           |   |   |   |-- ReelDao.kt      # Reels Feed Persistence
|           |   |   |   `-- CartDao.kt      # Offline Shopping Cart Operations
|           |   |   |-- media/              # Media Caching & Hardware Video Budgets
|           |   |   |   |-- ExoPlayerManager.kt # Singleton Media3 Hardware Decoder Pool
|           |   |   |   `-- ExoPlayerCache.kt   # Disk LRU Cache for Video Stream Chunks
|           |   |   |-- network/            # Retrofit 2 Interfaces & OkHttp Interceptors
|           |   |   |   |-- ApiService.kt   # Full REST API Contract
|           |   |   |   |-- AuthInterceptor.kt # Bearer Token & Expiry Handler
|           |   |   |   `-- NetworkModule.kt# Dagger Hilt Providers
|           |   |   `-- repository/         # Data Repositories (SSOT)
|           |   |       |-- ProductStore.kt # Paginated Product Sync & Cursor Cache
|           |   |       |-- ReelStore.kt    # Cursor-based Vertical Video Feed Sync
|           |   |       |-- CartStore.kt    # Cart Aggregations & Sync
|           |   |       `-- AuthStore.kt    # User Identity & Token Lifecycle
|           |   |
|           |   |-- di/                     # Dagger Hilt Dependency Injection Modules
|           |   |   |-- AppModule.kt        # Application Context & Database Singletons
|           |   |   `-- RepositoryModule.kt # Repository Bindings
|           |   |
|           |   `-- ui/                     # Jetpack Compose Presentation Layer
|           |       |-- components/         # Reusable UI Atoms (Buttons, Badges, Modals)
|           |       |-- navigation/         # Navigation Graph & Deep Links
|           |       |-- screens/            # Screen Composables
|           |       |   |-- ExploreScreen.kt# High-Performance Reels Player
|           |       |   |-- HomeScreen.kt   # Staggered Product Grid & Search
|           |       |   |-- ProductDetailScreen.kt # Product View, Reviews & Cart CTA
|           |       |   |-- CartScreen.kt   # Shopping Bag & Checkout Flow
|           |       |   |-- ChatScreen.kt   # Real-time WebSocket Messaging
|           |       |   |-- CallScreen.kt   # Agora 1-on-1 Video & Voice Calling
|           |       |   `-- ProfileScreen.kt# User Account, Addresses & Orders
|           |       `-- theme/              # Material 3 Design System & Colors
|           |
|           `-- res/                        # Android Resources (Drawables, Strings, Icons)
|
`-- backend/                                # High-Performance C++20 Drogon Backend
    |-- CMakeLists.txt                      # C++20 Build Targets & Third-Party Linkages
    |-- Dockerfile                          # Multi-Stage Alpine Linux Container Definition
    |-- docker-compose.yml                  # Full Stack (Nginx + Drogon + Redis + Postgres)
    |-- nginx.conf                          # High-Throughput Edge Reverse Proxy Configuration
    |-- config.json                         # Drogon Runtime, Thread & Network Configuration
    |-- database/                           # PostgreSQL Schema Migrations
    |   |-- 01_schema.sql                   # Base Tables (Users, Products, Categories)
    |   |-- 02_reels.sql                    # Reels, Views, Likes & Comments
    |   |-- 03_chat.sql                     # Conversations, Messages & Read Receipts
    |   |-- 04_orders.sql                   # Orders, Order Items, Payments & Tracking
    |   |-- 05_notifications.sql            # Push Tokens & Notifications History
    |   `-- 07_media_quota.sql              # Storage Quotas & Asset Attachment Tracking
    |
    `-- src/                                # Backend C++ Source Code
        |-- main.cc                         # Drogon Application Entry Point & Wireup
        |
        |-- controllers/                    # Drogon HTTP & WebSocket Controllers
        |   |-- AuthController.cc/.h        # Login, Register, Google OAuth, Refresh
        |   |-- ProductController.cc/.h     # Catalog, Search, Filtering, Categories
        |   |-- ReelController.cc/.h        # Reels Feed, Likes, Comments, Views
        |   |-- MediaController.cc/.h       # Multi-Asset Uploads, Signatures & Quotas
        |   |-- ChatWsController.cc/.h      # Bidirectional WebSocket Chat Engine
        |   |-- ConversationController.cc/.h# Inbox & Message Histories
        |   |-- CallController.cc/.h        # Agora Token Generation & Signaling
        |   |-- OrderController.cc/.h       # Order Processing & PayPal Webhooks
        |   |-- SocialController.cc/.h      # Follows, User Profiles & Feeds
        |   |-- AdminController.cc/.h       # Merchant Admin Management
        |   |-- AiController.cc/.h          # Groq LLM Assistant Integration
        |   `-- MetricsController.cc/.h     # Prometheus-Compatible System Metrics
        |
        |-- services/                       # Business Logic & External Cloud Integrations
        |   |-- AuthService.cc/.h           # Token Generation & Cryptographic Hashing
        |   |-- PasswordService.cc/.h       # Argon2id / Bcrypt Constant-Time Verification
        |   |-- FcmService.cc/.h            # Firebase Cloud Messaging v1 Client
        |   |-- AgoraService.cc/.h          # Dynamic Agora RTC Token Builder
        |   `-- GroqService.cc/.h           # High-Speed LLM Inference Client
        |
        `-- utils/                          # Low-Latency Core Utility Infrastructure
            |-- Governor.h                  # Dynamic Concurrency Limiter & Load Shedder
            |-- WorkerPools.cc/.h           # Thread-Pool Partitioning (15 Dedicated Pools)
            |-- RequestOffload.h            # Non-blocking Thread Hop & Offload Wrappers
            |-- Cache.cc/.h                 # Sharded O(1) Zero-Copy LRU Cache & Redis
            |-- Coalescer.cc/.h             # Singleflight Concurrent Request Consolidator
            |-- JwtUtil.cc/.h               # Fast HMAC-SHA256 Token Parser & Verifier
            |-- FastJson.h                  # High-Speed JSON Parser & Serializer
            |-- RowJson.h                   # PostgreSQL Row-to-JSON Zero-Copy Serializer
            |-- MediaCleanup.cc/.h          # Storage Quota Manager & Orphan Sweeper
            `-- Presign.h                   # AWS S3 / Cloudflare R2 Presigned URLs
```

---

## 4. Backend Architecture: Subsystems & Engineering Detail

```
+-----------------------------------------------------------------------------------+
|                           Drogon Non-Blocking Reactor Core                         |
|                                                                                   |
|  +------------------------+   +------------------------+   +-------------------+  |
|  |     Trantor EventLoop  |   |    Multi-Tenant Auth   |   | Dynamic Governor  |  |
|  |   epoll / kqueue / IOCP|   |  HMAC-SHA256 + Cache   |   | 8192 Light Slots  |  |
|  +-----------+------------+   +-----------+------------+   +---------+---------+  |
+--------------|----------------------------|--------------------------|------------+
               |                            |                          |
               v                            v                          v
+-----------------------------------------------------------------------------------+
|                        Specialized Thread Worker Pools                            |
|                                                                                   |
|  [CPU Pool]       -> Argon2id, SHA-256 Signatures, File Signature Parsing         |
|  [Critical Pool]  -> Orders, Payment Webhooks, High-Value Transactions            |
|  [Media Pool]     -> Multipart Uploads, Quota Reservation, Disk Storage           |
|  [Chat Pool]      -> WebSocket Framing, Presence Tracking, History Lookups         |
|  [Read Pool]      -> Catalog Retrieval, Reels Scrolling, Search Indices           |
|  [AI Pool]        -> Streaming Groq Llama-3 Inference                             |
+-----------------------------------------------------------------------------------+
```

### 4.1. Concurrency Model & Worker Pools
The C++ backend operates on a hybrid event-driven and worker-thread architecture:
1. **Network I/O Loop:** Managed by Drogon's Trantor engine. It handles socket accepts, HTTP parsing, TLS encryption, and response serialization without ever blocking. On an Oracle Cloud Free Tier instance (2 vCPUs), the runtime configures 2 dedicated I/O threads to match physical hardware concurrency.
2. **Partitioned Worker Pools:** Work is offloaded through `::utils::offloadCallback(...)` to specialized worker pools (`WorkerPools.h`), ensuring that slow operations (e.g. disk write or external push notification) never stall catalog reads or chat WebSockets:
   - `cpuPool()`: Intensive cryptographic algorithms (Argon2id hashing).
   - `criticalPool()`: Order creation, payment transactions.
   - `readPool()`: Database queries for products, categories, reviews.
   - `mediaPool()`: Disk operations, storage quota tracking, file headers validation.
   - `chatPool()`: Message fanout and delivery.
   - `notificationPool()`: FCM HTTP v1 push notifications.
   - `aiPool()`: Groq LLM completions.

### 4.2. Memory Management & Zero-Allocation Caching
The application incorporates a two-tier caching hierarchy:
- **Tier 1 (Sharded In-Memory Zero-Copy LRU):**
  Divided into multiple shards (`kShards = 16` or `32`) using `std::hash` to prevent mutex contention across worker threads.
  Each shard manages an `std::unordered_map` and an `std::list`. Node movements are performed strictly using `std::list::splice(...)`. Cache hits incur **0 heap allocations**, allowing continuous 50k+ RPS with virtually zero garbage collection or malloc overhead.
- **Tier 2 (Distributed Redis 7):**
  Utilized for token blacklists, burst rate-limiting (`redisUploadBurst`), and shared multi-instance invalidation keys (`LruCache::incrementReelVersion()`, `incrementProductVersion()`).

### 4.3. High-Throughput Request Coalescing
When a trending Reel or new flash sale item goes viral, hundreds of users request the identical resource at the same instant. The `Coalescer` captures all duplicate requests using an in-memory registry:
1. **Leader Election:** The first request acquires the `Role::Leader` role and dispatches the database query.
2. **Follower Suspension:** Subsequent requests with the same key attach their callback as `Role::Follower` (up to 2,048 waiters).
3. **Atomic Broadcast:** When the leader finishes, the payload is published to all waiting client callbacks simultaneously outside the lock.
4. **Grace Window:** The result remains marked `Ready` for an extra 250ms, resolving subsequent requests instantly from memory.

### 4.4. Media Pipeline & Storage Modes
The backend provides two media streaming modes:
1. **Direct Cloud Object Storage (S3 / Cloudflare R2):** The client requests a presigned PUT URL via `POST /api/v1/media/presign`. The client streams bytes directly to object storage, completely bypassing the backend server's RAM and CPU.
2. **Local Zero-Copy Pipeline:** The client uploads media via multipart form data (`POST /api/v1/media/upload?type=reel`). The backend:
   - Verifies disk storage reserve (ensuring at least 128MB headroom).
   - Enforces user storage quotas atomically via PostgreSQL stored procedures (`reserve_upload_bytes`).
   - Validates file headers (magic bytes) to ensure file integrity (e.g., MP4 `ftyp` box, JPEG `FF D8 FF`, PNG `89 50 4E 47`).
   - Stores files directly in `/var/www/uploads/products/` where **Nginx serves them with `open_file_cache`, `sendfile`, and `Cache-Control: public, immutable`**, achieving raw kernel-level zero-copy transmission.

### 4.5. Real-Time Chat & Agora RTC Services
- **WebSocket Protocol:** `ChatWsController` provides sub-5ms latency message delivery, live typing status, and read receipts over persistent WebSocket connections (`/api/v1/chat/ws`). Heartbeats (`ping`/`pong`) maintain connection health across NAT gateways.
- **Agora Audio/Video RTC:** `CallController` issues dynamically signed Agora tokens with custom channel permissions and role-based expiration for crystal-clear 1-on-1 audio and video calling.

---

## 5. Android Client Architecture (Kotlin & Jetpack Compose)

```
+-----------------------------------------------------------------------------------+
|                                 UI Layer (Jetpack Compose)                        |
|                                                                                   |
|  [ExploreScreen]        [HomeScreen]       [ChatScreen]        [CallScreen]       |
|  Vertical Reels Pager   Staggered Catalog  Real-Time Chat      Agora RTC Stream   |
+----------------------------------+------------------------------------------------+
                                   |
                                   v
+-----------------------------------------------------------------------------------+
|                                ViewModel / MVI Layer                              |
|                                                                                   |
|  StateFlow<UiState> * Coroutines * Channel<UiEvent> * Hilt ViewModel Injection    |
+----------------------------------+------------------------------------------------+
                                   |
                                   v
+-----------------------------------------------------------------------------------+
|                           Repository / Store Layer (SSOT)                         |
|                                                                                   |
|  [ReelStore]            [ProductStore]     [CartStore]         [AuthStore]        |
|  Cursor-Based Paging    Cursor-Based Paging Optimistic Cart    Encrypted Session  |
+-------------------+------------------------------+--------------------------------+
                    |                              |
                    v                              v
+------------------------------------+  +-------------------------------------------+
|          Local Persistence         |  |             Network / Remote              |
|                                    |  |                                           |
|  Room SQLite DB * EncryptedPrefs   |  |  Retrofit 2 * OkHttp 4 * ExoPlayer Media3 |
+------------------------------------+  +-------------------------------------------+
```

### 5.1. UI Architecture & Jetpack Compose
- **100% Declarative UI:** Fully composed with Android Jetpack Compose and Material 3 design tokens. No legacy XML views.
- **Predictable State Flow:** Screens observe immutable `StateFlow<UiState>` models exposed by Android `ViewModel` instances, ensuring state consistency across screen rotations and process death.

### 5.2. Smooth Vertical Video Engine (ExploreScreen & Media3)
- **Instagram-Grade Smoothness:** Built with `VerticalPager` displaying full-screen vertical video reels.
- **Hardware Decoder Budgeting (`ReelPlayerBudget`):** Android hardware decoders are constrained by device chipset limitations. The client enforces a strict budget (maximum 3 concurrent `ExoPlayer` instances).
- **Active Reel Priority:** The reel currently displayed (`isActive == true`) receives absolute priority to acquire player permits. Off-screen adjacent pages prepare media sources without hogging hardware decoders, guaranteeing immediate video playback without stalls or black frames.
- **Dual-Layer Video Caching:** `ExoPlayerCache` maintains a dedicated disk LRU cache (`SimpleCache`) backed by `CacheDataSource.Factory()`. As soon as a video chunk is downloaded, subsequent replays are served directly from flash memory.

### 5.3. Offline-First Synchronization & Cursor Pagination
- **Room Database as Single Source of Truth:** `ProductStore` and `ReelStore` utilize cursor-based pagination (`X-Next-Cursor`, `X-Has-More`).
- **Atomic Batch Upserts:** Data returned from the backend is persisted in Room within an atomic transaction before updating UI state, ensuring offline access to previously loaded products and reels.

---

## 6. Nginx Edge Reverse Proxy Configuration

Nginx acts as the secure, high-throughput edge router in front of the C++ Drogon service:
- **SSL/TLS 1.3 Termination:** High-security cipher suites, HTTP/2 multiplexing, and OCSP stapling.
- **Static Asset Direct Serving:** Images and videos residing in `/uploads/products/` bypass the C++ application entirely. Nginx serves them using the Linux `sendfile` kernel call, enabling high transfer rates with minimal CPU usage.
- **Rate Limiting & Anti-DDoS:**
  - `limit_req_zone` protects auth endpoints from brute-force attempts.
  - `limit_conn` bounds concurrent media streaming connections per IP.
- **WebSocket Upgrade Routing:** `/api/v1/chat/ws` is seamlessly upgraded to bidirectional HTTP/1.1 WebSockets with extended read/send timeouts.

---

## 7. Technology Stack Summary

| Domain | Technology / Library | Purpose |
| :--- | :--- | :--- |
| **Backend Core** | C++20 | Native compilation, extreme memory control, zero overhead |
| **Backend Framework** | Drogon Framework | Async HTTP/1.1, HTTP/2, WebSocket server engine |
| **I/O Engine** | Trantor | Non-blocking epoll/kqueue/IOCP event loop |
| **Primary Database** | PostgreSQL 16 (Neon Serverless) | Relational integrity, ACID transactions, JSONB support |
| **In-Memory Cache** | Redis 7 | Distributed cache, upload burst limiter, token blacklist |
| **Edge Proxy** | Nginx | Reverse proxy, static file sendfile, rate limiting, SSL |
| **Push Notifications**| Firebase Cloud Messaging (FCM v1)| OAuth2-authenticated Google push notifications via libcurl |
| **Real-time Audio/Video**| Agora RTC SDK | Low-latency voice/video calling tokens and signaling |
| **AI LLM Inference** | Groq Cloud API (Llama 3) | Sub-second AI response streaming for merchant support |
| **Security & Cryptography**| OpenSSL 3.0 / Argon2 | HMAC-SHA256 JWT, Argon2id password hashing |
| **Mobile Core** | Kotlin 2.x | Type-safe native Android language |
| **Mobile UI** | Jetpack Compose + Material 3 | Modern declarative reactive UI framework |
| **Architecture** | Clean Architecture + MVI/MVVM | Decoupled UI, Domain, and Data persistence layers |
| **Dependency Injection**| Dagger Hilt | Compile-time dependency injection |
| **Local Persistence**| Android Room (SQLite) | Offline-first reactive local database |
| **Media Engine** | Google AndroidX Media3 ExoPlayer | Video streaming, hardware decoding, chunk caching |
| **Networking** | Retrofit 2 + OkHttp 4 | Type-safe REST client with custom interceptors |

---

## 8. Deployment & Environment Configuration

### 8.1. Environment Variables (`backend/.env`)

```ini
# Runtime Environment
ENV=prod
PORT=8080
DROGON_THREADS=4

# Database Connection (Neon PostgreSQL)
DATABASE_URL=postgres://user:password@ep-sample-pooler.eu-central-1.aws.neon.tech/ghassanstore?sslmode=require

# In-Memory Cache (Redis)
REDIS_HOST=127.0.0.1
REDIS_PORT=6379
REDIS_PASSWORD=your_strong_redis_password

# Authentication & Cryptography
JWT_SECRET=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef

# Traffic & Concurrency Control
GOVERNOR_LIGHT_LIMIT=8192
GOVERNOR_NORMAL_LIMIT=1024
GOVERNOR_HEAVY_LIMIT=64
GOVERNOR_BULK_LIMIT=16

# Media & Storage Configuration
STORAGE_MODE=local
UPLOAD_DIR=/var/www/uploads
CDN_BASE_URL=https://api.ghassanstore.ma
MEDIA_PURGE_RETAIN_DAYS=7
MEDIA_ORPHAN_GRACE_DAYS=1

# External Service Credentials
FCM_PROJECT_ID=ghassanstore-76c33
FCM_SERVICE_ACCOUNT_JSON=/app/ghassanstore-firebase-adminsdk.json
AGORA_APP_ID=your_agora_app_id
AGORA_APP_CERTIFICATE=your_agora_app_certificate
GROQ_API_KEY=gsk_your_groq_api_key
```

### 8.2. Oracle Cloud Free Tier Production Sizing
- **Virtual Machine:** Oracle Cloud VM.Standard.A1.Flex (2 to 4 Ampere A1 vCPUs, 12GB to 24GB RAM).
- **Backend Thread Tuning:**
  - `DROGON_THREADS=2` or `4` (1:1 mapping to physical vCPU cores).
  - PostgreSQL Connection Pool: 20 to 32 connections max.
- **Estimated Throughput:** Sustains **15,000 to 25,000 HTTP Requests/Second** for cached reads and feeds, with sub-2 millisecond p99 response times and total idle RAM usage under **120 MB**.

---

## 9. Security & Hardening Specifications

1. **Strict Content-Length & Body Inspection:**
   - Maximum HTTP body size is capped at 17MB on Drogon and Nginx.
   - In-memory body buffer is constrained to 1MB (`setClientMaxMemoryBodySize`), automatically spilling larger multipart payloads to temporary disk storage to prevent RAM exhaustion.
2. **Path Traversal & Header Injection Protections:**
   - File uploads strictly sanitize filenames, stripping directory separators (`/`, `\`, `..`), control characters, and limiting extension lengths to approved media formats.
3. **OWASP Hardened Security Headers:**
   - `X-Content-Type-Options: nosniff`
   - `X-Frame-Options: DENY`
   - `Content-Security-Policy: default-src 'none'; frame-ancestors 'none'`
   - `Strict-Transport-Security: max-age=63072000; includeSubDomains; preload`
4. **Constant-Time Cryptographic Verification:**
   - JWT signature verification and password token matching enforce `CRYPTO_memcmp` to eliminate side-channel timing attack vectors.
