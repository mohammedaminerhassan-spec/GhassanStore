---
name: oracle-vm-loadtest-planner
description: Design safe, reproducible load/soak/failure tests for GhassanStore on a constrained Oracle Cloud VM without inventing capacity guarantees.
compatibility: opencode
---

# Oracle VM Load Test Planner

## Mandatory distinctions
Separate HTTP RPS, concurrent HTTP requests, active users and concurrent WebSocket connections. Do not infer one from another. A source-code cap of 8000 WebSockets per process is not an RPS benchmark; a 10K RPS goal requires measured workload and a real VM.

## Safe preparation
- Test only on an isolated staging copy the user owns/has authorized. Never launch destructive/high-volume load against production without explicit approval.
- Record VM shape, effective OCPU quota, RAM, OS/kernel, disk/network, app commit, compiler/config, DB/Redis location, network RTT, reverse proxy/tunnel, concurrency and payload mix.
- Use a separate load generator if the VM would otherwise saturate the generator.

## Workload plan
Test individual hot endpoints (cached listing, cache miss, details, search, authenticated reads/writes, analytics, upload), mixed traffic, burst/spike, 30–60 minute soak, provider/DB/Redis failures, queue saturation and graceful shutdown. Test 10K WebSockets separately with connection churn, heartbeat, fanout and reconnect storms.

## Required measurements
p50/p95/p99/max latency; throughput; status/error/timeout/429/503; CPU/RSS; cgroup CPU throttling, `memory.events`/OOM; queue depth/age/rejections; DB query latency/connections/waits; Redis memory/latency/evictions; disk/temp files; file descriptors; WebSocket count/fanout/disconnects.

## Scientific process
Warm up; repeat at least 2–3 times; change one factor at a time; keep test data/config constant; compare before/after on the same host. Define SLO per route before testing. A high RPS with high 503/429 is failure, not capacity. Report exact command, scenario, duration and limitations; never fabricate successful runs or promise 100% uptime.
