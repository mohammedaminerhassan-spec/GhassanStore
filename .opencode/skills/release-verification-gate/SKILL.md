---
name: release-verification-gate
description: Gate GhassanStore backend changes on clean builds, DB migrations, API contract tests, resource limits, load evidence and rollback safety.
compatibility: opencode
---

# GhassanStore Release Verification Gate

## Never mark complete without evidence
Keep a checklist of commands actually run, exit codes, key outputs and environment. A missing compiler/library/runtime is a blocked test, not pass. Never fabricate load results. Do not edit the source ZIP or audit report as if they were verified artifacts.

## Gate
1. Clean CMake configure/build using the intended Release/RelWithDebInfo and exact production dependencies; record optional Redis/simdjson/xxhash/mimalloc features actually enabled.
2. Unit and integration tests for affected controllers, authorization, data validation, queue saturation, provider failure, shutdown and cache invalidation.
3. Fresh PostgreSQL initialization using the exact declared image/version; apply every migration; test upgrade and restore paths.
4. Docker Compose resolved configuration, real resource limits from `docker inspect`/cgroups, startup health/readiness and tunnel behavior.
5. Android API contract/smoke tests only for the affected network/upload/auth workflows in this phase, not a full frontend redesign.
6. Load/soak/failure tests on authorized staging with p95/p99, throughput/errors, CPU/RSS, queue/DB/Redis/disk metrics.
7. Security checks for auth, object ownership, payment/webhook, public/private media, secret exposure and moderation fail paths.
8. Rollback and compatibility plan for schema/API/config changes, documented env vars, backups, and deploy order.

## Release recommendation
Use one of: BLOCKED (P0 remains), CONDITIONAL (functional tests pass but runtime/load proof missing), or READY FOR STAGED RELEASE (required tests and measured SLOs pass). Never certify zero downtime/zero bugs or a user/RPS count without data.
