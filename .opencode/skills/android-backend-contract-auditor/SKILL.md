---
name: android-backend-contract-auditor
description: Verify GhassanStore Retrofit API contracts against Drogon routes while restricting Android inspection to backend integration in this phase.
compatibility: opencode
---

# Android–Backend Contract Auditor

## Scope boundary
Review Kotlin source only where it defines HTTP/WebSocket requests, Retrofit annotations, DTO serialization, auth refresh, upload/media URLs, retries/timeouts and error handling for endpoints changed by a backend fix. Do NOT perform a full Compose UI/UX, screens, animations, navigation, or Android library optimization pass in this phase. That is a separate later phase.

## For every endpoint
Record the exact method/path on both client and server; request key types/nullable fields; response schema; status codes; auth/role requirement; pagination/query parameters; timeout/retry/idempotency behavior; and error mapping. Route-name match alone does not prove contract match. Add contract/integration tests where possible.

## Known GhassanStore cases to recheck
- `AiApiService.kt` calls `/api/v1/ai/vision/analyze` and `/api/v1/ai/analytics/report`; corresponding Drogon routes exist in `AiController.h`, but behavior needs semantic verification.
- `AiContentModerationService.kt` calls `/api/v1/ai/moderate-content` and `/api/v1/ai/analyze-images`; route exists but current server implementation appears text-only for image analysis.
- `NetworkModule.kt` refresh calls `/api/v1/auth/refresh`; `BuildConfig.BASE_URL` release/debug defaults should be checked against actual deployment.
- product moderation pending/visibility and local media URLs can create UI/API consistency issues even if the route path matches.

## Rules
- Never hide API failures with a fake success DTO or placeholder scores.
- Keep response contracts backward compatible or document versioned rollout/migration.
- Validate 401/refresh, 403, 404, 413, 422, 429, 500/503, malformed response, timeouts, network loss, cancellation and retry behavior.
- Do not log credentials, tokens, private media URLs or sensitive request bodies.
- Don't call endpoints matched until an actual integration or contract test is run.
