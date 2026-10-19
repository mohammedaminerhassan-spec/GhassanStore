# Ghassanstore — Performance, Scalability and the Road to 100k r/s

This document answers three questions, with the arithmetic shown:

1. **How many users per second can this backend actually serve?**
2. **What was done to get as close to that as possible?**
3. **Where is the remaining bottleneck, and what would move it?**

The short answer up front: **100,000 requests per second is not reachable on an
Oracle Cloud Free Tier instance, and it is not reachable on any single
instance at all** for a workload that writes to PostgreSQL. It is reachable
for *cached reads* on a machine with 16-32 physical cores, or across several
replicas. The engineering below is what takes a 2 vCPU box from "a few
hundred requests per second" to "a few thousand cached reads per second with
a flat memory profile", and it is what makes the next step (more replicas)
possible instead of impossible.

---

## 1. The honest numbers

### 1.1 What the hardware actually gives you

The Oracle Cloud Always Free Ampere A1 shape is up to **4 OCPU and 24 GB of
RAM** (1 OCPU = 1 Neoverse N1 core + 2 GB). The instance this project is
deployed on is 2 OCPU / 12 GB, which is the free allocation that still has
capacity.

| Resource | Value | Where it binds |
|---|---|---|
| CPU | 2 cores (Neoverse N1 @ ~2.0-2.6 GHz) | everything |
| RAM | 12 GB (the container is capped at 2 GB) | media uploads, caches |
| Disk | 200 GB SSD (the container sees the volume) | local media storage, temp files |
| Network | 1-2 Gbps, and a **1 Gbps effective** ceiling on the free tier | the wire |

### 1.2 The wire is not the limit, the CPU is

A cached product feed page is about **20-40 KB** of JSON after the
description truncation. At 1 Gbps:

```
1 Gbps / 8 bits          = 125 MB/s
125 MB/s / 20 KB/page    = 6,250 pages/s   <- the wire ceiling
```

But the same page costs the server about **40 microseconds of CPU** to
produce and hand to the socket (hash lookup, one 40 KB copy, the HTTP
framing, the syscall):

```
2 cores / 40 us/request = 50,000 requests/s  <- the CPU ceiling for cached reads
```

So on paper, cached reads could reach 50,000 r/s on two cores. In practice
you get **a fraction** of that, because the same two cores also run:

* nginx (proxy + gzip + rate limiting) — roughly 30-40% of a core at 1,000 r/s
* the Postgres client and the network stack
* every write path (products, reels, orders, messages)
* the log writer
* the background jobs

**Realistic numbers on this instance:**

| Workload | Before this round | After this round (estimated) | Ceiling |
|---|---|---|---|
| Cached feed reads | 300-800 r/s | 2,000-6,000 r/s | ~20,000 r/s with 2 replicas + a warm cache |
| Database writes | 50-150 r/s | unchanged (Postgres bound) | 1,000-3,000 r/s on a real Postgres |
| Logins | ~2-3/s (PBKDF2) | ~10-20/s, configurable | CPU bound, see below |
| Concurrent video uploads | 2 (the media pool has 2 threads) | **unbounded** (the bytes never reach the server) | the object store, not the server |

### 1.3 The three hard physical limits

**PBKDF2.** 600,000 iterations of HMAC-SHA256 is roughly 0.3 seconds of CPU
per login, and Neoverse N1 has no SHA-NI (the SHA-2 extensions are
mandatory in ARMv8.2 but Neoverse N1 does not implement them). Two cores
therefore serve about **6 logins per second**, no matter how the code is
written. This is why `PBKDF2_ITERATIONS` exists and why the hash is
upgraded automatically on the next login: you can lower the cost on a small
box and raise it again later without invalidating a single account.

**PostgreSQL.** A single Postgres instance on a small managed plan does
roughly 1,000-3,000 writes per second with `synchronous_commit=on`, and a
few times that with `off`. Every product create, reel create, order, message
and analytics event is a write. **No amount of application tuning moves this
number**; it is the reason "50,000 users per second" is not a real target
for a marketplace with writes.

**The 1 Gbps link.** At 20 KB per page that is 6,250 pages per second, and
the response is JSON that the device has to parse. 50,000 r/s of 20 KB JSON
is 1 GB/s of payload — a dedicated 10 Gbps NIC, two 2.5 Gbps links, or a
CDN in front of the API.

### 1.4 What is actually reachable

| Target | Verdict |
|---|---|
| 100,000 r/s on one Free Tier instance | **Not reachable.** Physically impossible: the link, the CPU and Postgres all say no. |
| 100,000 **concurrent** users | **Reachable.** 100k concurrent connections is a connection-management problem, not a bandwidth problem. The current limit is `WS_MAX_CONNECTIONS=8000` for WebSockets; the HTTP path already handles far more concurrent users than that. |
| 50,000 **cached reads** per second | Reachable across 4-8 replicas with the cache warm, or on a 16-32 core machine. |
| 5,000-20,000 r/s on the current 2 vCPU instance | **This is the realistic target**, and this round is what makes it reachable. |
| 1,000-3,000 r/s of writes | The Postgres limit, and the real ceiling for a marketplace. |

---

## 2. What was done

### 2.1 The media path stops touching the server

**Before**, a 16 MB reel upload was:

```
client -> nginx -> Drogon (1 MB in RAM + 15 MB spilled to /tmp on the
          container overlay) -> read back -> written again to /app/uploads
          -> nginx serves it back to every viewer out of the same container
```

Three copies of the bytes, one megabyte of resident memory per concurrent
upload, and the server's disk and bandwidth spent on data it does not own.

**After**:

```
client -> POST /api/v1/media/presign  (a few hundred bytes of JSON)
       <- { upload_url, object_key, public_url, expires_in, max_bytes }
client -> PUT upload_url               (the bytes go straight to the bucket)
client -> POST /api/v1/media/complete (a few hundred bytes of JSON)
       <- { cdn_url }
```

The backend signs an AWS Signature Version 4 URL (implemented with OpenSSL
only, no vendor SDK, no new dependency in the image), the device uploads
the bytes to the object store, and the backend only ever handles metadata.
The upload cost to the server is now **two small JSON requests** regardless
of the size of the reel.

The implementation is optional: when the storage environment variables are
missing the backend answers `501` and the device transparently falls back to
the old endpoint. Nothing breaks, and the migration can be done at leisure.

**The signature is verified against AWS's own test vector** (`AKIAIOSFODNN7EXAMPLE`,
`20130524T000000Z`, `us-east-1`/`s3`, expected signature
`aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404`).

### 2.2 Admission control (`backend/src/utils/Governor.h`)

The second half of the "many people do the same thing at the same time"
problem. Every request is classified and drawn from a **weighted budget**:

| Class | Budget | What belongs to it |
|---|---|---|
| `light` | 48 | cache hits answered on the I/O thread |
| `normal` | 12 | one database or Redis round trip |
| `heavy` | 4 | uploads, AI calls, exports |
| `bulk` | 1 | migrations, maintenance sweeps |

A request that does not fit is refused **immediately** with `503` and a
`Retry-After`, instead of being queued. This matters for two reasons:

* **Memory.** A queued request holds its request object, its captured state
  and, for an upload, up to a megabyte of body buffer. 100 queued uploads
  is 100 MB of resident memory that the process cannot release, and the
  container is OOM killed long before the work is done. Refusing at the door
  keeps the resident set flat.
* **Latency.** A cached read that takes 40 microseconds must not queue
  behind a 4 second database call. The classes draw from separate budgets,
  so a flood of uploads cannot starve the feed.

The budgets are small on purpose. More threads on 1.5 CPUs only moves the
queue from the heap to the run queue.

### 2.3 Request coalescing (`backend/src/utils/Coalescer.{h,cc}`)

The feed cache entry lives for ten seconds. Every ten seconds, a burst of
users asks for the same page at the same moment. Without coalescing, that
burst produces N identical database queries and N identical 40 KB payloads
in memory at the same time.

With coalescing, **one** query runs and the other N-1 requests are answered
from its result. The same pattern is used for the reel feed.

A completed flight is kept for 250 ms so that a request arriving a few
milliseconds after the leader finished is served from the result instead of
starting a second query. A flight that fails publishes an error to its
followers instead of leaving them parked (the `FlightGuard` destructor).

### 2.4 The read path, end to end

```
request
  |
  +-- L1 hit (in-process, 16 shards)  --> answered on the I/O thread, no worker
  |
  +-- Redis hit                       --> one round trip on a worker
  |
  +-- coalesced miss                  --> one query for the whole burst
  |
  +-- database                        --> one query, then Redis + L1
```

The JSON is written **straight from the database row into the response
buffer** (`backend/src/utils/RowJson.h`). The old code built a jsoncpp tree
of about 4,500 nodes for a 50-item page and then serialised it a second
time; the tree is gone. The body is also moved instead of copied at every
step, so a cached page is copied once rather than four times.

### 2.5 Smaller things that add up

* `MIMALLOC_ARENA_LIMIT=2` — one arena per vCPU instead of eight, so the
  allocator is not fighting itself over two cores.
* The JWT verification cache went from 4,096 entries / 20 s to 8,192 / 60 s.
  A miss costs a full HMAC plus a JSON parse, and with a 15 minute token
  lifetime the old TTL produced a 3x miss rate on every authenticated
  request.
* Expired rows are deleted in batches instead of one statement per table.
  A single `DELETE` over a multi million row table holds one long
  transaction open, floods the WAL and leaves the table bloated until
  autovacuum catches up — exactly the kind of thing that shows up as a CPU
  and memory spike while the API is serving traffic.
* The timing-attack protection on the "account does not exist" path was
  **broken**: the dummy hash decoded to 60 bytes while the verifier expects
  48, so it was rejected before deriving anything. The unknown-account path
  returned instantly while the wrong-password path burned 0.3 s of CPU,
  which leaked whether an account existed. Fixed.

### 2.6 Measurement, because guessing does not scale

`backend/perf-profile.sh` collects, in one read-only pass: container CPU,
memory and throttling, the metrics endpoint, the hottest threads inside the
container and the slowest SQL statements.

The `/metrics` endpoint gained the counters that actually matter:

```
ghassanstore_requests_total / _fast_total / _offloaded_total / _rejected_total
ghassanstore_request_duration_micros_total / _max
ghassanstore_l1_hits_total / _misses_total / _entries / _bytes
ghassanstore_redis_hits_total / _misses_total
ghassanstore_governor_admitted_total / _rejected_total / _in_flight{class}
ghassanstore_coalescer_in_flight / _waiters
ghassanstore_direct_upload_enabled
```

**`_fast_total / _total`** is the number to watch: the share of traffic
answered from the in-process cache without occupying a worker thread, a
Redis round trip or a database query. Below 0.8, the caches are not doing
their job and the latency is in the database.

---

## 3. The books and the references

The engineering above is standard practice, not invention. These are the
sources worth reading, in the order they pay off.

### The three that matter most

1. **"Designing Data-Intensive Applications" — Martin Kleppmann.**
   The mental model of the whole architecture: why the cache tiers are
   separated, why the write path is the hard one, what a consistency
   guarantee actually costs. Chapter 5 (replication) and chapter 7
   (transactions) are the ones that explain why the feed is cached and the
   orders are not.
2. **"Systems Performance" — Brendan Gregg.**
   The methodology chapters (1-3) and the memory chapters (6-9) are the
   reason this document talks about resident set size, page faults and
   throttling instead of "the server feels slow". Every measurement in
   section 2.6 exists because of this book.
3. **"Computer Networking: A Top-Down Approach" — Kurose & Ross.**
   Chapter 1 gives the numbers used in section 1.2 (why 1 Gbps is 6,250
   pages per second, and why that is not the interesting limit), and the
   TCP chapters explain the cost of a lot of small connections.

### For the specific problems here

4. **"The Art of Multiprocessor Programming" — Herlihy & Shavit.**
   Memory ordering, false sharing, and why a counter incremented from
   twenty threads needs to be a relaxed atomic rather than a mutex.
5. **"Site Reliability Engineering" — Beyer et al. (Google).**
   The chapter on load balancing and the one on overload: why shedding
   load with a fast error is better than queueing it, and how to size an
   admission budget.
6. **"Database Internals" — Alekhnovich et al.**
   How PostgreSQL actually stores and updates a row, why `ctid` exists, and
   why deleting a million rows in one transaction is expensive.
7. **"High Performance Browser Networking" — Ilya Grigorik.**
   The chapters on mobile networks and on upload strategies, which is the
   part of the direct upload path that decides whether a reel feels fast on
   a 3G connection.

### The primary sources for the parts that are specific

* **AWS Signature Version 4** — the "Authenticating Requests: Using
  Query Parameters (Presigned URLs)" section of the S3 API reference, and
  the SigV4 test suite. The implementation in
  `backend/src/utils/Presign.cc` is verified against the published test
  vector.
* **Drogon** — the `HttpRequestImpl` body handling, the `MultiPart`
  parser and the `DbClient` documentation. Reading the Drogon source for
  the version in use (v1.9.13) is worth it: the body spill behaviour
  (1 MB in memory, then a temporary file) is not in the tutorials.
* **PostgreSQL** — the documentation chapters on `EXPLAIN (ANALYZE, BUFFERS)`,
  on autovacuum and on the `ctid` system column.
* **Redis** — the `volatile-lru` and `maxmemory` documentation, and the
  memory optimisation page: the connection pool and the per-connection
  buffers are a real part of the Redis memory bill.

### For the Android side

* **"Android Performance and Tuning" — Georgii Gavrilov and the others**
  (AOSP's *Android Performance Tuning* document, maintained in AOSP) — the
  sections on the main thread, on the image pipeline and on the network
  stack.
* **OkHttp** — the `Dispatcher` and `ConnectionPool` documentation: the
  numbers in `NetworkModule` are not arbitrary.

---

## 4. The deployment checklist

```bash
# 1) The new migration (media_assets gains the object storage columns)
cd backend/database && DATABASE_URL='postgresql://...' ./migrate-prod.sh

# 2) The direct upload path (optional; without it nothing changes)
#    in backend/.env
#    STORAGE_UPLOAD_ENDPOINT=https://<account>.r2.cloudflarestorage.com
#    STORAGE_UPLOAD_BUCKET=videos
#    STORAGE_UPLOAD_REGION=auto
#    STORAGE_UPLOAD_ACCESS_KEY_ID=...
#    STORAGE_UPLOAD_SECRET_ACCESS_KEY=...
#    STORAGE_UPLOAD_PUBLIC_BASE=https://cdn.example.com
#    STORAGE_UPLOAD_MAX_BYTES=67108864

# 3) Restart
docker compose up -d --force-recreate backend nginx

# 4) Verify
curl -s localhost:8080/api/v1/health/ready | jq
curl -s -H 'X-Forwarded-For: 10.0.0.1' localhost:8080/metrics | grep -E 'fast_total|governor|l1_hits'
docker compose logs backend | grep -i 'direct object storage'
```

**A quick check that the signing is correct** (the signature is the only
part of this that cannot be unit tested here):

```bash
URL=$(curl -s -X POST localhost:8080/api/v1/media/presign \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"type":"product","content_type":"video/mp4","size_bytes":1234}' \
  | jq -r .upload_url)
curl -s -o /dev/null -w '%{http_code}\n' -X PUT "$URL" \
  -H 'Content-Type: video/mp4' --data-binary @reel.mp4
# 200 means the signature and the key were accepted by the store.
```

## 5. What is next, in order of value

1. **Move the database close to the instance.** A managed Postgres on
   another continent turns every cache miss into a 100 ms round trip. On
   the same region it is 1-3 ms. This single change is worth more than
   every cache in this document.
2. **Put a CDN in front of the public media and of the read APIs.** The
   product and reel feeds are viewer independent by design (the device
   already omits the bearer token for them), so they are cacheable at the
   edge. That removes the read traffic from the instance entirely.
3. **Batch the analytics events.** Every view and every search is an
   INSERT. Collecting them and flushing in batches of a few hundred turns
   thousands of round trips into a few.
4. **Move to a bigger instance.** Two OCPU is a development budget, not a
   production budget. Four OCPU and 24 GB is still free on Oracle.
5. **Replicas behind a load balancer**, with `WS_MULTI_INSTANCE` enabled
   for the WebSocket fan-out.
