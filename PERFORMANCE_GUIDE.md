# GhassanStore Backend — دليل التحسين الشامل للأداء والأمان
# مُوجَّه لأي نموذج ذكاء اصطناعي (ChatGPT, Claude, etc) لإعادة بناء المشروع

## 1. الهدف المستهدف
- أسرع backend في العالم (أقل latency لكل request)
- أقل استهلاك RAM و CPU
- يتحمل أكبر عدد مستخدمين في الثانية الواحدة
- أقوى أمان ممكن
- كل HTTP request, WebSocket, FCM, Agora — فوراً بلا بطء

## 2. المكدس الحالي (الحالة الآن)

### المكتبات المستخدمة:
| المكتبة | الاستخدام | الحالة | التقييم |
|---------|----------|--------|---------|
| Drogon 1.9.x | Web framework (C++) | ✅ ممتاز | أسرع C++ framework — keep |
| jsoncpp | JSON parsing + serialization | ❌ **بطيء جداً** | **المشكلة #1** — يجب استبدالها |
| simdjson | JSON parsing (موجود لكن غير مستعمل بالكامل) | ⚠️ ناقص | **الحل** — يجب توسيعه |
| libcurl | HTTP client (Groq, Resend, PayPal, FCM) | ❌ **متزامن/ bloque** | **المشكلة #2** |
| hiredis + redis++ | Redis client | ⚠️ متزامن | **المشكلة #3** |
| OpenSSL 3.x | TLS + HMAC JWT | ✅ ممتاز | keep |
| PostgreSQL (libpq) | Database driver | ✅ جيد | keep |
| fmt | String formatting | ✅ ممتاز | keep |
| xxhash | Hashing للـ sharding | ✅ ممتاز | keep |
| mimalloc | Memory allocator | ✅ ممتاز | keep (مفعل أصلاً) |

## 3. المشاكل الحرجة + الحلول

### المشكلة #1: jsoncpp بطيء جداً (أكبر مشكلة في المشروع)
**الواقع:** jsoncpp يستهلك 5-10 أضعاف simdjson في parsing.
**التأثير:** كل request فيه JSON body يتأخر. مع 1000 req/s → إهدار 5-10 ثواني CPU في الثانية.

**الحل:**
- jsoncpp مُستعمل في 21 ملف (كل controller تقريباً)
- simdjson موجود في `FastJson.h` كـ `parseFast()` و `FastDoc`
- **يجب تحويل كل `Json::Reader` و `CharReaderBuilder` إلى `utils::parseFast()`**
- jsoncpp تبقى فقط للـ **serialization** (بناء JSON) — parsing كله simdjson

**كيفية التحويل:**
```cpp
// ❌ القديم (بطيء):
Json::Value j;
Json::CharReaderBuilder builder;
std::string errs;
std::istringstream ss(body);
Json::parseFromStream(builder, ss, &j, &errs);

// ✅ الجديد (أسرع 5-10x):
Json::Value j;
if (!utils::parseFast(body, j)) { /* error */ }

// ✅ أو للـ zero-copy:
utils::FastDoc doc;
if (!doc.load(body)) { /* error */ }
auto root = doc.root();
std::string_view name = root["name"].get_string().value();
```

**الملفات التي تحتاج تحويل (15+ موضع):**
- ChatWsController.cc:350,769,770
- ConversationController.cc:64
- PaymentController.cc:194
- ProductController.cc:554
- AuthService.cc:343,357,502,678,679,751,887,922,926

### المشكلة #2: libcurl متزامن (bloque)
**الواقع:** `curl_easy_perform()` يحجز thread كامل حتى يرجع الطلب.
**التأثير:** مع Groq timeout=20s → thread واحد محجوز 20 ثانية. مع 10 threads → 10 طلبات متزامنة فقط!

**الحل (3 خيارات بالترتيب):**
1. **الأفضل:** `curl_multi` + event loop (غير bloque أبداً)
2. **جيد:** thread pool مخصص للـ HTTP calls خارجية (عندك `aiPool`, `webhookPool` — استعملها)
3. **مقبول:** `std::async` مع timeout صارم

**ملاحظة:** `WorkerPools` موجودة بالفعل — تأكد أن كل `HttpClient::get/post` ينطلق من worker pool وليس من event loop.

### المشكلة #3: Redis متزامن (redis++ blocking)
**الواقع:** `redis++` (sewenew/redis-plus-plus) هو متزامن — كل `get/set/incr` يحجز thread.
**التأثير:** مع rate limiting و caching و pub/sub → عشرات blocking calls في الثانية.

**الحل:**
1. **الأفضل:** `async_redis++` (redis++ يدعم async من 1.3.x — `sw::redis::AsyncRedis`)
2. **موجود أصلاً:** `Cache.cc` فيها pool اتصالات (`pool_->conns->fetch()` مع wait_timeout) — تأكد أن `wait_timeout=500ms` و `socket_timeout=1000ms` كافيين
3. **للـ pub/sub:** `publish` ينطلق من worker pool (تم تطبيقه في ChatWsController)

### المشكلة #4: HTTP/2 غير مفعل
**الواقع:** `config.json.template` ليس فيه `enable_http2`.
**التأثير:** كل request = connection جديد. مع 1000 مستخدم → 1000 connections.

**الحل:**
```json
{
  "listeners": [{ 
    "address": "0.0.0.0", 
    "port": 8080, 
    "https": false,
    "http2": false
  }]
}
```
**ملاحظة:** HTTP/2 يحتاج TLS. عندك nginx كـ TLS terminator — ففعّل HTTP/2 في nginx:
```nginx
listen 443 ssl http2;
```
Drogon يتلقى HTTP/1.1 من nginx — هذا طبيعي. HTTP/2 بين العميل و nginx.

### المشكلة #5: PostgreSQL connection pool
**الواقع:** Drogon `PgBatchConnection` يستخدم pool اتصالات.
**يجب التأكد:**
- `dbClientNum` في config.json.template مضبوط لـ CPU cores
- كل query يستخدم prepared statements (فعل ✓)
- `SET LOCAL statement_timeout` مضبوط (فعل ✓)

## 4. تحسينات التكوين (config.json)

```json
{
  "listeners": [{ 
    "address": "0.0.0.0", 
    "port": 8080, 
    "https": false,
    "h1_max_pending_requests": 1000,
    "h2_max_sessions": 1000
  }],
  "app": {
    "number_of_threads": 0,
    "document_root": "./static",
    "enable_session": false,
    "client_max_body_size": "17M",
    "client_max_memory_body_size": "1M",
    "log": { 
      "log_path": "./logs", 
      "logfile_base_name": "ghassanstore", 
      "log_size_limit": 10000000, 
      "log_level": "WARN"
    },
    "db_clients": [{
      "name": "default",
      "is_fast": false,
      "timeout": 0,
      "auto_batch": true,
      "retry_num": 3,
      "hostname": "neon-host",
      "port": 5432,
      "dbname": "neondb",
      "user": "user",
      "password": "pass",
      "connection_number": 20
    }]
  }
}
```

**نقاط مهمة:**
- `"number_of_threads": 0` = auto-detect من CPU cores
- `"connection_number": 20` = 20 اتصال PostgreSQL (يكفي لـ 1000+ req/s)
- `"log_level": "WARN"` = أقل logging في production (أسرع)

## 5. تحسينات nginx

```nginx
# HTTP/2 support
listen 443 ssl http2;
http2_max_concurrent_streams 256;

# Connection reuse
keepalive 256;
keepalive_timeout 65s;
keepalive_requests 10000;

# Buffer tuning
client_body_buffer_size 128k;
proxy_buffers 32 16k;
proxy_busy_buffers_size 64k;

# Enable gzip for API responses
gzip on;
gzip_types application/json;
gzip_min_length 1000;
gzip_comp_level 5;
```

## 6. تحسينات Redis

```yaml
# docker-compose.yml - Redis tuning
command: >
  redis-server 
  --maxmemory 512mb 
  --maxmemory-policy allkeys-lru 
  --save "" 
  --hz 10 
  --tcp-keepalive 60 
  --requirepass ${REDIS_PASSWORD}
  --io-threads 4
  --io-threads-do-reads yes
```

## 7. تحسينات mimalloc (مفعل أصلاً)

```yaml
# docker-compose.yml
environment:
  MIMALLOC_ARENA_LIMIT: "16"
  MIMALLOC_LARGE_OS_PAGES: "1"
  MIMALLOC_PAGE_RESET: "1"
```

## 8. مقاييس الأداء المستهدفة

| المقياس | الهدف | كيف نتحقق |
|---------|-------|----------|
| Latency (P99) | < 10ms | nginx access log + Drogon metrics |
| Throughput | > 5000 req/s | ab/wrk benchmark |
| RAM usage | < 200MB | docker stats |
| CPU usage | < 30% @ 1000 req/s | docker stats |
| WebSocket connections | > 10000 | active connections count |
| PostgreSQL queries | < 1ms P99 | pg_stat_statements |

## 9. الترتيب الأولوي للتحسينات

1. **🔴 حرج:** تحويل كل jsoncpp parsing → simdjson (توفير 50-70% CPU)
2. **🔴 حرج:** تأكد أن كل external HTTP call ينطلق من worker pool (لا bloque event loop)
3. **🟡 مهم:** تفعيل HTTP/2 في nginx
4. **🟡 مهم:** Redis io-threads + async
5. **🟢 تحسين:** log_level=WARN في production
6. **🟢 تحسين:** PostgreSQL connection_number مضبوط

## 10. بنية المشروع (للمرجع)

```
backend/
├── CMakeLists.txt          # Build config (mimalloc, simdjson, redis++)
├── Dockerfile              # Multi-stage build (builder → runtime)
├── docker-compose.yml      # Services: backend, nginx, redis, ngrok
├── nginx.conf              # Reverse proxy + rate limiting + TLS
├── config.json.template    # Drogon config
├── src/
│   ├── main.cc             # Entry point, JWT init, WorkerPools init
│   ├── controllers/        # 17 controllers (HTTP + WS)
│   ├── services/           # Auth, Email, Fcm, Groq, Agora
│   └── utils/              # Cache, JwtUtil, FastJson, ClientIp, etc
├── database/
│   ├── schema.sql          # Full schema
│   └── migrations/         # 23 migrations
└── tools/                  # ngrok.exe, pg.ps1
```

## 11. ملاحظات أمنية (موجودة بالفعل)

- ✅ JWT: HS256, const-time compare, access-only tokens
- ✅ Rate limiting: Redis-first, per-IP + per-identifier
- ✅ SQL: Prepared statements everywhere, escapeLike for LIKE
- ✅ XFF: Last entry (anti-spoof) for rate limiting
- ✅ /metrics: Loopback + private range only
- ✅ WS: Ban check, membership check before message save
- ✅ PayPal webhook: Signature + cert + freshness + idempotency
- ✅ Agora: Active call required for token
- ✅ Media: X-Accel-Redirect with path sanitization

## 12. ما يجب تجنبه

- ❌ لا تستخدم jsoncpp للـ parsing (استعمل simdjson)
- ❌ لا تستدعي Redis مباشرة من event loop (استعمل worker pool)
- ❌ لا تستدعي HTTP خارجي من event loop (استعمل worker pool)
- ❌ لا تستخدم `std::async` بدون timeout
- ❌ لا تستخدم `curl_easy_perform` في request handler
- ❌ لا تفعّل HTTP/2 بدون TLS
- ❌ لا تضع `log_level=DEBUG` في production
