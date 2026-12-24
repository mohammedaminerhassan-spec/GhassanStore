# GhassanStore

Full-stack marketplace platform for Moroccan merchants and shoppers — Android client (Jetpack Compose) + Rust/Actix Web backend + PostgreSQL + Redis, deployed with Docker Compose.

## What this is

**GhassanStore** is a local-marketplace system built around small merchants in Morocco:

- **Mobile app** (`app/`): Kotlin + Jetpack Compose + Material 3 + Hilt. Catalog, categories, merchant profiles, barcode/QR lookup, vertical Reels feed with editor and upload tracking, persistent one-to-one messaging, voice/video WebRTC calls (Agora signaling over chat WS), orders and PayPal subscriptions, FCM notifications with deep links, AI assistant, product/image analysis, semantic search, recommendations, feed ranking, sales coach, and content moderation. Room-backed offline data (schema v24) with WorkManager sync, four-language in-code localization (Arabic RTL, Amazigh, English, French), and encrypted token storage.
- **Backend service** (`backend/`): Rust + Actix Web (`edition 2021`). 94 HTTP routes and 4 WebSocket paths under `/api/v1` (auth, products, orders, payments, reels, social, conversations, calls, media, AI, moderation, analytics, admin, health). PostgreSQL persistence (`schema.sql` + migrations 01–65) with optional Redis L2 caching. FCM push, PayPal sandbox, Agora RTC token signing, Google/Firebase social login, Resend email, NVIDIA LLM for AI features.
- **Infrastructure**: Docker Compose stack (PostgreSQL 16, Redis 7, Actix backend, optional coturn TURN/STUN), multi-stage release Docker image, GitHub Actions CI for Android unit tests/lint and backend Docker build.

## Repository layout

| Path | Contents |
|------|----------|
| `app/` | Android application (Kotlin, Jetpack Compose, Room, Hilt, Coil3, Media3, WorkManager, Firebase) |
| `backend/` | Rust Actix Web API (`src/`), PostgreSQL migrations (`migrations/`), Docker Compose deployment |
| `app/schemas/` | Room database schema exports |
| `gradle/` + `gradle/libs.versions.toml` | Gradle wrapper and single source of truth for dependency/plugin versions |
| `.github/` | CI workflow, issue/PR templates, Dependabot, CODEOWNERS, security policy |
| `audit/AUDIT_AND_FIX_PLAN.md` | Working audit notes and fix plan (not part of the product) |

## Tech highlights

**Android**
- Jetpack Compose UI, Material 3, liquid-glass cards, RTL support (Arabic), Cairo font
- Hilt DI, Coroutines + Flow, Paging 3, Room (WAL, migrations v5→24)
- Coil3 image loading with disk + memory cache; Media3 ExoPlayer for Reels with LRU disk cache
- WorkManager + SyncBroadcastReceiver for offline-first sync (products, orders, messages, comments, reels)
- Encrypted token storage (EncryptedSharedPreferences), FCM push with full-screen call intents
- WebRTC calls via WebSocket signaling + `assets/call.html` RTCPeerConnection; TURN/STUN from backend
- Minimum SDK 24, target SDK 36, AGP 9.0.1, Kotlin 2.2.10, Java 17

**Backend**
- Actix Web + sqlx (PostgreSQL), Redis (optional), tokio, serde, jsonwebtoken (HS256), argon2id
- Cursor-based pagination, idempotency keys, refresh-token families with tombstones, rate limiting
- PayPal sandbox orders/capture/webhook, FCM v1 push, Agora AccessToken2 + TURN iceServers
- NVIDIA NIM LLM for sales coach, product analysis, image moderation, price suggestions
- PostgreSQL constraints, triggers for denormalized counters, migration audit (NOT VALID → VALIDATED)

**Infrastructure**
- `docker-compose.yml`: `db` (Postgres 16, tuned), `redis` (7, maxmemory 512MB LRU), `backend` (release image, healthcheck), optional `coturn` profile
- `backend/Dockerfile`: cargo build cache, non-root `app` user, healthcheck on `/api/v1/health/live`
- `.github/workflows/ci.yml`: Android unit tests + lint on Java 21; backend Docker image build + binary smoke test

## Getting started

### Android (local)
Requires JDK 21, Android SDK platform 36, and a `local.properties` with `sdk.dir`.
1. Provide `app/google-services.json` (base64 secret `GOOGLE_SERVICES_JSON_B64` in CI) and `secrets.properties` (API keys).
2. `./gradlew :app:testDebugUnitTest` — unit tests
3. `./gradlew :app:lintDebug` — lint
4. `./gradlew :app:assembleDebug` — debug APK

`secrets.properties` is gitignored; CI injects it from `SECRETS_PROPERTIES_B64`.

### Backend (local)
Requires Rust stable and PostgreSQL 16 (+ Redis optional).
1. Copy `backend/.env.example` to `backend/.env` and fill `DATABASE_URL`, `JWT_SECRET` (≥32 chars), provider keys.
2. `cargo check --manifest-path backend/Cargo.toml`
3. `cargo run --manifest-path backend/Cargo.toml` — runs migrations automatically on startup and binds `0.0.0.0:8080`.

### Docker (full stack)
```bash
docker compose up -d
```
Healthcheck: `http://127.0.0.1:8080/api/v1/health/live`. Optional TURN: `docker compose --profile turn up -d`.

## Environment variables (key ones)

| Variable | Default | Notes |
|----------|---------|-------|
| `DATABASE_URL` | `postgres://ghassan:CHANGE_ME@db:5432/ghassanstore` | or Neon pooled URL |
| `JWT_SECRET` | required | ≥32 chars |
| `REDIS_URL` | optional | L2 cache / rate limits |
| `PAYPAL_MODE` | `sandbox` | `live` for production |
| `PAYPAL_CURRENCY` | `MAD` | display currency |
| `NVIDIA_API_KEY` | optional | LLM features disabled if absent |
| `AGORA_APP_ID / CERTIFICATE` | optional | WebRTC token signing |
| `FIREBASE_SERVICE_ACCOUNT_JSON` | `config/fcm-service.json` | FCM push |
| `TRUST_PROXY_HEADERS` | `0` | enable only behind a trusted reverse proxy |

Never commit real credentials, keystores, or service-account files. `.env`, `secrets.properties`, `*.jks`, and `*service-account*.json` are gitignored.

## Contributing

1. Branch from `main`, keep the change focused, reference the issue (`Fixes #123`).
2. Fill in the pull-request template (summary, what changed, how tested).
3. Android: `./gradlew :app:testDebugUnitTest` and `./gradlew :app:lintDebug`.
4. Backend: `cargo check` and Docker image build; `/api/v1/health/live` must answer.
5. Document user-visible changes under `[Unreleased]` in `.github/CHANGELOG.md`.

See `.github/CONTRIBUTING.md`, `.github/SECURITY.md` (report vulnerabilities privately via GitHub security advisories), and `.github/CODE_OF_CONDUCT.md`.

## License

Dual-licensed under MIT (`LICENSE-MIT`) or Apache 2.0 (`LICENSE-APACHE`) at recipient's option.
