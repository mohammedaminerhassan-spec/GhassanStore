---
name: redis-memory-queue-auditor
description: Audit Redis use, cache correctness, queue memory budgets and Docker cgroup limits for GhassanStore on a small VM.
compatibility: opencode
---

# Redis, Cache, and Queue Resource Auditor

## Redis
- Compare configured `maxmemory` with effective cgroup/container limit and observed RSS, not only YAML.
- Account for allocator overhead, client output buffers, fragmentation, replication/persistence if enabled, and kernel limits.
- Inspect TTL distribution and key families before changing eviction policy. `volatile-lru` can evict only expiring keys; do not switch to `allkeys-lru` blindly if non-cache/rate-limit/coordination state shares the instance.
- Separate correctness/security state from disposable cache if eviction requirements differ.
- Verify connection pool waits, error handling, cache stampede protection, cache-key user isolation and invalidation on writes/moderation state changes.
- Health checks should verify a real command (e.g. bounded PING), but avoid blocking the event loop or pinging synchronously on every request.

## Queue memory/latency
- A maximum number of tasks is not a maximum byte budget. Inspect lambda captures, request-body objects, JSON blobs, uploaded files and shared references.
- Measure queue depth, oldest task age, queue wait time, active workers, rejects, execution duration and retries. Use deadline-aware rejection/backpressure instead of unbounded growth.
- Queue capacity should match downstream service throughput and task deadlines; bigger queues can increase tail latency and OOM risk.
- Treat uploads and AI tasks as heavy work; preserve worker capacity for auth, health and other critical requests.

## GhassanStore initial findings to verify
`docker-compose.yml` configures Redis `maxmemory 768mb` but declares a 600M limit under `deploy.resources`; that limit might be ignored by a Compose implementation. Worker pools have 15 categories and item-count queue caps; inspect actual `.env`, effective CPU quota and captured payloads before recommending new numbers.

## Acceptance
Under burst and soak tests, Redis RSS remains within the enforced limit with margin; OOM/eviction behavior is documented; no cross-user cache leakage; queue depth returns to baseline after a burst and rejects expired work explicitly.
