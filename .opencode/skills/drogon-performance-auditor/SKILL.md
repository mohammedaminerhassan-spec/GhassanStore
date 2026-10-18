---
name: drogon-performance-auditor
description: Review and optimize GhassanStore C++/Drogon request paths, worker pools, blocking I/O, queueing and tail latency using evidence.
compatibility: opencode
---

# Drogon Performance Auditor

## Always inspect the real version
Read `backend/CMakeLists.txt`, Dockerfile, config, controllers, `RequestOffload.h`, `AsyncWorker.cc`, and `WorkerPools.cc`. Verify Drogon API usage against the installed/check-out version's headers/docs; never invent methods.

## Main rules
- Do not block Drogon event-loop threads with synchronous PostgreSQL, curl/network calls, heavy filesystem work, or CPU-heavy transforms. Trace each `execSqlSync`, libcurl execution, filesystem write and media operation to its execution context. A synchronous call inside a bounded worker is not automatically wrong.
- Keep separate pools only when they provide a measured isolation benefit. Do not blindly collapse or add pools. Inspect cgroup CPU quota; `hardware_concurrency()` may not equal effective container quota.
- Treat queues as latency and memory budgets. Queue length measured only in task count does not bound bytes retained by closures. Account for payload size, queue age, deadline, cancellation and rejection behavior.
- Ensure HTTP/provider requests have connection/read timeouts, bounded retries, cancellation where possible, and circuit-breaker behavior. Keep slow external providers from monopolizing critical/auth/health capacity.
- Do not let queue saturation silently discard business-critical tasks. Distinguish best-effort metrics from durable payment/webhook/message work; durable jobs need persistence/idempotency.
- Verify callbacks, request ownership and lifetime, client disconnect behavior, race safety, shutdown/restart, and bounded concurrent work.

## GhassanStore hot areas
Check 15 pools in `backend/src/utils/WorkerPools.cc`; queue capacity and shutdown semantics in `AsyncWorker.cc`; `offloadCallback/offloadResponse`; Groq moderation calls in product/reel workflows; media upload quota and local writes; product listing caches; analytics history scans; and WebSocket cap/cleanup. Recalculate thread totals using actual environment values and observed container CPU quota, not `.env.example` alone.

## Evidence and benchmark
For every performance recommendation capture baseline and after metrics: p50/p95/p99, RPS, error/timeout/rejection rate, CPU, RSS, cgroup throttling, active threads, queue depth/age, DB pool waits, Redis latency, file descriptors and disk I/O. Identify exact workload and hardware. Don't claim “fastest in the world” or a users/RPS maximum without repeatable evidence.
