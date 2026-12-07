<img src="app/src/main/res/drawable/ghassanstore-banner.png" alt="GhassanStore — A high-performance commerce and social-commerce platform" width="100%" style="width: calc(100% + 128px); max-width: none; margin-left: -64px; margin-right: -64px; margin-top: -32px;" />

<div align="center">

<h3>High-Performance Social-Commerce Platform · Native Android &amp; C++20 Backend</h3>

<p>
  <sub>
    Built for speed, low memory footprint, and real-time scale — combining a <strong>Kotlin + Jetpack Compose</strong> client
    with a <strong>C++20 / Drogon</strong> backend tuned for <strong>Oracle Cloud ARM64</strong>.
  </sub>
</p>

<p>
  <a href="https://developer.android.com"><img src="https://img.shields.io/badge/Android-API%2024--36-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android" /></a>
  <a href="https://kotlinlang.org"><img src="https://img.shields.io/badge/Kotlin-2.2.10-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin 2.2.10" /></a>
  <a href="https://developer.android.com/jetpack/compose"><img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" /></a>
  <a href="https://isocpp.org"><img src="https://img.shields.io/badge/C%2B%2B20-Drogon%20v1.9.14-00599C?style=for-the-badge&logo=cplusplus&logoColor=white" alt="C++20 & Drogon" /></a>
</p>

<p>
  <a href="https://www.postgresql.org"><img src="https://img.shields.io/badge/PostgreSQL-15.7-4169E1?style=for-the-badge&logo=postgresql&logoColor=white" alt="PostgreSQL 15.7" /></a>
  <a href="https://redis.io"><img src="https://img.shields.io/badge/Redis-7.2-DC382D?style=for-the-badge&logo=redis&logoColor=white" alt="Redis 7.2" /></a>
  <a href="https://www.docker.com"><img src="https://img.shields.io/badge/Docker-Multi--Arch-2496ED?style=for-the-badge&logo=docker&logoColor=white" alt="Docker" /></a>
  <a href="https://nginx.org"><img src="https://img.shields.io/badge/NGINX-1.27-009639?style=for-the-badge&logo=nginx&logoColor=white" alt="NGINX 1.27" /></a>
</p>

<p>
  <a href="https://build.nvidia.com"><img src="https://img.shields.io/badge/NVIDIA%20NIM-Nemotron%203.5-76B900?style=for-the-badge&logo=nvidia&logoColor=white" alt="NVIDIA NIM" /></a>
  <a href="https://ai.google.dev"><img src="https://img.shields.io/badge/Gemini-2.5%20Flash%20Lite-8E75B2?style=for-the-badge&logo=googlegemini&logoColor=white" alt="Google Gemini" /></a>
  <a href="https://firebase.google.com"><img src="https://img.shields.io/badge/Firebase-Auth%20%26%20FCM-FFCA28?style=for-the-badge&logo=firebase&logoColor=black" alt="Firebase" /></a>
  <a href="https://docs.agora.io/en"><img src="https://img.shields.io/badge/Agora-RTC%204.4-099DFD?style=for-the-badge&logo=agora&logoColor=white" alt="Agora" /></a>
  <a href="https://developer.paypal.com"><img src="https://img.shields.io/badge/PayPal-Checkout%20%26%20Subs-00457C?style=for-the-badge&logo=paypal&logoColor=white" alt="PayPal" /></a>
</p>

<p>
  <a href="#features">Features</a> •
  <a href="#architecture">Architecture</a> •
  <a href="#android-client">Android Client</a> •
  <a href="#cpp-backend">C++20 Backend</a> •
  <a href="#security--infrastructure">Security &amp; Infra</a> •
  <a href="#quick-start">Quick Start</a> •
  <a href="#technology-stack">Tech Stack</a>
</p>

</div>

---

<div align="center">

| ⚡ **97+ HTTP Routes &amp; 4 WS** | 🧠 **15 Bounded Pools** | 🗄️ **Room v21 + 49 SQL** | 🛡️ **Zero-Trust Auth** |
| :---: | :---: | :---: | :---: |
| Non-blocking Drogon I/O + Governor | Single-flight coalescing + L1/L2 cache | Offline-first SQLite + PostgreSQL | Rotating JWT + Argon2id + SPKI pin |

</div>

---

## Features

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>🛍️ Commerce &amp; Catalogue</h3>
      <ul>
        <li><strong>VS Code-Style Catalogue:</strong> 35+ categories in a sleek top tab bar, live Redis-backed search, and keyset pagination.</li>
        <li><strong>Rich Product Details:</strong> Multi-image gallery with thumbnails, stock selector, QR/barcode lookup, maps, and direct seller chat.</li>
        <li><strong>Personal vs. Professional Mode:</strong> New accounts start as consumers; switching to <em>Professional Mode</em> unlocks store branding, publishing (<code>+</code>), analytics, and delivery tools.</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>🎬 Social Reels &amp; Sharing</h3>
      <ul>
        <li><strong>Instagram-Grade Reels:</strong> Vertical <code>Media3</code> ExoPlayer with shared 200 MB LRU disk cache and 3-player budget.</li>
        <li><strong>Reels &amp; Product Studio:</strong> On-device compression, 3-frame safety extraction, and AI-assisted descriptions.</li>
        <li><strong>WhatsApp-Style &amp; App-Link Sharing:</strong> Share directly to in-app chats or external apps via verified <code>https://ghassanstore.ma</code> &amp; <code>ghassanstore://</code> deep links.</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>💬 Real-Time Chat &amp; Agora Calls</h3>
      <ul>
        <li><strong>Unified WebSocket + REST:</strong> Text, voice notes, locations/maps, product cards, images, files, typing, and read receipts.</li>
        <li><strong>Voice &amp; Video Calling:</strong> Agora RTC with translucent glassmorphic controls and live voice/video handoff.</li>
        <li><strong>Background Wakeup:</strong> High-priority data-only FCM wakes the device for incoming calls and notifications even when killed.</li>
      </ul>
    </td>
    <td width="50%" valign="top">
      <h3>🤖 Role-Aware AI &amp; Safety</h3>
      <ul>
        <li><strong>“Ghassan” Assistant (NVIDIA NIM):</strong> Powered by <code>nvidia/nemotron-3.5-lightning-30b-a3b</code> in eloquent Modern Standard Arabic, reading live DB context per role.</li>
        <li><strong>Smart Moderation (Gemini):</strong> <code>gemini-2.5-flash-lite</code> text &amp; vision safety screening tuned for minimal token quota.</li>
        <li><strong>Commerce Intelligence:</strong> Semantic search, price-range suggestions, product scoring, and ranked feeds.</li>
      </ul>
    </td>
  </tr>
</table>

---

## Architecture

```mermaid
flowchart LR
    Client["📱 Android App<br/>Kotlin · Compose · Room v21"]
    Edge["🌐 NGINX 1.27<br/>TLS · Cache · Rate Limits · WS"]
    API["⚙️ Drogon C++20<br/>16 Controllers · 15 Pools · Governor"]
    PG[("🐘 PostgreSQL 15.7<br/>+ PgBouncer")]
    Redis[("⚡ Redis 7.2<br/>L2 Cache &amp; View Queue")]
    AI["🧠 AI Providers<br/>NVIDIA NIM · Gemini Flash Lite"]
    Cloud["☁️ External Services<br/>Firebase · Agora · PayPal · Resend · S3/R2"]

    Client --> Edge --> API
    API --> PG
    API --> Redis
    API --> AI
    API --> Cloud
```

- **Read Path:** `NGINX micro-cache` → `In-process LRU` → `Single-flight Coalescer` → `Redis L2` → `PostgreSQL Read Pool`.
- **Write &amp; Moderation Path:** Immediate DB commit as `pending` → async `ModerationRunner` pool → `Gemini 2.5 Flash Lite` verdict → cache invalidation.
- **Resilience:** Governor admission control returns `503` early before queues saturate; circuit breakers isolate every external provider.

---

## Android Client

| Layer | Location | Highlights |
| :--- | :--- | :--- |
| **Bootstrap** | `app/`, `MainActivity.kt` | Hilt DI, WorkManager, Coil disk cache, one-time intro splash, on-demand permissions, App Links |
| **UI &amp; Navigation** | `ui/screens/`, `ui/components/`, `ui/navigation/` | 33 Compose destinations, Material 3, RTL-aware transitions, role-gated bottom bar &amp; drawer |
| **State** | `ui/viewmodel/` (18 VMs) | StateFlows, PayPal &amp; upload controllers, lifecycle-aware collection |
| **Domain &amp; Data** | `domain/`, `data/` | `ShopRepository` facade over 8 stores, Room v21 (`WAL`, migrations v5→v21), Retrofit + Moshi, 4 OkHttp clients |
| **Security &amp; Core** | `core/` | AES256-GCM `EncryptedSharedPreferences`, optional SPKI pinning, `ar`/`am`/`en`/`fr` localization |

---

## C++20 Backend

| Component | Location | Responsibility |
| :--- | :--- | :--- |
| **Bootstrap** | `src/main.cc` | Startup config validation, DB/Redis wiring, periodic cleanup/flush jobs, graceful signal drain |
| **Controllers (16)** | `src/controllers/` | Auth &amp; Professional Mode, Products, Reels, Social, Chat WS, Calls, Orders, PayPal, AI, Media, Admin, Health/AppLinks |
| **Services (6)** | `src/services/` | `AuthService` (JWT rotation), `PasswordService` (Argon2id/PBKDF2), `FcmService`, `GroqService` (NVIDIA NIM + Gemini), `AgoraService`, `EmailService` |
| **Utilities** | `src/utils/` | `HttpClient` (HTTP/2 + Keep-Alive `thread_local` libcurl), `Governor`, `WorkerPools`, `Coalescer`, `CircuitBreaker`, `simdjson` |

---

## Security &amp; Infrastructure

- **Auth &amp; Storage:** Argon2id/PBKDF2 password hashing, rotating refresh-token families with reuse detection, fail-closed ban checks, and AES256-GCM encrypted client storage.
- **Media &amp; Upload Safety:** Daily upload quotas, magic-byte validation, direct-to-S3/R2 SigV4 presigned uploads, and internal-only private chat media serving.
- **Oracle Cloud Always Free Sizing (`VM.Standard.A1.Flex` — 2 OCPU / 12 GB ARM64):**

| Service | Image | Profile | CPU / Memory Limit |
| :--- | :--- | :--- | :--- |
| `backend` | 3-stage Ubuntu 24.04 (`mimalloc`) | `default` | `1.0` CPU / `2G` |
| `nginx` | `nginx:1.27-alpine` | `default` | `0.25` CPU / `256M` |
| `redis` | `redis:7.2-alpine` | `default` | `0.25` CPU / `512M` |
| `db` | `postgres:15.7-alpine` | `local-db` | `0.75` CPU / `2G` |
| `pgbouncer` | `edoburu/pgbouncer:1.22.1-p0` | `local-db` | `0.10` CPU / `128M` |
| `cloudflare` / `ngrok` | `cloudflared` / `ngrok:alpine` | `*-tunnel` | `0.25` CPU / `128–256M` |

---

## Quick Start

```powershell
# 1. Configure secrets in backend/.env (NVIDIA_API_KEY, GEMINI_API_KEY, JWT_SECRET, etc.)
cd backend
docker compose --profile local-db up -d --build

# 2. Build the Android APK (SDK configured in local.properties)
cd ..
.\gradlew.bat assembleDebug
```

---

## Technology Stack

<details>
<summary><strong>Click to expand full Android, Backend &amp; Infrastructure stack</strong></summary>

### Android
- **Core:** Kotlin `2.2.10` · Java `17` · AGP `9.0.1` · KSP `2.2.10-2.0.2`
- **UI:** Jetpack Compose BOM `2024.12.01` · Material 3 · Coil `3.0.4` · Markdown Renderer `0.34.0`
- **Architecture:** Hilt `2.60.1` · Navigation Compose `2.8.5` · Room `2.7.0` · Paging `3.3.6` · WorkManager `2.12.0`
- **Networking:** Retrofit `2.11.0` · OkHttp `4.12.0` · Moshi `1.15.2`
- **Media &amp; RTC:** Media3 `1.7.1` · CameraX `1.6.2` · Agora RTC `4.4.1` · ML Kit · ZXing · OSMDroid
- **Firebase &amp; Security:** Firebase BOM `33.7.0` · Credential Manager `1.6.0` · Security Crypto `1.1.0`

### Backend &amp; Data
- **Framework:** Drogon `v1.9.14` + Trantor · C++20 · CMake · `mimalloc`
- **JSON &amp; HTTP:** `simdjson` · JsonCpp · `libcurl` (HTTP/2 + Keep-Alive) · OpenSSL
- **Data &amp; Auth:** PostgreSQL `15.7` (`libpq`) · PgBouncer `1.22.1` · Redis `7.2` (`hiredis` + `redis-plus-plus`) · `Argon2` · `xxHash`
- **AI &amp; Providers:** NVIDIA NIM (`nemotron-3.5-lightning-30b-a3b`) · Google Gemini (`gemini-2.5-flash-lite`) · Firebase FCM · Agora · PayPal · Resend

</details>

<details>
<summary><strong>Click to expand Repository Structure</strong></summary>

```text
.
├── app/                                # Android app (ui / domain / data / core, Room schemas v5–v21)
├── backend/
│   ├── src/main.cc                     # Entrypoint, startup validation, background schedulers
│   ├── src/controllers/                # 16 HTTP/WS controllers
│   ├── src/services/                   # Auth, Password, FCM, NVIDIA/Gemini AI, Agora, Email
│   ├── src/utils/                      # Cache, Governor, Pools, Coalescer, Breakers, HttpClient
│   ├── database/                       # schema.sql + migrations 02–49 + backup/migrate scripts
│   ├── CMakeLists.txt · Dockerfile     # C++20 multi-arch Ubuntu 24.04 build
│   ├── docker-compose.yml              # Stack (+ local-db / tunnel profiles)
│   ├── docker-compose.prod.yml         # 2-OCPU ARM64 production tuning
│   └── nginx.conf · .env.example
├── .github/                            # Governance, security policy, issue/PR templates
├── LICENSE-MIT · LICENSE-APACHE        # Dual license
└── build.gradle.kts · settings.gradle.kts · gradle/libs.versions.toml
```

</details>

---

## License

Dual-licensed under the [MIT License](LICENSE-MIT) and the [Apache License 2.0](LICENSE-APACHE). Contributions are welcome — see [CONTRIBUTING](.github/CONTRIBUTING.md), [Code of Conduct](.github/CODE_OF_CONDUCT.md), [SECURITY](.github/SECURITY.md), and [CHANGELOG](.github/CHANGELOG.md).
