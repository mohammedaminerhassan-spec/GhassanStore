# 🛍️ GhassanStore v1
### High-Performance E-Commerce & Social Commerce Ecosystem

<p align="left">
  <img src="https://img.shields.io/badge/Android-Native-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android Native" />
  <img src="https://img.shields.io/badge/Kotlin-2.2.10-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/Backend-C%2B%2B20-00599C?style=for-the-badge&logo=cplusplus&logoColor=white" alt="C++20" />
  <img src="https://img.shields.io/badge/Framework-Drogon-20232A?style=for-the-badge" alt="Drogon" />
  <img src="https://img.shields.io/badge/Database-PostgreSQL%2015-4169E1?style=for-the-badge&logo=postgresql&logoColor=white" alt="PostgreSQL" />
  <img src="https://img.shields.io/badge/Cache-Redis%207.2-DC382D?style=for-the-badge&logo=redis&logoColor=white" alt="Redis" />
  <img src="https://img.shields.io/badge/Infrastructure-Docker-2496ED?style=for-the-badge&logo=docker&logoColor=white" alt="Docker" />
  <img src="https://img.shields.io/badge/Reverse%20Proxy-NGINX-009639?style=for-the-badge&logo=nginx&logoColor=white" alt="NGINX" />
</p>

GhassanStore is a native Android commerce and social-commerce application backed by a modern C++20 service. The product combines a merchant/product marketplace with short-form video (Reels), social interactions, persistent chat, audio/video calling, notifications, payments, and AI-assisted merchant workflows.

The repository contains two primary application surfaces:

- **Android client** — Kotlin, Jetpack Compose, layered presentation/domain/data code, local persistence, background synchronization, media playback and capture, and real-time client connections.
- **Backend platform** — C++20 and Drogon/Trantor, with HTTP and WebSocket endpoints, PostgreSQL persistence, Redis-backed caching, bounded worker pools, media handling, and integrations with external services.

---

## 🧭 Product scope

| Area | Capabilities represented in the codebase |
|---|---|
| 🛒 Commerce | Product catalog, product details, categories, merchant profiles, favorites, product creation and management |
| 🧑‍💼 Merchant workspace | Merchant dashboard, sales/marketplace analytics, subscriptions, profile and content management |
| 🎞️ Social video | Vertical Reels feed, video preparation, upload tracking, views, likes, comments, moderation and media delivery |
| 💬 Messaging | Conversations, text and media messages, product/location sharing, typing state, read receipts, online presence and WebSocket updates |
| 📞 Live communication | Incoming/outgoing call flows, call history, signaling and Agora-powered audio/video sessions |
| 🔔 Notifications | Push registration, Firebase Cloud Messaging, in-app notifications and notification intelligence |
| 🧠 AI features | AI chat/merchant assistance, product and image analysis, semantic search, recommendations, feed ranking, analytics and content moderation |
| 💳 Payments | PayPal API integration, payment/order state handling, subscription flows and webhook-related backend functionality |
| 🔐 Identity & trust | Account registration/login, provider sign-in integrations, JWT access/refresh tokens, password hashing, secure client-side token storage and content moderation |

Feature availability depends on the corresponding backend configuration and external provider credentials.

---

## 🏛️ System architecture

GhassanStore is organized as a native mobile client communicating with a separately deployable API platform. The API is placed behind an NGINX reverse proxy; the Compose topology can expose that proxy through a Cloudflare Tunnel or an ngrok tunnel profile.

```mermaid
flowchart TB
    subgraph CLIENT["📱 Android application"]
        UI["Compose UI · Screens · Navigation"]
        VM["ViewModels · UI State"]
        DOMAIN["Domain Models · Use Cases · Repository Contracts"]
        DATA["Data Repositories · Mappers"]
        LOCAL[("Room · Local Cache")]
        NET["Retrofit / OkHttp"]
        WS["OkHttp WebSocket"]
        MEDIA["Media3 · CameraX · Media Preparation"]
        PUSH["Firebase Messaging"]
        UI --> VM --> DOMAIN --> DATA
        DATA <--> LOCAL
        DATA --> NET
        DATA --> WS
        MEDIA --> DATA
        PUSH --> VM
    end

    subgraph EDGE["🌐 Edge / ingress"]
        TUNNEL["Cloudflare Tunnel / ngrok (optional profiles)"]
        NGINX["NGINX · Reverse Proxy · Limits · Cache"]
        TUNNEL --> NGINX
    end

    subgraph API["⚙️ C++ backend"]
        DROGON["Drogon HTTP Runtime"]
        WSAPI["Drogon WebSocket Endpoints"]
        CTRL["Controllers"]
        SVC["Services"]
        UTIL["Worker Pools · Governor · Cache · Security · Media Utilities"]
        DROGON --> CTRL
        WSAPI --> CTRL
        CTRL --> SVC
        CTRL --> UTIL
        SVC --> UTIL
    end

    subgraph DATASTORE["🗄️ Persistence"]
        PG[("PostgreSQL / Neon")]
        REDIS[("Redis")]
        ROOMNOTE["Room remains on-device"]
    end

    subgraph PROVIDERS["🔌 External integrations"]
        GROQ["Groq · AI / moderation"]
        AGORA["Agora · RTC"]
        FCM["Firebase Cloud Messaging"]
        PAYPAL["PayPal"]
        EMAIL["Resend · Email"]
        GOOGLE["Google identity"]
        FB["Facebook identity"]
        OBJECT["S3-compatible object storage (optional direct-upload path)"]
    end

    NET --> TUNNEL
    WS --> TUNNEL
    NGINX --> DROGON
    NGINX --> WSAPI
    SVC --> PG
    UTIL --> PG
    UTIL <--> REDIS
    SVC --> GROQ
    SVC --> AGORA
    SVC --> FCM
    SVC --> PAYPAL
    SVC --> EMAIL
    SVC --> GOOGLE
    SVC --> FB
    MEDIA -. optional presigned upload .-> OBJECT
```

### Request and data boundaries

1. **Client interaction:** Compose screens collect user actions and observe state exposed by ViewModels.
2. **Application rules:** ViewModels call domain use cases and repository contracts rather than owning persistence or transport details.
3. **Data coordination:** Repository implementations combine API operations, Room-backed local data, mapping, caching and synchronization.
4. **Transport:** REST requests use Retrofit/OkHttp; chat and live event signaling use a dedicated OkHttp WebSocket client.
5. **Ingress:** NGINX fronts the backend, handles reverse proxying, request/connection limits, compression, cache policy and WebSocket proxying.
6. **Backend execution:** Drogon handles HTTP and WebSocket traffic; controllers coordinate service logic, asynchronous work and bounded utility/worker subsystems.
7. **Persistence and integrations:** PostgreSQL stores durable application data; Redis provides a separate cache layer when enabled. Provider integrations are isolated behind backend services.

---

## ⚙️ Backend architecture

### Runtime and application layers

The server is implemented in **C++20** and uses **Drogon**, whose networking/runtime layer is based on **Trantor**.

| Layer | Main source area | Responsibility |
|---|---|---|
| Application entry | `backend/src/main.cc` | Runtime initialization, configuration checks, service setup, lifecycle and maintenance tasks |
| HTTP / WebSocket controllers | `backend/src/controllers/` | API endpoint handling for authentication, products, reels, social actions, chat, calls, media, payments, analytics, AI, moderation, administration and health |
| Provider/domain services | `backend/src/services/` | Authentication, password hashing, email, FCM, Agora and Groq integration |
| Runtime utilities | `backend/src/utils/` | Configuration, JWT, caching, JSON handling, async workers, worker pools, request offload, governor, media cleanup, presigning, structured logging and shared request utilities |
| Build definition | `backend/CMakeLists.txt` | C++20 target, native dependencies, compiler/linker configuration and optional backend unit-test target |

### Backend execution model

The backend separates network-facing request handling from selected CPU-, I/O- and provider-bound work. The source includes dedicated worker-pool categories and bounded queue capacities, alongside a governor that distinguishes work by load class. This design makes overload handling and resource limits explicit instead of allowing every request to create unbounded background work.

The runtime utility layer includes:

- **Worker pools and asynchronous workers** for dispatching work away from the request path.
- **Governor and bounded queues** for admission control and load-class-aware limits.
- **Cache subsystem** with an in-process cache and optional Redis integration.
- **Request offload and coalescing utilities** for coordinating expensive or duplicate work.
- **JSON utilities** using simdjson for request parsing, with JsonCpp also linked by the backend.
- **JWT and authentication utilities** plus password hashing services.
- **Media cleanup and upload utilities**, including upload accounting and an optional presigned object-storage path.
- **Structured logging and log-volume controls** for operational visibility.

### HTTP and real-time API surface

The API is versioned under `/api/v1`. The controller declarations include these representative endpoint groups:

| API area | Examples visible in controller declarations |
|---|---|
| 🔐 Authentication | `/api/v1/auth/login`, `/register`, `/refresh`, `/me`, password reset and provider sign-in endpoints |
| 🛍️ Products | `/api/v1/products` and `/api/v1/products/{id}` |
| 🎞️ Reels | `/api/v1/reels`, `/api/v1/reels/{id}`, view tracking and social actions |
| 💬 Chat / events | WebSocket paths `/api/v1/ws/chat`, `/v1/ws`, `/ws/chat` and `/api/v1/ws/analytics` |
| 📞 Calls | `/api/v1/calls/initiate`, call response/end and call history |
| 🖼️ Media | `/api/v1/media/upload`, `/api/v1/media/presign`, `/api/v1/media/complete` |
| 👥 Social | Follow/unfollow, user listing, notifications, Reel comments and likes |

The endpoint examples above are representative rather than a complete API reference.

---

## 📱 Android application architecture

The Android client is a **native Kotlin application** built with **Jetpack Compose** and Material 3. Its source tree separates presentation, domain contracts and data implementations.

### Application layers

| Layer | Source area | Role |
|---|---|---|
| Application bootstrap | `app/` and `GhassanStoreApplication.kt` | Application lifecycle and dependency-injection initialization |
| Presentation | `ui/screens/`, `ui/components/`, `ui/navigation/` | Compose screens, reusable UI components, navigation and visual system |
| State orchestration | `ui/viewmodel/`, `ui/state/` | Screen state, user actions and lifecycle-aware state exposure |
| Domain | `domain/model/`, `domain/repository/`, `domain/usecase/` | Business-facing models, repository contracts and use cases |
| Data | `data/repository/`, `data/ai/`, `data/media/`, `data/calls/`, `data/push/`, `data/websocket/` | API clients, repository implementations, local/remote data coordination and integrations |
| Core platform services | `core/di/`, `core/security/`, `core/localization/`, `core/util/` | Hilt modules, secure storage, localization, shared errors/results and utilities |
| Local database | `data/database/` | Room entities, DAOs, database configuration and migrations |
| Background work | `data/sync/` | WorkManager-based synchronization and upload processing |

### Presentation and state

- **Jetpack Compose** provides declarative screens and reusable UI.
- **Material 3** is used for the Android design system.
- **Navigation Compose** coordinates application destinations.
- **ViewModels** expose screen state and coordinate user actions.
- **Hilt** supplies dependency injection across application and navigation scopes.
- Lifecycle-aware Compose state collection connects the UI to ViewModel state.

### Domain and data separation

Domain repository interfaces and use cases separate application behavior from transport and storage implementations. The data layer contains repository implementations, DTOs, API services, mappers, local entities and dedicated integration components. This allows UI state and application rules to remain distinct from Retrofit calls, WebSocket events and Room persistence.

### Offline-capable local data

**Room** stores local application data such as products, merchants, Reels, conversations, messages, followers, notifications and AI cache records. Paging integrations support paged data access. Dedicated synchronization components and workers coordinate background updates and Reel upload work.

### Networking

The client uses separate transport responsibilities:

- **Retrofit** for typed REST API interfaces.
- **OkHttp** for HTTP connections, interceptors, authentication refresh and dedicated network clients.
- **Moshi** with generated adapters for JSON serialization.
- A dedicated **OkHttp WebSocket** client for chat events and call signaling.
- A separate storage client for long-running direct uploads, keeping object-storage traffic separate from authenticated API requests.

---

## 🎞️ Media, messaging and live communication

### Short-form video and media pipeline

The mobile media layer combines **AndroidX Media3** and Android media APIs:

- **Media3 ExoPlayer** handles video playback.
- **Media3 Transformer** provides the Reel preparation/export pipeline.
- **Media3 cache/data-source components** support media caching.
- **CameraX** supplies camera capture components.
- **MediaMetadataRetriever** is used to inspect source media metadata.
- **WorkManager** coordinates background upload/synchronization work.
- The Reel preparation code defines output constraints, including a 480 px short edge, 854 px long edge and a 30 FPS target, and reports preparation/compression metadata.

The backend media layer handles upload endpoints, upload quotas, media registration/cleanup and local media storage. Its presigning utility supports a separate direct-to-object-storage upload route when the required S3-compatible credentials are configured. The backend source explicitly retains local media storage as the default byte-storage behavior; configuring a CDN URL alone does not turn it into an object-storage backend.

### Real-time messaging

The Android WebSocket client exposes typed events for:

- New messages and conversation updates
- Typing indicators
- Read receipts
- Online/offline presence
- Call signaling
- Connection state, errors and authentication expiry

The client also maintains conversation subscriptions and reconnect behavior. Message data is persisted locally through the Room-backed data layer, while the backend WebSocket controller owns the server-side real-time endpoint surface.

### Audio/video calling

The application includes call-session management, foreground call service components, incoming-call UI and call signaling. **Agora RTC** is integrated for real-time audio/video communication; the backend includes an Agora service and token endpoint.

---

## 🧠 AI and intelligent commerce

The repository includes an AI feature family spanning Android domain contracts, use cases, repositories, DTOs, ViewModels and backend provider services.

| AI capability | Client-side implementation areas |
|---|---|
| AI assistant / chat | AI API service, chat DTOs, AI ViewModel and AI chat screen |
| Product understanding | Product analysis repository and product-analysis use cases |
| Image understanding | Vision repository and image-analysis use case |
| Semantic search | Semantic-search repository and use case |
| Recommendations | Recommendation repository and recommendation use case |
| Product/feed ranking | Search-ranking repository and feed-ranking use case |
| Merchant intelligence | Dashboard and marketplace analytics repositories |
| Smart notifications | Notification-intelligence repository and smart-notification service |
| Content moderation | Moderation API/repository and moderation use cases |

The backend integrates with **Groq** for assistant and moderation provider requests. The environment template separates assistant and moderation API keys and allows model names to be configured independently. Provider credentials and model availability are deployment configuration, not bundled model weights.

---

## 🗄️ Data architecture

### Server-side persistence

The backend uses **PostgreSQL** as its relational system of record. The environment template supports a PostgreSQL connection URL and documents managed PostgreSQL/Neon as well as a local PostgreSQL service profile.

The schema includes durable data groups for:

- Merchant identities and profiles
- Products and catalog/search metadata
- Reels, comments, likes and followers
- Conversations and messages
- Notifications and push tokens
- Calls and call history
- Subscriptions and payments
- Delivery-related records
- AI cache and chat history
- Authentication identities, refresh tokens and email-verification records

Indexes in the schema support common lookup, timeline/feed, relationship, search and cursor-pagination access patterns. The database directory also contains a sequence of numbered hardening, integrity, performance, indexing, moderation, media and maintenance migrations.

### Redis

**Redis 7.2** is part of the Compose stack and is used by the backend as an optional cache integration. The CMake configuration enables the Redis L2 integration when both **hiredis** and **redis-plus-plus** are available at build time.

### Android local persistence

**Room** provides device-local entities and DAO-backed access. The local store supports cached content and app data independently of the server-side PostgreSQL database; the two databases have different roles and are not interchangeable.

---

## 🔐 Security and reliability architecture

Security controls are implemented across the mobile, backend and infrastructure layers.

| Boundary | Implemented mechanisms represented in the repository |
|---|---|
| Authentication | JWT access/refresh flow, refresh-token persistence and token refresh handling |
| Passwords | Dedicated password service; Argon2 support is enabled when the native library is available, with PBKDF2 fallback |
| Android secrets | Android secure-storage abstraction, build-time secret handling and optional API certificate pinning |
| API protection | Authentication guards, rate limiting and request validation utilities |
| Moderation | Backend moderation integration and fail-closed moderation configuration |
| Uploads | Upload quotas, media registration/cleanup, size limits and optional presigned upload flow |
| Database | Constraints, unique indexes, idempotency-related fields and incremental hardening migrations |
| Reverse proxy | NGINX request/connection limits, request-size controls, upstream timeouts and cache privacy handling |
| Runtime resources | Bounded worker queues, worker-pool sizing, container memory/CPU limits and health checks |
| Observability | Structured backend logs, NGINX access logging and Firebase Crashlytics integration |

Optional native dependencies are feature-gated in the backend build: Argon2 enables Argon2id hashing when present; hiredis plus redis-plus-plus enables Redis L2; xxHash enables the fast shard-hashing path; mimalloc can be selected explicitly.

---

## 🌐 Infrastructure and deployment topology

The backend Compose definition describes a containerized, single-host stack with resource limits and health checks.

| Component | Role |
|---|---|
| 🧱 Backend container | C++20/Drogon API process |
| 🚦 NGINX | Reverse proxy, HTTP policy, caching, compression, rate/connection limits and WebSocket proxying |
| 🟥 Redis | Cache service |
| 🐘 PostgreSQL | Optional local database profile; managed PostgreSQL/Neon can be configured instead |
| 🔀 PgBouncer | Optional local database profile for transaction pooling |
| ☁️ Cloudflare Tunnel | Optional named tunnel profile in front of NGINX |
| 🌍 ngrok | Optional tunnel profile for alternate ingress/testing |

The Compose configuration defines a constrained resource profile and explicit health checks. The production override tunes worker counts and queue capacities for a small Oracle Cloud ARM instance; those values are deployment settings, not a claim that the application has been benchmark-certified for a particular throughput.

---

## 🧰 Technology stack

The badges below summarize the primary languages, frameworks and external systems referenced by the project manifests and source tree.

### Core languages and build systems

<p>
  <img src="https://img.shields.io/badge/C%2B%2B-20-00599C?style=flat-square&logo=cplusplus&logoColor=white" alt="C++20" />
  <img src="https://img.shields.io/badge/Kotlin-2.2.10-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/SQL-PostgreSQL-4169E1?style=flat-square&logo=postgresql&logoColor=white" alt="SQL" />
  <img src="https://img.shields.io/badge/CMake-Native%20Build-064F8C?style=flat-square&logo=cmake&logoColor=white" alt="CMake" />
  <img src="https://img.shields.io/badge/Gradle-Kotlin%20DSL-02303A?style=flat-square&logo=gradle&logoColor=white" alt="Gradle Kotlin DSL" />
</p>

### Android and mobile

<p>
  <img src="https://img.shields.io/badge/Android-Native-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android" />
  <img src="https://img.shields.io/badge/Jetpack%20Compose-UI-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/Material%203-Design-6750A4?style=flat-square" alt="Material 3" />
  <img src="https://img.shields.io/badge/AndroidX%20Navigation-Routing-3DDC84?style=flat-square&logo=android" alt="Navigation Compose" />
  <img src="https://img.shields.io/badge/Room-Local%20Database-59666C?style=flat-square&logo=android" alt="Room" />
  <img src="https://img.shields.io/badge/Hilt-Dependency%20Injection-34A853?style=flat-square" alt="Hilt" />
  <img src="https://img.shields.io/badge/WorkManager-Background%20Work-3DDC84?style=flat-square&logo=android" alt="WorkManager" />
  <img src="https://img.shields.io/badge/Paging-Paged%20Data-3DDC84?style=flat-square&logo=android" alt="Paging" />
</p>

### Android networking, serialization and concurrency

<p>
  <img src="https://img.shields.io/badge/Retrofit-HTTP%20Client-48B983?style=flat-square" alt="Retrofit" />
  <img src="https://img.shields.io/badge/OkHttp-HTTP%20%26%20WebSocket-3C873A?style=flat-square" alt="OkHttp" />
  <img src="https://img.shields.io/badge/Moshi-JSON-8A4182?style=flat-square" alt="Moshi" />
  <img src="https://img.shields.io/badge/Kotlin%20Coroutines-Asynchronous%20Work-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin Coroutines" />
  <img src="https://img.shields.io/badge/Coil%203-Image%20Loading-6E56CF?style=flat-square" alt="Coil 3" />
</p>

### Media, camera, location and communication

<p>
  <img src="https://img.shields.io/badge/AndroidX%20Media3-ExoPlayer%20%26%20Transformer-3DDC84?style=flat-square&logo=android" alt="AndroidX Media3" />
  <img src="https://img.shields.io/badge/CameraX-Camera-3DDC84?style=flat-square&logo=android" alt="CameraX" />
  <img src="https://img.shields.io/badge/ML%20Kit-Barcode%20Scanning-4285F4?style=flat-square" alt="ML Kit" />
  <img src="https://img.shields.io/badge/ZXing-QR%20%26%20Barcode-000000?style=flat-square" alt="ZXing" />
  <img src="https://img.shields.io/badge/OSMDroid-Maps-2E7D32?style=flat-square" alt="OSMDroid" />
  <img src="https://img.shields.io/badge/Google%20Play%20Services-Location-4285F4?style=flat-square&logo=googleplay&logoColor=white" alt="Google Play Services Location" />
  <img src="https://img.shields.io/badge/Agora-RTC-099DFD?style=flat-square" alt="Agora RTC" />
</p>

### Backend runtime and native libraries

<p>
  <img src="https://img.shields.io/badge/Drogon-C%2B%2B%20Web%20Framework-20232A?style=flat-square" alt="Drogon" />
  <img src="https://img.shields.io/badge/Trantor-Event%20Driven%20Runtime-20232A?style=flat-square" alt="Trantor" />
  <img src="https://img.shields.io/badge/simdjson-JSON%20Parsing-000000?style=flat-square" alt="simdjson" />
  <img src="https://img.shields.io/badge/JsonCpp-JSON%20Library-000000?style=flat-square" alt="JsonCpp" />
  <img src="https://img.shields.io/badge/libcurl-HTTP%20Client-073551?style=flat-square&logo=curl&logoColor=white" alt="libcurl" />
  <img src="https://img.shields.io/badge/OpenSSL-Cryptography-721412?style=flat-square&logo=openssl&logoColor=white" alt="OpenSSL" />
  <img src="https://img.shields.io/badge/fmt-Formatting-00599C?style=flat-square" alt="fmt" />
  <img src="https://img.shields.io/badge/libpq-PostgreSQL%20Client-4169E1?style=flat-square&logo=postgresql&logoColor=white" alt="libpq" />
  <img src="https://img.shields.io/badge/hiredis-Redis%20Client-DC382D?style=flat-square&logo=redis&logoColor=white" alt="hiredis" />
  <img src="https://img.shields.io/badge/redis%2B%2B-C%2B%2B%20Redis%20Client-DC382D?style=flat-square&logo=redis&logoColor=white" alt="redis-plus-plus" />
  <img src="https://img.shields.io/badge/Argon2-Password%20Hashing-4B5563?style=flat-square" alt="Argon2" />
  <img src="https://img.shields.io/badge/mimalloc-Allocator-4B5563?style=flat-square" alt="mimalloc" />
  <img src="https://img.shields.io/badge/xxHash-Fast%20Hashing-4B5563?style=flat-square" alt="xxHash" />
</p>

### Data, infrastructure and edge

<p>
  <img src="https://img.shields.io/badge/PostgreSQL-15-4169E1?style=flat-square&logo=postgresql&logoColor=white" alt="PostgreSQL" />
  <img src="https://img.shields.io/badge/Neon-Managed%20Postgres-00E599?style=flat-square" alt="Neon" />
  <img src="https://img.shields.io/badge/Redis-7.2-DC382D?style=flat-square&logo=redis&logoColor=white" alt="Redis" />
  <img src="https://img.shields.io/badge/PgBouncer-Connection%20Pooling-4169E1?style=flat-square" alt="PgBouncer" />
  <img src="https://img.shields.io/badge/Docker-Containers-2496ED?style=flat-square&logo=docker&logoColor=white" alt="Docker" />
  <img src="https://img.shields.io/badge/Docker%20Compose-Stack-2496ED?style=flat-square&logo=docker&logoColor=white" alt="Docker Compose" />
  <img src="https://img.shields.io/badge/NGINX-Reverse%20Proxy-009639?style=flat-square&logo=nginx&logoColor=white" alt="NGINX" />
  <img src="https://img.shields.io/badge/Cloudflare-Tunnel-F38020?style=flat-square&logo=cloudflare&logoColor=white" alt="Cloudflare Tunnel" />
  <img src="https://img.shields.io/badge/ngrok-Tunnel-1F1E37?style=flat-square" alt="ngrok" />
</p>

### Identity, messaging, payments and AI providers

<p>
  <img src="https://img.shields.io/badge/Firebase-Auth%20%26%20FCM-FFCA28?style=flat-square&logo=firebase&logoColor=black" alt="Firebase" />
  <img src="https://img.shields.io/badge/Crashlytics-Android%20Diagnostics-FFCA28?style=flat-square&logo=firebase&logoColor=black" alt="Firebase Crashlytics" />
  <img src="https://img.shields.io/badge/Google%20Identity-Sign%20In-4285F4?style=flat-square&logo=google&logoColor=white" alt="Google Identity" />
  <img src="https://img.shields.io/badge/Facebook-Identity%20Integration-0866FF?style=flat-square&logo=facebook&logoColor=white" alt="Facebook" />
  <img src="https://img.shields.io/badge/PayPal-Payments-003087?style=flat-square&logo=paypal&logoColor=white" alt="PayPal" />
  <img src="https://img.shields.io/badge/Groq-AI%20Inference-F55036?style=flat-square" alt="Groq" />
  <img src="https://img.shields.io/badge/Resend-Transactional%20Email-000000?style=flat-square" alt="Resend" />
  <img src="https://img.shields.io/badge/S3%20Compatible-Object%20Storage-569A31?style=flat-square&logo=amazons3&logoColor=white" alt="S3-compatible storage" />
</p>

### Quality, testing and diagnostics

<p>
  <img src="https://img.shields.io/badge/JUnit-Unit%20Testing-25A162?style=flat-square&logo=junit5&logoColor=white" alt="JUnit" />
  <img src="https://img.shields.io/badge/Robolectric-Android%20Tests-3DDC84?style=flat-square&logo=android" alt="Robolectric" />
  <img src="https://img.shields.io/badge/Roborazzi-Screenshot%20Tests-6E56CF?style=flat-square" alt="Roborazzi" />
  <img src="https://img.shields.io/badge/Mockito-Mocking-78A641?style=flat-square" alt="Mockito" />
  <img src="https://img.shields.io/badge/Truth-Assertions-4285F4?style=flat-square" alt="Truth" />
  <img src="https://img.shields.io/badge/LeakCanary-Memory%20Leak%20Detection-CC342D?style=flat-square" alt="LeakCanary" />
  <img src="https://img.shields.io/badge/Timber-Logging-4B5563?style=flat-square" alt="Timber" />
  <img src="https://img.shields.io/badge/Firebase%20Crashlytics-Crash%20Reporting-FFCA28?style=flat-square&logo=firebase&logoColor=black" alt="Crashlytics" />
</p>

---

## 🗂️ Repository structure

```text
.
├── app/
│   ├── src/main/
│   │   ├── java/com/example/
│   │   │   ├── app/                 # Application bootstrap
│   │   │   ├── core/                # DI, security, localization and utilities
│   │   │   ├── data/                # API, repositories, Room, media, calls, push, WebSocket, sync
│   │   │   ├── domain/              # Models, repository contracts and use cases
│   │   │   └── ui/                  # Compose screens, components, navigation, state and ViewModels
│   │   ├── res/                     # Android resources, themes, fonts and media assets
│   │   └── AndroidManifest.xml
│   ├── src/test/                    # Android/JVM unit and screenshot-oriented tests
│   └── build.gradle.kts
├── backend/
│   ├── src/
│   │   ├── controllers/             # HTTP and WebSocket controllers
│   │   ├── services/                # Authentication and provider services
│   │   ├── utils/                   # Runtime, cache, security, workers and media utilities
│   │   └── main.cc                  # Backend entry point
│   ├── database/
│   │   ├── schema.sql               # Initial relational schema
│   │   └── *.sql                    # Incremental hardening and performance migrations
│   ├── CMakeLists.txt
│   ├── Dockerfile
│   ├── docker-compose.yml
│   ├── docker-compose.prod.yml
│   ├── nginx.conf
│   └── .env.example
├── gradle/
│   └── libs.versions.toml           # Android dependency and plugin versions
├── build.gradle.kts
├── settings.gradle.kts
└── version.properties
```

---

## 🔌 External service integrations

| Integration | Purpose in the project | Configuration surface |
|---|---|---|
| **Firebase** | Push messaging, authentication integration and Crashlytics | Firebase Android configuration and backend FCM environment |
| **Agora** | RTC session infrastructure and token generation | Agora Android SDK and backend Agora credentials |
| **Groq** | AI assistant, vision/analysis provider requests and moderation | Dedicated assistant/moderation keys and model settings |
| **PayPal** | Checkout/payment and subscription-related flows | Client/server PayPal settings and webhook configuration |
| **Google Identity** | Google sign-in support | Google client ID and Android credentials integration |
| **Facebook** | Facebook sign-in integration | Facebook application credentials |
| **Resend** | Backend email delivery | API key and sender configuration |
| **S3-compatible storage** | Optional direct upload using presigned requests | Endpoint, bucket, region, access keys and public media base |
| **Neon** | Managed PostgreSQL connection and configured Realtime API settings | Database URL and Neon Realtime API settings |

These integrations are configuration-backed. Their presence in the codebase does not imply that every provider is enabled in every deployment.

---

## 📌 Project characteristics

- **Two native technology domains:** Kotlin/Compose on Android and C++20/Drogon on the server.
- **Layered mobile design:** presentation, domain contracts/use cases and data implementations.
- **HTTP plus real-time transport:** REST APIs and WebSocket channels.
- **Local and remote data:** Room on Android; PostgreSQL and Redis on the server.
- **Media-aware client and server:** playback, capture, video preparation, upload management and media lifecycle handling.
- **Provider-backed capabilities:** AI, RTC, push, identity, payments and email.
- **Resource-aware backend topology:** bounded worker queues, configurable concurrency, container limits and reverse-proxy controls.

---

<p align="center">
  <strong>GhassanStore v1</strong><br/>
  <sub>Commerce · Social Video · Real-Time Communication · AI-Assisted Workflows</sub>
</p>
