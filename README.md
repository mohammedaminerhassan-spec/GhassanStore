# GhassanStore

GhassanStore is a native Android social-commerce application backed by a standalone Rust API. This branch contains the Android client, Actix Web backend, PostgreSQL schema, and CI workflows.

## Technology

| Area | Implementation |
| --- | --- |
| Android | Kotlin, Jetpack Compose, Material 3, Hilt |
| Local/offline data | Room 2.7 (schema v24), Paging 3, WorkManager |
| Networking | Retrofit, OkHttp, Moshi |
| Backend | Rust, Actix Web, Tokio |
| Database | PostgreSQL through SQLx; compatible with Neon |
| Cache / coordination | Redis 7 |
| Real-time messaging | Authenticated WebSocket with durable PostgreSQL message persistence |
| Push notifications | Firebase Cloud Messaging |
| Authentication | JWT access/refresh tokens, Argon2, Google/Firebase identity |
| Calls | Agora RTC; optional TURN server |
| Payments | PayPal Orders API and verified webhooks |
| Media | Multipart upload with optional S3-compatible direct upload |

## Architecture

The Android client is offline-first. Room stores products, Reels, conversations, messages, notifications, and pending upload/synchronization work. Repositories coordinate local state with authenticated REST calls. WorkManager retries media and catalog operations across process restarts and network interruptions.

The Rust API owns business rules and durable server state. SQLx manages five PostgreSQL migration files in `backend/migrations`. The PostgreSQL schema is organized into five descriptive, date-versioned forward migrations: identity and authentication; catalog and moderation; social activity and notifications; messaging, calls and media storage; and commerce, payments and maintenance. Existing Neon installations retain their legacy SQLx migration history; the five new migrations are applied after it. Room migrations are separate and remain in the Android source tree.

Chat messages are written transactionally to PostgreSQL and delivered through an authenticated WebSocket. FCM sends notifications and incoming-call wakeups; it is not the source of truth for messages.

Media uploads use the backend multipart endpoint when object storage is unavailable. With an S3-compatible bucket configured, the Android client requests a short-lived presigned PUT URL, uploads directly, and calls the API to verify/register the object. Private chat media remains behind authenticated access checks.

## Repository layout

```text
app/                   Android client
  src/main/            Compose UI, ViewModels, repositories, Room, networking
  schemas/             Room schema snapshots
backend/
  src/                 Actix routes, auth, media, push, configuration
  migrations/          Exactly five PostgreSQL migrations (0066–0070)
  Dockerfile
  docker-compose.yml
.github/workflows/     Android and backend CI
```

## Configuration

Create `backend/.env` from `backend/.env.example`. Keep all credentials out of Git.

Required for the API:
- `DATABASE_URL`: Neon or another PostgreSQL connection string.
- `JWT_SECRET`: a random secret of at least 32 characters.
- `PUBLIC_BASE_URL` and `CORS_ORIGIN`.

Configure Redis for shared rate limits, upload quota coordination, and multi-instance behavior. Configure the Firebase service account, PayPal and Agora values only for the features that use them.

For direct S3-compatible uploads, configure the provider endpoint, region, bucket, access key, secret key, and public CDN base URL. When object-storage settings are absent, the client can use the multipart backend fallback. Never commit `.env`, Firebase service-account JSON, keystores, or API secrets.

## Build and verification

Backend:

```bash
cd backend
cargo check
cargo test
cargo build --release
docker compose config
```

Android:

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
./gradlew :app:lintDebug
```

Production release builds require the real Firebase configuration, signing keystore, passwords, certificate pins, and production API URL. CI always verifies the debug app and only runs a signed release build when those production secrets are available.

## Deployment notes

- Put the API behind HTTPS and a reverse proxy configured for WebSocket upgrades.
- Keep Neon TLS enabled and size the SQLx pool within the database connection budget.
- Use persistent storage only when local multipart uploads are intentionally enabled.
- Use shared Redis and object storage for multi-instance deployments.
- Check readiness and application logs after applying migrations.

## License

Dual-licensed under MIT and Apache-2.0. See [LICENSE-MIT](LICENSE-MIT) and [LICENSE-APACHE](LICENSE-APACHE).
