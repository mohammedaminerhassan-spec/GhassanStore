# Changelog

All notable changes to this project are documented here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- Community health files in `.github/`: Code of Conduct, Contributing guide, Security policy, issue templates, pull-request template, Dependabot, and CODEOWNERS.
- Dual licensing: the project is now available under both the MIT License (`LICENSE-MIT`) and the Apache License 2.0 (`LICENSE-APACHE`); recipients may choose either set of terms.

## [1.0.0] - 2026-12-07

First documented release of the full-stack system.

### Added

- **Android application** (Kotlin, Jetpack Compose, Material 3): marketplace with catalog, categories, merchant profiles and barcode/QR lookup; merchant dashboard and content management; vertical Reels feed with editor and upload tracking; persistent one-to-one messaging; voice/video calls (Agora); orders and PayPal subscriptions; FCM notifications with deep links; AI assistant, product/image analysis, semantic search, recommendations, feed ranking, sales coach, and content moderation. Room-backed offline data (schema v20) with WorkManager sync, four-language in-code localization (Arabic RTL, Amazigh, English, French), and encrypted token storage.
- **Backend service** (C++20, Drogon/Trantor): 94 HTTP routes and 4 WebSocket paths under `/api/v1` (auth, products, orders, payments, reels, social, conversations, calls, media, AI, moderation, analytics, admin, health); 15 bounded worker pools with Governor admission control, request coalescing, circuit breakers, and durable reel-view flushing; PostgreSQL persistence (`schema.sql` + migrations 02–48) with optional Redis L2 caching.
- **Infrastructure**: multi-arch Docker image (Ubuntu 24.04), NGINX reverse proxy with caching and rate limits, Docker Compose stack with PostgreSQL/PgBouncer/Redis profiles and optional Cloudflare Tunnel / ngrok ingress, production tuning override, and database migration/backup scripts.
- Provider integrations: Firebase (Auth, FCM, Crashlytics), Google and Facebook sign-in, PayPal, Groq AI, Resend email, Agora RTC token signing, and optional S3-compatible presigned uploads.
