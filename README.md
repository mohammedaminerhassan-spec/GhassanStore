<div align="center">

<img src="app/src/main/res/drawable-nodpi/ic_launcher_lockup.png" width="130" alt="GhassanStore logo">

# GhassanStore

> **مرحباً بكم** — منصة سوق اجتماعي إلكتروني أندرويد + خادم C++20، عربية RTL،离线-first، فيها ريلز وتشات ومكالمات وذكاء اصطناعي وتحليلات وPayPal.

<!-- Every real logo, together, directly under the project name. No logo tables. -->
<p align="center">
  <a href="https://github.com/drogonframework/drogon"><img src="https://raw.githubusercontent.com/drogonframework/drogon/master/drogon.jpg" height="26" alt="Drogon"></a>
  <a href="https://console.agora.io/"><img src="https://cdn.simpleicons.org/agora/00A1E0" height="26" alt="Agora"></a>
  <a href="https://m3.material.io/"><img src="https://cdn.simpleicons.org/materialdesign/4285F4" height="26" alt="Material 3"></a>
  <a href="https://www.jetbrains.com/"><img src="https://cdn.simpleicons.org/jetbrains/9B9B9B" height="26" alt="JetBrains"></a>
  <a href="https://kotlinlang.org/"><img src="https://cdn.simpleicons.org/kotlin/7F52FF" height="26" alt="Kotlin"></a>
  <a href="https://developer.android.com/jetpack/compose"><img src="https://cdn.simpleicons.org/jetpackcompose/4285F4" height="26" alt="Jetpack Compose"></a>
  <a href="https://developer.android.com/"><img src="https://cdn.simpleicons.org/android/3DDC84" height="26" alt="Android"></a>
  <a href="https://firebase.google.com/"><img src="https://cdn.simpleicons.org/firebase/FFCA28" height="26" alt="Firebase"></a>
  <a href="https://gradle.org/"><img src="https://cdn.simpleicons.org/gradle/8A8A8A" height="26" alt="Gradle"></a>
  <a href="https://isocpp.org/"><img src="https://cdn.simpleicons.org/cplusplus/00599C" height="26" alt="C++"></a><br>
  <a href="https://www.postgresql.org/"><img src="https://cdn.simpleicons.org/postgresql/4169E1" height="26" alt="PostgreSQL"></a>
  <a href="https://redis.io/"><img src="https://cdn.simpleicons.org/redis/FF4438" height="26" alt="Redis"></a>
  <a href="https://www.pgbouncer.org/"><img src="https://www.pgbouncer.org/favicon.ico" height="26" alt="PgBouncer"></a>
  <a href="https://nginx.org/"><img src="https://cdn.simpleicons.org/nginx/009639" height="26" alt="nginx"></a>
  <a href="https://www.docker.com/"><img src="https://cdn.simpleicons.org/docker/2496ED" height="26" alt="Docker"></a>
  <a href="https://github.com/features/actions"><img src="https://cdn.simpleicons.org/githubactions/2088FF" height="26" alt="GitHub Actions"></a>
  <a href="https://dash.cloudflare.com/"><img src="https://cdn.simpleicons.org/cloudflare/F6821F" height="26" alt="Cloudflare"></a>
  <a href="https://developer.paypal.com/"><img src="https://cdn.simpleicons.org/paypal/0070E0" height="26" alt="PayPal"></a>
  <a href="https://console.groq.com/"><img src="https://groq.com/favicon.ico" height="26" alt="Groq"></a>
  <a href="https://www.oracle.com/cloud/free/"><img src="https://www.oracle.com/favicon.ico" height="26" alt="Oracle Cloud"></a>
  <a href="https://www.python.org/"><img src="https://cdn.simpleicons.org/python/3776AB" height="26" alt="Python"></a>
  <a href="https://www.gnu.org/software/bash/"><img src="https://cdn.simpleicons.org/shell/89E051" height="26" alt="Shell"></a>
  <a href="https://cmake.org/"><img src="https://cmake.org/favicon.ico" height="26" alt="CMake"></a>
  <a href="https://www.openstreetmap.org/"><img src="https://www.openstreetmap.org/favicon.ico" height="26" alt="OpenStreetMap"></a>
  <a href="https://site.mockito.org/"><img src="https://site.mockito.org/favicon.ico" height="26" alt="Mockito"></a>
  <a href="https://github.com/mikepenz/multiplatform-markdown-renderer"><img src="https://cdn.simpleicons.org/markdown/8A8A8A" height="26" alt="Markdown renderer"></a>
</p>

[![License](https://img.shields.io/badge/License-MIT-f5c000)](LICENSE)
[![CI](https://img.shields.io/badge/CI-GitHub%20Actions-2088FF?logo=githubactions&logoColor=white)](.github/workflows/ci.yml)
[![Version](https://img.shields.io/badge/version-1.0.0-3DDC84)](version.properties)

**A production-grade, offline-first social commerce platform** — a Jetpack Compose client and a Drogon C++20 backend, built to run comfortably on a small Oracle Cloud Free Tier VM while keeping latency, memory and CPU flat under load.

</div>

---

## 📑 Contents

- [1. What GhassanStore is](#1-what-ghassanstore-is)
- [2. Architecture](#2-architecture)
- [3. Technology deep dive](#3-technology-deep-dive)
- [4. Android application internals](#4-android-application-internals)
- [5. Screens in detail](#5-screens-in-detail)
- [6. Backend in detail](#6-backend-in-detail)
- [7. End-to-end flows](#7-end-to-end-flows)
- [8. Screenshots & brand assets](#8-screenshots--brand-assets)
- [9. Build, release & deploy](#9-build-release--deploy)
- [10. Testing & quality gates](#10-testing--quality-gates)
- [11. Known issues / risk register](#11-known-issues--risk-register)
- [12. Conventions for contributors](#12-conventions-for-contributors)
- [13. About this document](#13-about-this-document)

---

## 1. What GhassanStore is

GhassanStore is a two-part system in one repository:

- **`:app`** — a single-module Android application (Kotlin + Jetpack Compose + Material 3, Hilt, Room, Retrofit, WorkManager, Media3, Agora, Firebase). It is Arabic-first with full RTL support, works offline through a Room cache and an offline write queue, and targets Android 7.0+ (`minSdk 24`) up to Android 16 (`targetSdk/compileSdk 36`).
- **`backend/`** — a single C++20 Drogon executable that serves REST + WebSocket APIs, owns authentication, moderation, chat, calls, orders, payments and analytics, and stores everything in PostgreSQL with Redis as an optional cache and durable view-counter buffer.

The product combines an e-commerce catalogue with a short-video (Reels) feed, 1:1 real-time chat, Agora voice/video calls, an AI assistant/moderation layer, merchant analytics and PayPal subscriptions. The reference deployment is a **1–2 OCPU / 2 GB RAM Oracle Cloud Free Tier** VM behind nginx and a Cloudflare Tunnel — the backend was deliberately engineered with bounded worker pools, admission control and cache fast paths to fit that envelope.

Key coordinates:

- Application id: `com.example.ghassanstore`; namespace `com.example`.
- Version source: `version.properties` (`VERSION_CODE=1`, `VERSION_NAME=1.0.0`); CI `BUILD_NUMBER` is appended.
- Gradle wrapper: locally cached Gradle **9.8.2** zip, no network download.
- Toolchain: AGP **9.0.1**, Kotlin **2.2.10**, KSP **2.2.10-2.0.2**, Java/JVM target **17**, JDK 21 in CI.
- No product flavors: only `debug` (`http://10.0.2.2:8088/`) and `release` (`https://api.ghassanstore.ma/`).

> [!NOTE]
> This document was produced from a full static read of the repository. No Gradle build, unit-test run, device install, Docker build or SQL migration was executed while writing it — see [§13](#13-about-this-document).

---

## 2. Architecture

### 2.1 System view

```mermaid
flowchart LR
    U[👤 User] --> A[📱 Android app<br/>Compose · Hilt · Room]
    A -->|HTTPS REST| N[🌐 nginx<br/>TLS · CORS · rate limits · cache]
    A -->|WSS| B
    N --> B[⚙️ Drogon C++20<br/>16 controllers · 15 worker pools]
    B --> R[(🧠 Redis 7.2<br/>L1/L2 cache · durable reel views)]
    B --> P[(🗄️ PostgreSQL 15.7<br/>schema + migrations 02→48)]
    B --> X[🔌 Groq · PayPal · Firebase/FCM · Agora · Resend]
    B --> M[(📁 Local/S3 media<br/>X-Accel-Redirect)]
```

### 2.2 Android layers

```mermaid
flowchart TB
    S[🎨 Compose screens<br/>stateless, theme tokens] --> VM[🧭 ViewModels<br/>StateFlow · viewModelScope]
    VM --> UC[📦 Use cases<br/>operator invoke]
    UC --> RI[🔷 Domain repository interfaces]
    RI --> IM[🧩 ShopRepository facade + stores]
    IM --> DB[(Room v20<br/>offline cache)]
    IM --> API[Retrofit / OkHttp<br/>4 clients]
    IM --> WS[WebSocket clients]
    IM --> SS[SecureStorage]
    IM --> WM[WorkManager<br/>sync workers]
```

The write path is: **UI action → ViewModel → ShopRepository → sub-store → (media upload) → Room insert with a `local_`/`PENDING` placeholder → WorkManager request → server confirmation → Room row reconciled**. The read path is the reverse: `ShopDao` `Flow` → store → facade → `StateFlow`/Paging → Compose. ViewModels never call Retrofit or Room directly.

### 2.3 Backend request pipeline

```mermaid
flowchart LR
    R[Route] --> G[Governor<br/>Light 256 · Normal 64 · Heavy 4 · Bulk 1]
    G --> P[One of 15 AsyncWorker pools]
    P --> S[Service layer]
    S --> D[(Postgres)]
    S --> C[(Redis optional)]
    D --> H[Post-handling]
    C --> H
    H --> O[Response<br/>X-Request-ID · CORS · security headers]
```

On Drogon I/O threads, public product/reel feeds first try the in-process L1 cache (`serveFastOrOffload`); only a miss goes to a bounded worker pool. Rejected work gets `503 {"error":"overloaded"}` with `Retry-After: 2` before any work is queued.

---

## 3. Technology deep dive

### Kotlin, AGP, Gradle and KSP

Kotlin **2.2.10** is compiled by AGP **9.0.1**'s built-in Kotlin support: `org.jetbrains.kotlin.android` is deliberately *not* applied because with AGP 9 it registers a duplicate `kotlin` extension and fails configuration (`app/build.gradle.kts:11-22`). Only the Compose compiler plugin is applied (`:15`). Java source/target and Kotlin `jvmTarget` are pinned to 17 (`:133-136`, `:381-385`). KSP **2.2.10-2.0.2** (`:16`) runs Room, Moshi and Hilt code generation (`:351-357`). The Gradle wrapper uses a local zip (`gradle/wrapper/gradle-wrapper.properties:3`) so no distribution is downloaded. `gradle.properties` tunes for a small machine: `-Xmx2g`, in-process Kotlin compiler, `org.gradle.parallel=false`, 2 workers, build cache and incremental Kotlin on, VFS watching off. Required flags: `android.useAndroidX=true`, `android.nonTransitiveRClass=true`, `android.disallowKotlinSourceSets=false`.

### Jetpack Compose and Material 3

Compose is enabled at `app/build.gradle.kts:137-140`, uses Compose BOM **2024.12.01** (`:282`) and `activity-compose` **1.9.3**. `MainActivity` calls `enableEdgeToEdge()` and hands control to `AppNavigation()` (`MainActivity.kt:56,65,100`). Material 3 theming lives in `ui/theme/**`: `MyApplicationTheme` (`Theme.kt:89-120`) chooses light/dark schemes (dynamic Material You only when `dynamicColor = true`, off by default), applies `AppTypography` and `AppShapes`, and exposes `LocalAppColors`, `LocalAppStrings` and `LocalLayoutDirection`.

- **Color** (`Color.kt:4-54`): violet/indigo brand palette (`Brand #7C3AED`, `BrandLight #8B5CF6`, `Accent #6366F1`) plus success/error/warning/gold and full light/dark surface families; `Theme.kt:14-88` maps them onto every Material 3 role.
- **Type** (`Type.kt:9-124`): bundled Cairo font in six weights, full Material 3 typography scale.
- **Shape** (`Shape.kt:5-11`): 6–28 dp rounded corners.
- **AppColors / LocalAppColors** (`AppColors.kt:4-52`): semantic tokens for cases Material 3 roles do not cover, so screens avoid hardcoded hex.
- **AppStrings / LocalAppStrings** (`AppStrings.kt:5-268`): ~130 fields generated by `buildAppStrings(lang)` from the in-house `Localization` helper; recreated when language changes (`Theme.kt:106`). Arabic is the default.

RTL is applied twice: `MyApplicationTheme` derives it from `AppLanguage.isRtl` (`Theme.kt:107`) and `MainActivity.kt:98-99` wraps `AppNavigation()` in its own `CompositionLocalProvider`. Theme and language come from `AuthViewModel.isDarkTheme` / `.appLanguage` collected with `collectAsStateWithLifecycle`.

### Navigation, Hilt, Lifecycle and Coroutines

**Navigation Compose 2.8.5** drives the single graph in `ui/navigation/AppNavigation.kt:53-750`, integrated with Hilt via `hilt-navigation-compose` **1.3.0** (`hiltViewModel()`). **Hilt 2.60.1** wires everything: `@HiltAndroidApp` on `GhassanStoreApplication.kt:21`, `@AndroidEntryPoint` on `MainActivity.kt:40`, and singleton modules `AppModule` (application coroutine scope), `NetworkModule` (OkHttp/Retrofit providers), `RepositoryModule`/`RepositoryImpls` and `FlexibleMoshiAdapters`. `hilt-work` **1.3.0** supplies `HiltWorkerFactory` to WorkManager. A build workaround excludes Moshi's legacy JSR-269 processor from Hilt's processor configuration so it cannot collide with KSP (`app/build.gradle.kts:364-374`).

**Lifecycle 2.8.7** provides `collectAsStateWithLifecycle`, `viewModelScope` and lifecycle-aware map/player cleanup. **Coroutines 1.10.2** plus `kotlinx-coroutines-play-services` support structured concurrency and `await()` on Google/Firebase Tasks. The application scope is `@ApplicationScope @Singleton` built from `SupervisorJob()` plus a logging-only exception handler (`AppModule.kt:18-27`), so one failed DB/sync/WS child cannot kill the process. There is no `GlobalScope` anywhere.

### Networking: Retrofit, OkHttp and Moshi

**Retrofit 2.11.0** with Moshi converter is configured once in `NetworkModule.kt:402-415`, normalizing `BuildConfig.BASE_URL` with a trailing slash. Five services are provided: `AiApiService` (bulk REST), `AuthApiService`, `AiContentModerationService`, `PayPalApiService` and `OrderApiService`.

**OkHttp 4.12.0** provides four deliberately separate clients:

- **Main API client** (`NetworkModule.kt:296-350`): 10/30/30 s timeouts, dispatcher 96/24, pool 20/5 min, debug HEADERS logging with `Authorization` redaction, `X-App-Version`, `X-Platform`, `X-Correlation-ID`, bearer token only for first-party hosts and non-public paths. Viewer-independent GET feeds have the token stripped so nginx can cache them (`:262-295`); upload paths get 60/180/180 s timeouts (`:336-344`).
- **Refresh client** `@Named("refresh_client")` (`:130-138`): 15 s timeouts, no bearer interceptor.
- **Storage client** `@StorageClient` (`:359-375`): presigned PUTs, no bearer header (the URL carries the signature), 300 s timeouts.
- **WS client** `@Named("ws_client")` (`:389-401`): no read timeout, 25 s ping.

The authenticator (`:139-186`) is single-flight under a `ReentrantLock`, bails after two prior responses, skips public paths and tokenless requests, and uses `RefreshFailFast` (`:36-49`) to block repeated attempts of a failed token for 30 s. Certificate pinning reads `BuildConfig.CERT_PINS` (`:62-79`) and silently disables itself on misconfiguration; `TunnelHeaders` (`:81-112`) sends `ngrok-skip-browser-warning` on tunnel hosts.

**Moshi 1.15.2** uses generated adapters via KSP and registers a `FlexibleStringAdapter` (`FlexibleMoshiAdapters.kt:6-22`) that coerces null/number/boolean into `String`; reflection factory is intentionally omitted so R8 can strip it. All wire DTOs live in `data/ai/dto/` and almost all carry `@JsonClass(generateAdapter = true)`.

### Room, Paging and WorkManager

**Room 2.7.0** (`data/database/ShopDatabase.kt:440-494`) is version **20**, `exportSchema = true`, WAL mode, 12 entities and one DAO. KSP exports schema snapshots to `app/schemas/`. The database is a singleton provided by `RepositoryModule.kt:35-44`. Migration chain 5→20 is registered at `ShopDatabase.kt:473`; `fallbackToDestructiveMigrationFrom(true, 1, 2, 3, 4)` wipes very old databases and downgrade wipe is debug-only (`:484-487`).

**Paging 3.3.6** powers Home and Explore: DAO `PagingSource`s (`ShopDatabase.kt:256,258,298`), `ServerProductPagingSource.kt:6-11` for remote search, `Pager`s built in the stores, `cachedIn(viewModelScope)` in `ProductViewModel.kt:95`, and `collectAsLazyPagingItems` in the screens. Feeds never retain full lists in memory.

**WorkManager 2.12.0** replaces its default initializer with a custom `Configuration.Provider` in `GhassanStoreApplication.kt:29-32`. `SyncManager.kt:17-92` schedules a 15-minute periodic `SyncWorker`, one-shot `manual_sync`, and keyed reel uploads; `SyncBroadcastReceiver.kt:13-99` re-arms on boot and connectivity changes.

### Images, media and scanning

**Coil 3.0.4** — `GhassanStoreApplication.kt:33-94` builds a global `ImageLoader` with OkHttp fetcher, 20%-of-memory memory cache, 150 MB disk cache, relative-URL resolution against `BASE_URL`, cert pinning and a bearer header for `/media/private/` paths. `AsyncImage` is used across all screens; Settings clears both caches (`:654-661`).

**Media3 1.7.1** — `ExoPlayer` plays reels with a shared `CacheDataSource`/`ExoPlayerCache` and a 3-player budget (`ReelPlayerBudget`); `Transformer` re-encodes video through `FFmpegEngine` (despite the name) at 480p/30fps with a 64 MB cap.

**CameraX 1.6.2 + ML Kit Barcode 17.3.0 + ZXing 3.5.3** — `QrScannerScreen.kt:85-143` binds `Preview`/`ImageAnalysis` and scans 8 barcode formats; ZXing's `QRCodeWriter` generates shareable codes in `QrCodeUtils.kt`.

**OSMDroid 6.1.20 + Play Services Location 21.3.0** — `MapViewComposable.kt:84-153` wraps an OSM `MapView` with MAPNIK tiles, 64 MB tile cache and an OSM-compliant user agent (`:35`); location is used for product geo data and location messages.

### Firebase, credentials, Agora and security

**Firebase BOM 33.7.0** — Auth (email, Facebook, phone OTP), Cloud Messaging (`MyFirebaseMessagingService.kt`), Crashlytics (+ NDK) with mapping upload disabled. `GhassanStoreApplication.kt:106-148` installs a last-resort uncaught-exception handler that writes stacks to `filesDir/crashes` and records them in Crashlytics. **Credentials 1.6.0 + GoogleID 1.2.0** power modern Google Sign-In through Credential Manager (`LoginScreen.kt:98-129`).

**Agora RTC 4.4.1** — `AgoraCallManager.kt:25-110` uses `io.agora.rtc2` with a 15 fps adaptive encoder; dynamic tokens come from the backend `/api/v1/agora/token`. Optional Agora extension `.so` files are stripped from release packaging (`app/build.gradle.kts:143-154`).

**Security Crypto 1.1.0** — `SecureStorage.kt:13-316` uses `EncryptedSharedPreferences` (AES256_SIV keys, AES256_GCM values) with bounded off-main init retries and a fail-closed policy for critical keys (auth/refresh tokens, user id, biometric/PIN/encryption keys): they never fall back to memory or plaintext. Non-critical UI keys go to a separate plain preferences store.

**Markdown renderer 0.34.0** — Maven Central artifact chosen to replace a mutable JitPack tag (supply-chain note at `libs.versions.toml:69-73`), used for AI chat replies in `AiChatScreen.kt:420`. **Timber 5.0.1** is used in sync/AI service logging (no `Timber.plant()` is installed in app sources, so those calls are effectively silent). **LeakCanary 2.14** is debug-only. **Profile Installer 1.4.1** ships baseline-profile support.

### Testing stack

JUnit 4 **4.13.2**, AndroidX JUnit **1.3.0**, `core-testing` and `androidx.test:core` form the base. Tests set `isIncludeAndroidResources = true` and `-Xshare:off`. **Robolectric 4.16.1** runs JVM tests with Android shims; **Roborazzi 1.59.0** captures screenshots (`GreetingScreenshotTest.kt`); **Mockito 5.18.0 / mockito-kotlin 5.2.0** and **Truth 1.4.4** handle mocks and assertions.

### Backend stack

**C++20 + Drogon 1.9.14 (patched)** — the backend is one binary. PostgreSQL 15.7 is the source of truth, Redis 7.2 is optional L2 cache/durable view buffer, PgBouncer pools connections, nginx terminates HTTP and serves private media via `X-Accel-Redirect`, Docker packages everything, GitHub Actions validates and deploys. The full backend is covered in [§6](#6-backend-in-detail).

---

## 4. Android application internals

### Entry points

`GhassanStoreApplication` (`app/src/main/java/com/example/app/GhassanStoreApplication.kt`) is `@HiltAndroidApp`, implements `Configuration.Provider` with `HiltWorkerFactory` and `SingletonImageLoader.Factory`, binds `TokenStore` in `onCreate`, and installs the crash handler. `MainActivity` (`MainActivity.kt:40`) is `@AndroidEntryPoint`, renders edge-to-edge, wraps `AppNavigation()` in theme + RTL providers (`:97-101`), ensures FCM channels (`:63`), registers the FCM token on login (`:72-79`), consumes call/notification intents (`:118-238`), and binds the WS client to call signaling (`:62`).

### Navigation in depth

`Screen.kt:2-63` declares the sealed routes and `createRoute(...)` helpers that URL-encode user-controlled arguments; destination side decodes inside `try/catch` with a raw-string fallback (`AppNavigation.kt:273-299,499-513,544-590`).

`AppNavigation.kt:53-750` obtains eight shared Hilt ViewModels at the root (Auth, Product, Reel, AI, Profile, Chat, Notification, Shop). `startDestination` is computed **once** with `remember` (`:156`) so session flicker does not reset the graph; `SplashScreen` is shown before the graph and dismissed on video end. A `LaunchedEffect(user, currentRoute)` (`:165-179`) pops to `Login` when signed out on a non-public route (whitelist: login, forgot_password, privacy_policy, email_verification) and pops `Login` to `Home` on sign-in. Deep links from `DeepLinkManager.pending` (`:183-203`) dispatch Follow / Reel / Product / Chat with `launchSingleTop`. Transitions are slide+fade+scale `tween(150-180)` (`:213-232`).

The bottom `NavigationBar` appears only on Home/Explore/Dashboard/Profile when signed in (`:116-147`), with a central Add FAB opening `AddProductBottomSheet`. A `ModalNavigationDrawer` is enabled only on Home (`:88-113`) and lists notifications, messages, merchants, AI, favorites, orders, delivery companies, content management, subscription, settings, privacy, WhatsApp and logout. The incoming-call overlay is mounted outside the Scaffold (`:736-748`) so it can appear over any screen.

### Design system and state rules

Screens are stateless w.r.t. business data: they observe `StateFlow`s with `collectAsStateWithLifecycle` and call ViewModel events. `rememberSaveable` is used only for form/tab/dialog state. `derivedStateOf` appears in Home (`113-138`), Chat (`462-477`), Explore (`120`) and DeliveryCompanies (`42-47`). Lazy lists are keyed by stable ids; `AiChatScreen.kt:208` uses index keys deliberately because history is append-only. Cleanup happens in `DisposableEffect` (Chat `109-114`, Explore `485-548`, MapViewComposable `134-152`). Material 3 tokens/`LocalAppColors` are used in new screens; a handful of older surfaces (Merchants, Explore player, call screens, ReelTracking) still carry literal dark colors.

### ViewModels and domain

Fourteen ViewModels plus three helper controllers (`ShopReelUploadTracker`, `ShopPayPalController`, `ShopAiCoachController`) own all UI state. `ShopViewModel` is the largest facade consumer; `ProfileViewModel` guards against stale merchant results with `activeVisitedMerchantId`; `ProductViewModel` uses `debounce(300)+flatMapLatest` for search; `ChatViewModel` does optimistic sends with idempotency keys and temp-message reconciliation; `NotificationViewModel` guards reads with a `Mutex`; `AIViewModel` injects 11 dependencies; six additional AI feature ViewModels live in `AllAiViewModels.kt`.

Use cases are thin `operator invoke` wrappers: `PayPalUseCases`, `NotificationUseCases`, `MessageUseCases`, `MerchantUseCases`, plus `usecase/ai/*` (semantic search, feed ranking, sales coach, recommendations, marketplace analytics, smart notifications, moderation, product/image analysis). Domain models are pure Kotlin (`domain/model/Product.kt`, `SubscriptionTier.kt`, `domain/model/ai/*`); repository interfaces live in `domain/repository/**`. Two error systems coexist: the custom sealed `Result<out D>`/`AppError` in `core/domain` and Kotlin's stdlib `Result` in parts of the AI layer.

### Data layer in depth

**Repository facade.** `ShopRepository.kt:17-254` constructs and owns `SessionState`, `MediaStore`, `AuthStore`, `ProductStore`, `MerchantStore`, `ReelStore`, `SocialStore`, `MessagingStore` and `SyncStore`, then forwards their APIs to ViewModels. `AuthStore` (`19-358`) canonicalizes identity (`user.id → email → phone → JWT sub → token hash`), clears local data on account switch and writes each critical key in its own `runCatching` block. `SessionState` (`16-205`) treats token+userId as the session contract, falls back `display name → email → id`, keeps per-user cursors in `ghassanstore_cursor`, and clears Room/drafts/engagement/WorkManager tags/FCM token/secure keys on logout while preserving the durable offline order queue.

**Stores.** `ProductStore` (`:37-570`) copies `content://` URIs to persistent storage, uploads media, validates URLs (`https://` or `/uploads/products/`), posts `CreateProductRequest` and falls back to a hidden `local_<uuid>` row when offline; `fetchProductById` always consults the detail endpoint because feed descriptions are truncated. `ReelStore` (`:24-309`) manages outbox rows and `reportReelView` uses `MAX(viewsCount, serverCount)` or atomic saturating SQL. `MediaStore` (`:13-355`) does presigned PUT with streaming progress and falls back to multipart backend upload on transient statuses. `MerchantStore` paginates `/api/v1/users` with a mutex. `SocialStore` handles optimistic comments/likes/reactions/follows. `MessagingStore` (`:12-433`) sends five typed messages with UUID idempotency keys, persists WS messages with dedupe and bounds history via a 60→500 `recentWindow` StateFlow. `SyncStore` (`:8-165`) re-uploads local media, remaps local→server IDs, and resets `UPLOADING` rows older than 15 minutes. `OrdersRepository` persists orders as JSON under `orders_json_<owner>` with idempotent submit and 409 recovery. `EngagementRepository` keeps favorites/likes/saved reels/search history as persisted StateFlows. `DraftRepository` debounces the add-product form by 400 ms.

**Room.** Twelve entities including products, reels, reel_outbox, merchants, local_credentials, chat_history, comments, ai_cache, messages, conversations, followers and local_notifications. Feed queries enforce `isVisible=1 AND moderationStatus='approved'` and exclude `demo-%`/`local_` rows. View counters use atomic SQL (`incrementReelViews` saturates at `Int.MAX_VALUE`; `updateReelViewsAtLeast` uses `MAX`). Migration 19→20 adds `isVisible` and `moderationStatus` so legacy rows stay hidden until confirmed. An `onOpen` callback removes leftover demo rows.

**Sync.** `SyncWorker` flushes the pending FCM token, calls `flushOfflineQueue()`, prunes expired AI/media caches, resumes active-account reel uploads and syncs one product/reel page. `ReelUploadWorker` defers other accounts' rows, uploads video+thumbnail, extracts **exactly three** moderation frames (5%/50%/90%), treats 409 as permanent, retries 404/425/429/5xx up to 5 times, and deletes the local video only when no other row references it.

**WebSocket.** `ChatWebSocketClient` (`76-437`) uses the WS client with bearer header, a monotonic `AtomicLong generation` guard, `DROP_OLDEST` event/live flows (256/64), defensive `opt*` parsing, 401/4401→`AuthExpired`, and exponential reconnect with jitter capped at 30 s. A separate `CallSignaling` WebSocket at `/v1/ws` carries call events.

**AI.** `AiApiService` covers moderation, product analysis, ranked feed, semantic search, recommendations, vision, analytics, notifications, sales coach and price range. `AiCacheTtl` sets 24 h for analysis, 5 min ranking, 2 min search, 30 min recommendations, 1 h analytics, 15 min notifications, 10 min autocomplete and 7 days vision. Moderation treats `evaluated=false`/`verdict="unavailable"` as provider failure, not rejection; vision endpoints fail explicit with 503 rather than pretending neutral success; semantic search and ranking have local heuristic fallbacks (Arabic synonym expansion, weighted CTR/image/freshness scores). `GetSalesCoachResponseUseCase` calls `AiApiService` directly, an example of a use case bypassing the repository abstraction.

**Push/calls.** `MyFirebaseMessagingService` routes `call_incoming`, follow, comment/like, message and product/reel payloads into channels and deep links with `DeepLinkManager`. Full-screen intent is used only when the app is backgrounded; calls time out after 60 s. `CallForegroundService` runs with `microphone|camera` type; `CallActionReceiver` declines via `goAsync()`.

---

## 5. Screens in detail

### 5.1 Auth & onboarding

**SplashScreen** — `ui/screens/SplashScreen.kt:26-64`. Shown before the graph; plays `R.raw.splash_market` in a `VideoView` inside an `AndroidView`, with `DisposableEffect` stopping playback. Both completion and error call `onVideoEnd()`; `onLoginClick` is a dead parameter (no skip button).

**LoginScreen** — `LoginScreen.kt:77-460`, route `login`, start destination when signed out. A dark gradient/auth card with spring-animated login/signup tabs (`AuthSegmentedTabs`), `AnimatedContent` forms, social divider/buttons, `LanguageSelectorRow`, agreement checkbox with privacy link and animated error text. Email login normalizes Moroccan phones; Google uses Credential Manager `GetGoogleIdOption`; Facebook uses `OAuthProvider("facebook.com")` and forwards an ID token. All social paths require policy agreement; `LaunchedEffect` on results navigates once guarded by `hasNavigated`.

**ForgotPasswordFlow** — `ForgotPasswordFlow.kt:55-435`, route `forgot_password?email=…`. Three steps: identifier → 6-digit code → new password, with email handled by the backend and phone by Firebase SMS, then automatic login. Uses `OtpBoxes`, resend cooldown and `AnimatedContent`. Caveat: `awaitingAutoLogin` is not reset on failed auto-login, so the button can remain stuck.

**EmailVerificationScreen** — `EmailVerificationScreen.kt:39-231`, route `email_verification/{email}`. Six-digit code with 60 s resend cooldown and auto-submit at length 6; failure shakes the OTP boxes. Currently unreachable — no `createRoute` call site. Its idle glow uses an infinite transition.

**OtpBoxes** — `OtpBoxes.kt:55-213`, shared six-box input with focus chaining, paste support, backspace navigation, shake animation and identifier helpers. Middle-box deletion pads with spaces then filters digits, which can shift trailing digits.

### 5.2 Marketplace & products

**HomeScreen** — `HomeScreen.kt:56-479`, route `home`, start destination when signed in and a bottom-bar tab. `HomeAppBar` with logo/cart/QR/chat/hamburger, `OfflineBanner`, `PullToRefreshBox`, search field, server-search row, `HeroBannerCarousel`, category row, new-arrivals row and a two-column product grid with skeletons and empty states. `derivedStateOf` computes filtered data and near-end-of-feed; pagination auto-fills at most three pages then shows "load more"; banners remember the current color scheme.

**CategoriesBrowserScreen** — `CategoriesBrowserScreen.kt:43-127`, route `categories_browser`. Expandable tree of featured/observed categories with product counts and `animateContentSize`. Product thumbnails use raw `logoUri` instead of `MediaUtils.resolveMediaUrl`.

**ProductDetailsScreen** — `ProductDetailsScreen.kt:54-847`, route `product/{productId}`. Image pager, price/stock/description, location map with reverse geocoding, QR share sheet (`https://ghassanstore.ma/product/{id}`), barcode, social links, seller card, quantity stepper and order/chat actions. Fetches the server copy once per screen instance because feed descriptions are truncated. Pager arrows are auto-mirrored for RTL (`529-546`).

**BarcodeDetailScreen** — `BarcodeDetailScreen.kt:36-146`, route `barcode_detail/{productId}`. Full-size barcode/QR with an expandable product-info panel; looks only in cached products, so a deep link to an uncached product shows "not found".

**QrScannerScreen** — `QrScannerScreen.kt:65-710`, route `qr_scanner`. CameraX + ML Kit scanning of 8 formats, scan-line animation, permission/gallery paths, beep+vibrate lock, result dialog resolving products/merchants with OSM map and follow button; parses `ghassanstore://product/`, `ghassanstore://p/`, `https://ghassanstore.ma/product/…` and API variants. Camera and `ToneGenerator` are released in `DisposableEffect`.

**OrdersScreen** — `OrdersScreen.kt:33-81`, route `orders`. Local order history with status chips, thumbnails, delete actions and an `OfflineBanner` driven by a manual tick rather than live connectivity.

**DeliveryCompaniesScreen** — `DeliveryCompaniesScreen.kt:35-168`, route `delivery_companies`. Placeholder directory with search UI; `allCompanies` is an empty hardcoded list and focus is never set.

**MerchantsScreen** — `MerchantsScreen.kt:47-231`, route `merchants`. Searchable/sortable directory, tabs All/Most-followed/New, `snapshotFlow` pagination at 6-from-end, follow toggles; self routes to Profile, others to MerchantProfile. Still uses literal purple/blue/green colors.

**MerchantProfileScreen** — `MerchantProfileScreen.kt:55-416`, route `merchant_profile/{merchantId}`. Public storefront with stats, follow/message actions and product/reel/store tabs, server-approved only. `snapshotFlow` paginates at 5-from-end. The edit sheet is dead code (`showEditSheet` never set true) and `hiltViewModel()` is called inside grid items.

**FavoritesScreen** — `FavoritesScreen.kt:35-160`, route `favorites`. Two-tab list of favorite products and saved reels with a fixed 500 ms skeleton and inline removal.

### 5.3 Reels & social

**ExploreScreen** — `ExploreScreen.kt:71-1414`, route `explore`, bottom-bar tab labelled "Reels". `VerticalPager` keyed by reel id, header with page counter, offline banner, skeleton with 3 s timeout, upload-progress overlay and comments sheet. Per-reel playback uses a suspend player budget, shared ExoPlayer cache, lifecycle pause/resume and a daily view report after 3 s. Likes/saves use spring animations; share builds `https://ghassanstore.ma/reel/{id}`. The share chooser is not wrapped in `runCatching`; comment "like/reply" labels are inert.

**ReelViewScreen** — `ReelViewScreen.kt:36-179`, route `reel_view/{reelId}`. Single-reel detail reusing `ReelFullScreenItem`, with back/share buttons, 1.5 s Room wait before `fetchReelById`, and a safe share lambda that only appends http(s) URLs inside `runCatching`.

**ReelEditorScreen** — `ReelEditorScreen.kt:57-862`, route `reel_editor`, from the Add sheet. Three-section "studio": pick/compress video, AI moderate, write details, cover/audio/product link, publish or queue offline. Permission flow remembers `pendingMediaAction`; `FFmpegEngine.probeVideo` and on-device moderation run on pick; publish compresses, persists, inserts a hidden local reel, uploads media, samples three frames, then calls `createReelOnServerDetailed`. `uploadWorkInfo` is collected but never read.

**ReelTrackingScreen** — `ReelTrackingScreen.kt:39-166`, route `reel_tracking/{reelId}`. Post-publish progress (compression→upload→confirm at 0.45/0.85/1.0), preview, title/description/hashtag editing via `updateReelDescription`, save/done and retry. Pulse animation stops on done/failed.

### 5.4 Chat, calls & notifications

**MessagesScreen** — `MessagesScreen.kt:41-254`, route `messages`. Conversation list with search, unread totals, offline banner and staggered entrance animations; avatar gradients are deterministic by name hash. `fetchConversations()` runs on entry.

**ChatScreen** — `ChatScreen.kt:75-707`, route `chat/{conversationId}?…`. Real-time 1:1 chat: text/image/file/voice/product/location, typing/connection status, call entry points, reverse-layout `LazyColumn` keyed by message id with load-older sentinel, product picker sheet, attachment sheet, OSM location picker, full-screen image dialog and a process-wide single-play voice manager. `derivedStateOf` drives pagination and auto-scroll; `ChatVoiceManager` allows one voice note at a time. Private file images are loaded without resolving URL/auth token (voice bubbles do attach a Bearer token).

**VoiceCallScreen / VideoCallScreen** — `VoiceCallScreen.kt:53-499`, `VideoCallScreen.kt:55-656`, routes `voice_call/...` and `video_call/...`. Agora join with token validation, 60 s ringing timeout, mute/speaker/camera/flip controls, auto-hiding video controls, `BackHandler` and full teardown. Switching voice→video clears the session and creates a new call rather than upgrading; the video speaker button ignores its state.

**CallIncomingOverlay** — `CallIncomingOverlay.kt:59-214`, not a destination, mounted at nav root. Dark radial gradient, pulsing avatar, accept/reject, auto-accept for `autoAccept` sessions, uses the same `CallSessionManager` as call screens.

**NotificationsScreen** — `NotificationsScreen.kt:41-311`, route `notifications`. Type filter chips, mark-all-read, grouped Today/Older, swipe-to-delete and relative time formatting. The AI state is collected but unused; the empty state has an idle wobble animation; cards have no click handler; notifications are in-memory only.

### 5.5 AI

**AiChatScreen** — `AiChatScreen.kt:62-259`, route `ai_chat`. Premium-gated sales coach: `LockedAiScreen` for non-premium, Markdown bubbles via `com.mikepenz.markdown.m3` inside `SelectionContainer`, quick suggestions, static typing indicator, downloadable plan as `.md`, and merchant context (products/reels/views/likes) passed to `sendCoachMessage`. History uses append-only index keys.

### 5.6 Merchant & dashboard

**DashboardScreen** — `DashboardScreen.kt:109-253`, route `dashboard`, bottom-bar tab. 2×2 stat cards, live WS stats, `SingleChartWithRatio` with tap-scrub on Canvas, period insights, top products/reels with dedupe and an M/k count formatter. Navigation callbacks to content management/subscription are wired but never invoked.

**ContentManagementScreen** — `ContentManagementScreen.kt:51-176`, route `content_management`. Two tabs for products/reels, moderation status badges, edit dialog, delete actions and an add-product sheet that is never shown.

**AddProductScreen** — `AddProductScreen.kt:53-668`, route `add_product`. Four-step editor with 6-image picker and cover reordering, validated fields (title ≤200, price 0<p≤1,000,000, stock ≤100,000), GPS/zone/OSM location and delivery/social links. Form values are `rememberSaveable`; permission flows resume the picker after grant. Selected delivery companies are not forwarded to the ViewModel, and success navigation runs even on failure.

### 5.7 Settings, profile & legal

**SettingsScreen** — `SettingsScreen.kt:50-757`, route `settings`. Theme cards, language dialog, premium chip/benefits, cache clearing (Coil memory/disk, `ExoPlayerCache.trimShared()`, cacheDir except reel cache), support rows, Crashlytics toggle persisted in prefs, account/privacy links and logout. FAQ/security cards show "soon" toasts.

**ProfileScreen** — `ProfileScreen.kt:53-407`, route `profile`, bottom-bar tab. Avatar/counters, three tabs, 3-column grids with `snapshotFlow` pagination, inline `EditProfileSheet`, local+visiting merge/dedupe/sort by date, and store metadata in SharedPreferences (bio/response/payment are not backend-backed).

**EditProfileScreen** — `EditProfileScreen.kt:40-252`, route `edit_profile`. Standalone name/phone/cover/avatar form; no navigation call site targets it, so it is unreachable, and Save returns without awaiting `updateProfile`.

**AccountSettingsScreen** — `AccountSettingsScreen.kt:33-242`, route `account_settings`. Identity/provider card and a delete-account confirmation flow driven by `AuthViewModel.accountDeleted`.

**SubscriptionScreen** — `SubscriptionScreen.kt:84-247`, route `subscription`. Free/active state, 49 MAD monthly and 499 MAD yearly plans, PayPal checkout confirmation with checkbox and cancellation dialog. Plans are hardcoded and the button text promises an immediate real charge.

**PrivacyPolicyScreen** — `PrivacyPolicyScreen.kt:34-167`, route `privacy_policy`. WebView with three tabs (privacy, terms, data deletion), loading/error states and retry. JavaScript is enabled for locally controlled URLs; external links open inside the WebView.

---

## 6. Backend in detail

### Bootstrap and request lifecycle

`src/main.cc` builds every process-wide singleton before starting Drogon: bounded 32 KB buffered logging with a 5 s duplicate-line flood guard (`:106-236`), secret validation (`JWT_SECRET` 64 hex chars, production detection via `ENV`/`ORACLE_CLOUD`, `:237-269`), integration keys with separate `GROQ_ASSISTANT_API_KEY` and `GROQ_MODERATION_API_KEY` (`:270-354`), global singletons (`g_jwt`, `g_groq`, `g_agora`, `g_fcm`, `g_authService`), config load from `./config.json` then `/app/config.json`, manual `DATABASE_URL` parsing with sslmode allow-list and Neon/pgbouncer detection (`:395-472`), Drogon thread count 1–32, 17 MB body limit, `Governor::configureFromEnv()` and `WorkerPools::startAll()` (`:474-489`).

Periodic timers registered at `:490-653`: 1 s log flush and durable reel-view flush (claim ≤200 Redis deltas, reconcile batch sequence against `MAX(reels.views_last_batch_seq)`, `jsonb_to_recordset` UPDATE, then acknowledge); 30 s call expiry and memory trim; 60 s moderation recovery; 300 s chat/auth-limiter/token cleanup; 600 s media sweep; 6 h retention pruning. Post-handling (`:696-780`) assigns `X-Request-ID`, enforces a strict CORS allow-list, sets `Vary: Origin`, security headers and OPTIONS→204.

Admission control uses `Governor` (`utils/Governor.h:11-232`) with RAII tickets and four budgets (Light 256, Normal 64, Heavy 4, Bulk 1). Fifteen bounded `AsyncWorker` pools (`cpu, critical, call, admin, health, read, chat, notification, media, webhook, moderation, ai, auth, analytics, metrics`) share a global thread budget `max(18, effCores*5)` and drain with per-tier deadlines on shutdown. `FastJson`/`JsonWrite`/`RowJson` remove jsoncpp tree allocation from hot feeds.

### Controllers

All routes use `/api/v1` unless noted; every controller verifies Bearer via `g_jwt->verifyAccessToken()` and mutation handlers additionally check `callerActive(uid)`.

- **AuthController** — login/register/google/facebook/firebase/login, logout, refresh, me, account, email verification, password reset, push registration, Agora token. Redis-backed rate limiters; timing-safe login errors (suspended→403, outage→503); refresh rotation; account deletion transactional across five tables; Agora token requires an active call.
- **ProductController** — public feed with cursor keyset and FTS+ILIKE fallback, L1→Redis→DB, Coalescer dedupe; image list from multiple column formats with allowlist/max 12; create inserts hidden `pending` and schedules async text+vision moderation; update re-moderates merged content; delete soft-deletes and purges media.
- **ReelController** — public cursor feed; create validates 0–3 HTTPS owned frames, inserts `pending`, queues moderation in the commit callback; moderation uses 10-minute leases, accepts 0 frames as text-only, recovers stale rows every 60 s; views use Redis Lua 24 h dedupe and fail closed.
- **MediaController** — 16 MB local upload with MIME/extension/magic-byte validation and quota reservation; SigV4 presign and activation with HEAD/magic checks; private download checks conversation membership and returns `X-Accel-Redirect`.
- **ChatWsController** — four WS paths, 16 shards, 8000-connection cap, 30 s ping/300 s idle; shared ban key with HTTP; text/voice/file/product/image/location, typing, subscribe, mark-read, WebRTC signal; `FOR UPDATE` transaction with `last_seq+1`, idempotency key and `ON CONFLICT DO NOTHING`; async moderation before persist; FCM only for offline peers; optional Redis pub/sub fan-out.
- **ConversationController** — conversation list with unread LATERAL, message history with next/prev cursors and `left(product_json,8192)` guard, send with the same transaction/idempotency pattern, symmetric `LEAST/GREATEST` get-or-create.
- **CallController** — rate-limited initiation, 60 s `ring_expires_at`, FCM data-only push + WS `call_incoming`, ownership/status guards, history on readPool, stale ringing reconciliation.
- **AiController** — analyze/score/ranked/signal/search/autocomplete/trending/recommendations/vision/analytics/price-range with daily quotas; scores explicitly `authoritative:false`; vision is disabled (503 + `Retry-After`).
- **ModerationController** — `/moderation/check`, sales coach, Groq chat, moderate-content, analyze-images; provider failure maps to `verdict:"unavailable"`.
- **AdminController** — stats/users/revenue and product/reel approve/reject gated on `is_admin` and not banned; invalidates caches and version counters.
- **AnalyticsController** — day/week/month/year single-pass CTE aggregates with 60 s L1/L2 cache.
- **MetricsController** — Prometheus text restricted to loopback/private networks: uptime, pool queues, Redis/DB flags, cache stats, request stats, Governor stats, pending reel views, RSS/mimalloc.
- **OrderController** — `FOR UPDATE` stock reservation, integer-cent math, own/hidden product blocks, idempotency, status machine with buyer-only cancel and stock restoration.
- **PaymentController** — PayPal OAuth single-flight, create/capture with ownership/amount/currency checks and advisory locks, webhook signature verification, refund/denial/cancel handling.
- **SocialController** — follow/unfollow with limiter, notifications + FCM, comments with Groq moderation and image validation, delete-comment authorization, atomic like/unlike.
- **HealthController** — instant liveness; readiness caches a 2 s probe of Redis (optional) and DB (`ready`/`degraded`/`not_ready`).

### Services and utilities

`AuthService` (1166 lines) owns password timing equalization, signup, Google/Facebook/Firebase verification with circuit breakers and hashed refresh-token families with reuse tombstones. `PasswordService` uses Argon2id preferred and PBKDF2-HMAC-SHA256 (600k iterations) fallback, constant-time compare, rehash-on-login and `dummyHash()`. `GroqService` has three independently breakered calls (chat, moderate, moderateImages). `FcmService` signs service-account JWTs, caches OAuth tokens, posts HTTP v1 with HIGH priority and prunes stale tokens. `AgoraService` builds AccessToken v006 locally. `EmailService` uses Resend with per-recipient/global limits.

Utilities: `JwtUtil` (HS256, 15 m access / 7 d refresh, FNV-1a hashed verify cache, 4 shards×2048, 60 s TTL, secret cleansing), `AuthGuard` (single `gs_ban:<uid>` key shared by HTTP and WS, fail-closed), `Cache` (versioned L1 LRU 40 MB + Redis L2 with Lua scripts for reel views), `MediaCleanup` (host/path allowlists, magic bytes, SAVEPOINT-wrapped asset bookkeeping), `Presign` (AWS SigV4), `Governor`/`RequestOffload`/`WorkerPools`/`ModerationRunner`, `CircuitBreaker`, `Coalescer`, `HttpClient`, `ClientIp`, `StructuredLog`, `MemoryManager`, `TextUtil`. `Config` exists with typed env structs and `validate()` but is not invoked by `main.cc`, which performs equivalent checks inline.

### Auth and database

HS256 tokens use issuer `ghassanstore`, audience `ghassanstore-api`; verification rejects wrong alg/typ/exp/future iat/missing claims and caches by token hash. Refresh rotation stores sha256 hashes `FOR UPDATE`, inserts reuse tombstones, deletes old tokens and issues new ones in one transaction; replay revokes the whole family. Social verification checks Google RS256 certs with `aud`/`iss`/`email_verified`, Facebook Graph `/me` plus `debug_token` app-id, Firebase `aud==FCM_PROJECT_ID` and `iss`, including phone-only accounts.

Schema groups: identity (`merchants`, `auth_identities`, refresh tokens, verification tokens, push tokens), content (`products` with JSONB images and tsvector, `reels` with moderation lease/batch seq, comments, likes, followers, media assets), communication (`conversations.last_seq`, `messages.conversation_seq`, reads, notifications, calls), commerce (orders, subscriptions, payments) and analytics. Migrations 02–48 include money→`NUMERIC(12,2)`, refresh families, denormalized counter triggers, media registry, idempotency index swap, subscription/payment integrity, dropping dead objects, object-storage columns (38), cursor indexes (39/40), 42–46 (moderation frames, publish intent, claim lease, view batch sequence, image JSON sync + conversation-seq hardening), index/integrity safety (47) and FTS trigger scoping plus the unread index (48). Always apply the full chain: a DB built from `schema.sql` alone still has the old `local/cloudinary` CHECK and extra dropped objects.

### Deployment and backend tests

The multi-stage Dockerfile builds patched Drogon 1.9.14, redis++ and the app, then ships a stripped binary on Ubuntu 24.04 with a non-root user, entrypoint directory setup, mimalloc via `LD_PRELOAD` and a 15 s healthcheck. Compose services: `db` (profile local-db, 15.7, mounts all migrations), `redis` (7.2, 384 MB, AOF), `pgbouncer` (profile local-db), `backend` (1 CPU/2 G), `nginx` (127.0.0.1:8088) and optional tunnels. `docker-compose.prod.yml` pins 2-OCPU tuning. nginx caches public feeds 10 s/30 s, bypasses cache when `Authorization` is present, rate-limits per zone, blocks direct `/uploads/private/`, serves `/internal_private_media/` internally and restricts `/metrics`.

Backend tests: C++ unit tests (`BackendUnitTests.cc`, opt-in `GS_BUILD_TESTS=ON` via CTest) cover UTF-8 truncation, FastJson, JWT tampering/expiry/wrong audience/`alg:none`, currency parsing, PBKDF2 rehash, JSON writer, Governor and CircuitBreaker. Python integration tests execute the real Lua scripts against Redis/Postgres, covering view dedupe, migrations 43–45, moderation leases, competing workers and Redis-outage fail-closed behavior. `run-runtime-smoke.sh` sweeps every route and runs authenticated workflows plus feed load at concurrency 8.

---

## 7. End-to-end flows

<details>
<summary><b>Offline-first product feed</b></summary>

```mermaid
sequenceDiagram
    participant UI as Compose
    participant VM as ShopViewModel
    participant R as ShopRepository
    participant DB as Room v20
    participant API as Retrofit
    UI->>VM: observe pagedProducts
    VM->>R: pager
    R->>DB: cached page
    DB-->>UI: instant offline result
    R->>API: fetch next cursor
    API-->>R: items
    R->>DB: upsert
    DB-->>UI: refreshed page
```
</details>

<details>
<summary><b>Reel publish with moderation</b></summary>

```mermaid
sequenceDiagram
    participant UI as ReelEditor
    participant VM as ReelViewModel
    participant W as ReelUploadWorker
    participant B as Drogon /reels
    participant G as Groq moderation
    UI->>VM: publish(reel, 3 frames)
    VM->>W: enqueue (MAX_RETRIES=5)
    W->>B: upload hidden/pending
    B->>G: text + 3-frame vision
    G-->>B: verdict
    B-->>UI: pending → approved/rejected
```
</details>

<details>
<summary><b>Idempotent chat send</b></summary>

```mermaid
sequenceDiagram
    participant UI as ChatScreen
    participant VM as ChatViewModel
    participant WS as ChatWebSocketClient
    participant B as Drogon /messages
    UI->>VM: send(text)
    VM->>UI: optimistic temp message (idempotency key)
    VM->>WS: frame
    WS->>B: deliver
    B-->>WS: ack with same key
    WS-->>VM: reconcile temp → real message
```
</details>

<details>
<summary><b>Token refresh on 401</b></summary>

```mermaid
sequenceDiagram
    participant C as OkHttp API client
    participant A as Authenticator
    participant R as Refresh client
    C->>A: 401
    A->>R: refresh (lock, 30s fail-fast, responseCount<2)
    R-->>A: new access token
    A->>C: retry original request
```
</details>

---

## 8. Screenshots & brand assets

The repository currently commits one JVM screenshot and the launcher artwork. Both are shown here at their real paths:

**Roborazzi greeting screenshot** — `app/src/test/screenshots/greeting.png`, captured by `GreetingScreenshotTest.kt` with `RobolectricDeviceQualifiers.Pixel8` under SDK 36:

![GhassanStore Roborazzi greeting screenshot](app/src/test/screenshots/greeting.png)

**App launcher lockup** — `app/src/main/res/drawable-nodpi/ic_launcher_lockup.png`:

![GhassanStore launcher lockup](app/src/main/res/drawable-nodpi/ic_launcher_lockup.png)

Round launcher icons are also available under `app/src/main/res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/`. To capture more screenshots on a machine with an Android SDK, run:

```bash
./gradlew :app:recordRoborazziDebug
./gradlew :app:verifyRoborazziDebug
```

---

## 9. Build, release & deploy

> [!WARNING]
> The wrapper points at a local Gradle 9.8.2 zip. There is currently **no Android SDK** on this machine, so the last build attempt stopped at `SDK location not found` and Kotlin compilation was never reached.

### Android

```bash
# Windows: use gradlew.bat
./gradlew :app:compileDebugKotlin --no-daemon --warning-mode=all \
  -PKEYSTORE_PATH=/tmp/ci-not-used.jks
./gradlew :app:testDebugUnitTest --no-daemon --warning-mode=all \
  -PKEYSTORE_PATH=/tmp/ci-not-used.jks
./gradlew :app:testDebugUnitTest --tests '*SessionStateTest'
./gradlew :app:assembleDebug --no-daemon --console=plain
./gradlew :app:verifyRoborazziDebug
```

Release builds enforce guards in `app/build.gradle.kts:206-280`: `DemoConfig.ENABLED` false, no demo token without fail-closed guard, keystore + passwords present, strict mode (`CI=true`/`RELEASE_STRICT=1`) refuses the repo-root keystore fallback, tunnel URLs require `-PALLOW_TUNNEL_RELEASE=true`, localhost/private URLs refused, `CERT_PINS` validated as `sha256/<base64 SPKI>`, and a warning when production has no pins. ABI splits are debug-only; release ships one universal APK with arm64-v8a + armeabi-v7a.

### Backend

```bash
docker compose -f backend/docker-compose.yml up -d --build
# The runner tracks applied files in migration_ledger; on an existing database
# use --baseline once (it refuses unless the schema is at the end of the chain)
bash backend/database/migrate-prod.sh
curl -fsS http://localhost:8088/api/v1/health/live
curl -fsS http://localhost:8088/api/v1/health/ready
```

A detailed operator guide lives in [`docs/deploy/oracle-cloud-free-tier.md`](docs/deploy/oracle-cloud-free-tier.md). Deploy is manual-only via `.github/workflows/deploy-oracle.yml`, gated on a successful push CI for the exact SHA and health-checked with automatic rollback.

---

## 10. Testing & quality gates

Fourteen Android unit-test files exist (no `androidTest` suite): `ExampleRobolectricTest`, `GreetingScreenshotTest`, `AppModuleTest`, `DtoParsingTest`, `TokenStoreTest`, `AuthStoreSessionPersistenceTest`, `CountingRequestBodyTest`, `MediaStoreTransientFailureTest`, `ReelStoreViewCountingTest`, `RepositoryTests` (two classes), `SessionStateTest`, `AuthViewModelTest`, `ProductViewModelTest` and `AIViewModelTest`. They cover secure-storage failure handling, transient upload classification, view dedupe, session restore, login stale-result clearing, parsing edge cases and the application-level `SupervisorJob`.

CI (`ci.yml`) runs `actionlint`, shell syntax checks, `compileDebugKotlin`, `testDebugUnitTest`, Redis/Postgres replay tests (`test_durable_reel_views.py`), a Docker build and `backend/tests/run-runtime-smoke.sh`. See [`backend/tests/README.md`](backend/tests/README.md) for the runtime benchmark artifacts and interpretation caveats.

---

## 11. Known issues / risk register

> [!CAUTION]
> Findings are from static reading only. Severity is a review opinion, not a measured incident.

> [!NOTE]
> **Resolved in the fix pass (2026-11-23):** Groq env wiring and strict permissive-flag parsing; `Config` now wired into startup; `ShopDatabase.kt:484` destructive-migration argument; `AiContentModerationService` Moshi adapters; AI ViewModels now Hilt-injected; swallowed sync errors in `ShopViewModel`; `ProfileViewModel` job cleanup; Firebase callback structured concurrency in `AuthViewModel`; chat save/reconnect handling; notification fetch + read; OTP deletion; forgot-password retry guard; delivery/merchant dead UI; reactive offline banner; idle animations; deep-link error handling; FCM avatar host/redirect checks; logout security-key preservation; `HealthController` atomic probe; `g_jwt` null guards; `schema.sql` object-storage CHECK. Remaining items below are the ones still open.

- **Mitigated (verified 2026-12) — `backend/.env` / `backend/src/main.cc:300-315`**: `GROQ_API_KEY` is now a documented fallback for whichever dedicated key is missing, and `MODERATION_PERMISSIVE_WITHOUT_KEY` is parsed strictly (a pasted key is ignored and logged by variable name only). Still recommended: move the key into `GROQ_ASSISTANT_API_KEY`/`GROQ_MODERATION_API_KEY` and set the flag explicitly to `1` or `0`.
- **Resolved (verified 2026-12) — `ShopDatabase.kt:490`**: `fallbackToDestructiveMigrationFrom(true, 1, 2, 3, 4)` is **not** a compile error: Room 2.7 provides the `(boolean, int...)` overload (verified against room-runtime 2.7.0). The boolean enables destructive fallback for all tables; list the versions that must never be destructively migrated.
- **High — `app/schemas/.../20.json`**: the schema JSON was deleted in the working tree in an earlier session; it has been restored and must stay committed because `exportSchema=true`.
- **Resolved (verified 2026-12) — `backend/src/utils/Config.{h,cc}`**: `main.cc:245` now calls `loadFromEnv()` and `validate()` at startup. Validation stays advisory (a note is logged) while the inline checks in `main.cc` remain authoritative. JWT TTL env vars are now applied by `JwtUtil`/`AuthService`.
- **Resolved (verified 2026-12) — `AiContentModerationService.kt`**: the request DTOs now carry `@JsonClass(generateAdapter=true)`.
- **Resolved (verified 2026-12) — `AllAiViewModels.kt`**: the six AI ViewModels are Hilt-injected; no manual `by lazy` repositories remain.
- **Medium — two `Result` types**: custom `core.domain.Result` and `kotlin.Result` coexist, so `AppError` semantics diverge from `Throwable`. Standardize at module boundaries.
- **Medium — `ShopViewModel.kt:113-115,134,149,164`**: several `catch (_: Exception){}` blocks swallow sync failures; `_error` is never set.
- **Medium — `ProfileViewModel.kt:316-322`**: `onCleared` cancels four of six jobs; `productMoreJob`/`reelMoreJob` survive until scope end.
- **Medium — `AuthViewModel.kt:124-131`**: Firebase callback may launch `viewModelScope` after the VM is cleared.
- **Medium — `AppNavigation.kt:201`**: deep-link navigation errors are swallowed and the event consumed, so the link is silently lost.
- **Medium — `ForgotPasswordFlow.kt:126-131,151-165`**: `awaitingAutoLogin` is not reset on failed auto-login, leaving the button stuck.
- **Medium — `OtpBoxes.kt:100-104`**: middle-box deletion pads with spaces then filters digits, shifting trailing digits.
- **Medium — `AddProductScreen.kt:607-644`**: selected delivery companies are collected but never forwarded to `ProductViewModel.addProduct`; `onSuccess()` navigates even on failure (`223`).
- **Medium — `NotificationViewModel.fetchNotifications()`** is never called from the UI, so the drawer badge stays at 0 while `NotificationsScreen` shows a different in-memory list.
- **Medium — `SessionState.kt:185-187`**: logout deletes `BIOMETRIC_ENABLED`, `PIN_HASH`, `ENCRYPTION_KEY`; confirm intentional.
- **Medium — `MyFirebaseMessagingService.kt:400-450`**: push-supplied avatar URLs are fetched with http allowed in debug, bounded to 1 MB/2048 px; restrict to https + allowlisted hosts.
- **Medium — `backend/schema.sql:530-534`**: baseline CHECK lacks `'object'` added in migration 38; a DB built from `schema.sql` alone rejects object-storage assets. Always apply the full chain.
- **Medium — `backend/src/main.cc:292-299`**: `STORAGE_MODE=object/s3` is accepted but storage is always local; direct upload is gated by `STORAGE_UPLOAD_*`.
- **Low — dead/unreachable UI**: `EditProfile` and `EmailVerification` routes, `SearchSuggestionsDropdown`, `SimpleAddProductSheet`, dashboard navigation callbacks, `SplashScreen.onLoginClick`, `LoginScreen.onNavigateToSignup`, `ReelEditorScreen.uploadWorkInfo`, `qr_pending` branch (`AppNavigation.kt:652-671`).
- **Low — `MerchantProfileScreen.kt:223,162,396-415`**: hardcoded "0" following and "بائع معتمد"; edit sheet unreachable.
- **Low — `OrdersScreen.kt:55-59`**: offline banner uses a one-shot tick instead of a live `NetworkCallback`.
- **Low — idle animations**: `NotificationsScreen.kt:159-168`, `CallIncomingOverlay.kt:82-100`, `ReelTrackingScreen.kt:169-172`, `EmailVerificationScreen.kt:65-70`.
- **Low — `backend/HealthController.cc:62`**: stale-probe timestamp trick can reuse an expired probe for ~1 ms.
- **Low — `ProductController.cc:768,1078`**: `extern g_jwt` used without null guard.
- **Low — `secrets.properties`** (gitignored): live-looking third-party credentials exist in the working tree; release only warns when `CERT_PINS` is empty.

---

## 12. Conventions for contributors

1. **Compose** — screens stay stateless; hoist business state to ViewModels; use `collectAsStateWithLifecycle`; key lazy lists by stable ids.
2. **Coroutines** — structured concurrency only (`viewModelScope`, injected scopes, `SupervisorJob` at app scope); handle `CancellationException`; no `GlobalScope`.
3. **Room** — every schema change needs a migration; keep `app/schemas/**/*.json` committed; never destructively migrate released versions.
4. **DI** — get dependencies from Hilt; avoid manually constructing repositories/ViewModels.
5. **Networking** — DTOs stay in `data/ai/dto`, map at the boundary; keep cert pinning, refresh guards and viewer-independent feed header stripping intact.
6. **Design** — Material 3 tokens / `LocalAppColors` only; no hardcoded hex palettes in new screens; preserve RTL.
7. **Tests** — add one test per changed branch; run `./gradlew :app:testDebugUnitTest --no-daemon --warning-mode=all -PKEYSTORE_PATH=/tmp/ci-not-used.jks` and report the exact command and result.
8. **Backend** — apply the full migration chain; never commit `.env`, `fcm-service.json`, `uploads/`, keystores or local tool configs.

---

## 13. About this document

- Generated on **2026-11-23** from a full static read of the repository: 35 Compose screens, all ViewModels/use cases/domain models, the complete data/DI/Room/network/sync/AI/media/push layer, all 16 Drogon controllers and their services/utilities, database migrations 02–46, CI/deploy workflows, tests and assets.

### Verification performed (2026-11-23)

- **Backend Docker build — PASS.**
  ```bash
  docker build -f backend/Dockerfile -t ghassanstore-backend:local --build-arg BUILD_JOBS=2 backend
  docker build -f backend/Dockerfile -t ghassanstore-backend:test --build-arg BUILD_TESTS=ON --build-arg BUILD_JOBS=2 backend
  ```
  Drogon 1.9.14 + redis++ 1.3.15 built from source, the service binary linked, and `all shared libraries resolve` passed.
- **Backend unit tests — PASS (1/1, 100%).** The `BUILD_TESTS=ON` image runs `ctest --output-on-failure` during the build: `100% tests passed, 0 tests failed out of 1`. This required linking `${ARGON2_LIB}` into the unit-test target in `backend/CMakeLists.txt`.
- **Migration dry-run — PASS (schema.sql + migrations 02→46, all verify steps OK).** Run in an isolated throwaway Postgres 15.7 container, with no backup files and without touching any running service:
  ```bash
  docker run -d --name gs_migrate_db --network gs_migrate_net \
    -e POSTGRES_PASSWORD=testpass -e POSTGRES_DB=migratetest postgres:15.7-alpine
  docker run --rm --network gs_migrate_net \
    -e DATABASE_URL=postgresql://postgres:testpass@gs_migrate_db:5432/migratetest \
    -v "$PWD/backend/database:/migrations:ro" postgres:15.7-alpine \
    sh /migrations/migrate-prod.sh --allow-local --no-backup
  ```
- **Android / Gradle — NOT run**, as requested and because no Android SDK is installed. When an SDK is available, run `./gradlew :app:testDebugUnitTest --no-daemon --warning-mode=all -PKEYSTORE_PATH=/tmp/ci-not-used.jks`.
- **Runtime smoke / route sweep — NOT run** (it would start additional backend/Redis containers; only isolated build and migration verification were performed).

- All `file:line` references point to the code as read at generation time; verify against your checkout before acting on a risk item.
- Operator docs: [`docs/deploy/oracle-cloud-free-tier.md`](docs/deploy/oracle-cloud-free-tier.md) · backend tests: [`backend/tests/README.md`](backend/tests/README.md).

---

<div align="center">

**Built with care for GhassanStore — clarity, correctness, craft.** 🤍

</div>
