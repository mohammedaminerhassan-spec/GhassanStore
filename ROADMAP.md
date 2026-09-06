# GhassanStore v1 — ROADMAP: bach twalli architecture bhal charikat lkbar

> Dar had l-file f root bach ay wahed y3ref fin waslin w fin ghadin.
> Tjm3at mn 4 audits متوازية: Backend C++ / Android / Infra / Reels.
> L-gharad: app khdama, stable, bla crash, b performance 9wiya, w jahza l scale.
>
> **UPDATE 2026-09-06 — P0 FIXES DONE (verified):**
> - Backend: escapeConnArg + statement_timeout, CRLF strip, g_jwt null-check,
>   /metrics 127.0.0.1, moderation fail-closed, Google/FB anti-merge,
>   cachedAt fix, Order transactions (commit on destruct, rollback explicit),
>   COALESCE null-guards, getLoop null-check, g_db guards, offset clamp,
>   X-Real-IP private-only, PayPal 503 + orderId regex, cache envelope,
>   threads clamp 1..32, JWT 8K guard, PBKDF2 600k + clamp.
> - Infra: nginx WS regex explicit (`api/v1/ws($|/)`), cloudflared pinned
>   `2025.1.1`, .dockerignore kaml, runtime libs only, FCM retry 3x backoff,
>   Redis available_ atomic + fails counter, WS multi-device set + heartbeat 30s,
>   entrypoint dead-code removed. `docker compose config` = OK.
> - Android: publish queue (Room PENDING → uploadToCdn type=product →
>   createReelOnServer), CountingRequestBody real progress, 0.8f removed,
>   `!!` = 0 (grep), decode guard, Agora DisposableEffect(manager),
>   blank-user guard, READ_MEDIA permissions, FCM token persist+retry,
>   FFmpeg maxrate/bufsize/yuv420p/g60, ProGuard keeps, abiFilters arm64+v7a.
>
> **UPDATE 2026-09-06 — P1 FIXES DONE (no commit, verified):**
> - Backend: Google/FB → aiPool + PayPal OAuth 8h cache + FCM condvar
>   single-flight, Cache shared_ptr zero-copy + del on delete + period
>   normalize, escapeLike + ESCAPE, following LIMIT 5000 + is_read bool,
>   checkEmail JWT-only, FCM SA immutable, calls 10/min, cancel trx +
>   webhook ±300s, AI keyset cursor + X-Next-Cursor, conversations JOIN+GROUB BY,
>   AsyncWorker atomic + dead code removed.
> - Android: cursor loop maxPages 5 (bg 50) + prefs cursor, reportReelView
>   3s + 24h guard, Media3 1.4.1 + 200MB cache + ExoPlayerManager pool 3 +
>   prefetch ±1, rememberSaveable + SavedStateHandle + WorkInfo flow,
>   Coil crossfade/size/placeholder, moderation JSON @Body, OfflineBanner
>   4 screens + requireOnline, nav_stats + ic_statistik 24x24 + a11y,
>   reels PENDING flush + CONNECTED + backoff. `:app:compileDebugKotlin` SUCCESS.
> - Infra: gzip_vary/level4/proxied, 16M policy comment + X-Request-ID,
>   threads override doc, localhost boundary, OPTIONS 204 scoped,
>   nosniff/DENY backend, tmp sweeper 24h, ready Redis probe + SELECT 1 doc,
>   metrics media/webhook gauges, RequestOffload reactor loop + weak_ptr,
>   Globals centralised, RAND_bytes salt, JWT iat +60s guard,
>   comments_count + getOne L1+L2. `docker compose config` = OK.
> - Git: HEAD b7fa83b unchanged — bla commit bhal tlabti.
>
> **UPDATE 2026-09-06 — AUTH UNIFIÉ + DEDUP + BUILD FIX (verified):**
> - Dedup: `android/` hya l-ha9i9iya (`:app` → `android/` f settings),
>   `app/` l-wahmiya mhyda mn filesystem (D unstaged). Tab9a ghir stage/commit.
> - FB natif mhyed: SDK dep + FacebookAuth.kt + manifest + secrets deleted;
>   login daba Firebase `OAuthProvider("facebook.com")` → ID token → backend
>   `firebase-login` (fallback legacy). `facebookLink` ta3 products ba9i (social link).
> - Login unified: khana whda email-aw-phone (06→+212 server+client),
>   forgotMode kaykhbi social + sahm lfo9 kayrje3, OTP 6-boxes + 60s resend,
>   phone → Firebase SMS l nafs numero, email → Gmail code, new-password +
>   isti3ada 9bel Home. google-services ghassanstore-1c431 OK.
> - Backend: identifier unify + normalize + per-id limiter, reset RAND_bytes
>   sha256 10min 5 attempts, PBKDF2 600k, trx FOR UPDATE. Models: comments_count,
>   getOne L1+L2, cursor headers OK.
> - Android compile: `:app:compileDebugKotlin` SUCCESS (ktx→FirebaseAuth,
>   AppRadius/Spacing imports fixed). Docker: compose config OK, images
>   backend/nginx:1.27/redis:7.2/cloudflared:2025.1.1, bla pgdata f default
>   (local-db profile only). `docker compose build backend` BLOCKED: Docker
>   Desktop paused — unpause mn Whale menu w 3awd build. P2 design: tokens,
>   48dp, RTL, a11y done.
>
> **UPDATE 2026-09-06 — DOCKER GREEN + E2E + RELEASE APK (verified live):**
> - Docker: wsl --shutdown sal7at DNS; images backend-backend/nginx:1.27/
>   redis:7.2/cloudflared:2025.1.1 KOLHOM running, backend Healthy, bla volumes
>   (binds ghir uploads/logs; pgdata ghir local-db profile; Neon ha9i9iya).
> - Bugs l9inahom live: (1) OrderController stray `try{` → build error → fixed.
>   (2) Neon pooler REJECTS startup options statement_timeout → kol execSqlSync
>   hang → 504 → haydnaha l pooled (SET LOCAL TODO). (3) Neon na9ssa
>   reels.comments_count → /reels 500 → ALTER TABLE applied. (4) refresh b JSON
>   array → 500 → guard isString → 401. (5) dossier rename android→app t7al:
>   rje3nah l android/ (content kamal + fixes), build green.
> - E2E (public ngrok + local): register/login/phone-login OK, /me OK,
>   Google/FB fake → 401 fail-closed, merchants/products OK, reels [] OK,
>   call initiate → channel → Agora token 200, conv create → send → list OK,
>   WS chat `connected` (nginx upgrade + Bearer), refresh rotation OK,
>   test users + product deleted (Neon n9iya, cascade OK).
> - Tunnel: ngrok reserved domain → localhost:8088 (nginx edge) KHADAM;
>   Cloudflare quick-tunnel backup actif. Ngrok agent kaymout m3a network flaps
>   → restart command documented (taskkill + start minimized).
> - APK: `android/build/outputs/apk/release/app-release.apk` 173.6MB UNIVERSAL
>   (arm64 43 .so + armeabi 34 .so), signed (apksigner OK), BASE_URL=ngrok,
>   minify+shrink ON. Siftha f WhatsApp ka-document w testiw bjouj: register,
>   reels, chat WS, voice call (Agora incoming + FCM full-screen).
>
> **NOTE 2026-09-06 — Reels moderation modal timing (FIX LATER, user request):**
> - Daba: modal "تم رفض المحتوى / moderation service unavailable" schm appears
>   3nd dukhul ReelEditor (9bel publish). المطلوب: maybanch mn lwel;
>   ghir mli user ybrek نشر + progress line ymchi, ila Gemini rejecta wla
>   reel maxi commercial → dik sa3a yban b design zwin.
> - Demo merchants khdamin: demo.marchand@gmail.com / souk.alaoui@gmail.com
>   (pass Demo12345!) — visible f merchant screen. Redis: hits 0/miss 61
>   (cold, evict 0) OK; nginx static 403 listing (correct), phone 200s OK.

---

## 1. Architecture daba (ach kayn)

```
Android (Kotlin + Compose + ffmpeg-kit 6.0.3 + Agora RTC + FCM)
   |  https://uniformed-porous-idly.ngrok-free.dev/ (debug)
   |  https://api.ghassanstore.ma/ (release)
   v
Cloudflare tunnel / ngrok edge (TLS)
   v
nginx:1.27 (rate-limit + gzip + /uploads static + WS upgrade)
   v
backend C++20 + Drogon v1.9.13 (4 pools: CPU/CRITICAL/NOTIF/AI + L1 LRU + Redis L2)
   v
Neon Postgres (DATABASE_URL + sslmode=require) + Redis 7.2 (auth + 512MB LRU)
   + Agora (token HMAC) + FCM (OAuth2) + Gemini/Groq (AI) + PayPal (orders)
```

**Baseline meziana:** versions pinned, non-root user, healthchecks, memory limits,
keyset pagination f reels, likes atomiques, JWT fail-closed f prod, Coil/FCM channels clean.

---

## 2. P0 — khashom ytsaybo daba (crash / security / data-loss)

### Backend C++
- [ ] `main.cc:119` — DATABASE_URL password bla quoting: dir `escapeConnArg()` (`'...'` + `\'`/`\\`).
- [ ] `main.cc:180` — `X-Correlation-ID` reflected bla CRLF strip: reject `\r\n` w generi UUID.
- [ ] `config.json` — `document_root:"./"` katexposi `src/*.cc` + `.env`: dirha `""` w bind backend `127.0.0.1`, TLS ghir f nginx/edge.
- [ ] `MediaController.cc:71` — zid `if(!g_jwt) 503` (ga3 controllers dayrinha illa hada).
- [ ] `MediaController.cc:152,185` — filename reject zid `\r\n:` + `len>128`.
- [ ] `MetricsController.cc:34` — `/metrics` bla auth + `0.0.0.0`: zid `peerIp==127.0.0.1` wla bearer, nginx deja `allow 127.0.0.1; deny all`.
- [ ] `ModerationController.cc:131` — `is_safe=true` hardcoded: rj3ha `false` (fail-closed) wla heyed route.
- [ ] `AuthService.cc:197,332` — Google/FB merge `ON CONFLICT(email)` kaylinki compte attacker l victim: **matmergech**; `409 account_exists_login_with_password`.
- [ ] `AuthService.cc:614` — `cachedAt` b microseconds vs seconds: dir `cachedAt=now` (Google certs stale forever daba).
- [ ] `OrderController.cc:82,176` — `SELECT FOR UPDATE` bla transaction = oversell + double-confirm: khdem `newTransaction()` + `commit()` + `rollback()` f catch.
- [ ] `ConversationController.cc:84,123` + `ChatWsController.cc:208,245,439` — `.as<string>()` 3la nullable + `getLoop()` bla null-check: dir `COALESCE` f SQL + `if(loop) queueInLoop else send()`.
- [ ] `PaymentController.cc:144` — `!g_db` kayskip INSERT w kayrje3 `order_id`: rje3 `503` (matkhelich flous bla ledger).
- [ ] `PaymentController.cc:185` — `orderId` bla validation f URL: regex `^[A-Za-z0-9-_]{1,64}$`.
- [ ] `AuthController.cc:52` — `X-Real-IP` trusted wa5a direct connect: trustiha ghir ila `peerIp==nginxIp` (wla bind `127.0.0.1`).
- [ ] `SocialController.cc:531` — `offset=(page-1)*limit` overflow: `long long` + `clamp(page,1,10000)`.
- [ ] `WorkerPools.cc:25` — `CPU_THREADS` bla ceiling: `clamp(stoi,1,32)`.
- [ ] `PasswordService` — wehed `hashPbkdf2(600k)` + clamp iterations `10k..2M` (evil DB `iterations=1e9` = CPU DoS).
- [ ] `ChatWsController.cc:106` — single-slot `conns[userId]`: rje3ha `map<user, set<conn>>` (multi-device).
- [ ] Neon `statement_timeout`: zidha f `connInfo` (`main.cc`) hit local-db safi li 3ndha `-c statement_timeout=30000`.
- [ ] Transactions bla `commit()`: `ChatWsController:368`, `Conversation:176,246`, `Auth:508` — commit sarih + rollback f catch.

### Infra / Docker / Nginx / WS / FCM
- [ ] `docker-compose.yml:163` — `cloudflared:latest`: pinni version (`2026.1.1` + renovate).
- [ ] `.dockerignore` — zid `uploads/ logs/ *.log tunnel*.log cloudflared.exe *.cmd *.bat database/backup-*.sql config.json`.
- [ ] `nginx.conf:118` — WS regex nasy `api/v1/ws/analytics`: zidha, sinon katih f `/api/` b `buffering on` w katmout.
- [ ] WS: server ping 30s + close after N misses + Redis pub/sub (daba in-process map = >1 replica katkhser messages).
- [ ] FCM: retry bounded (3x, backoff 1s/2s/4s + jitter ghir 3la 429/5xx) + prune `UNREGISTERED` tokens + batch/multicast l fan-out.
- [ ] `RedisCache::available_` stale: weli `false` on consecutive failures wla probe f healthcheck.

### Android (crash 3nd install = mamnou3)
- [ ] Vérifier `MediaPlayer.release()` f `ExploreScreen ReelFullScreenItem` (pager) — fling fast = leak natif.
- [ ] Heyed ga3 `!!`: `Explore:210`, `ReelEditor:366`, `QrScanner:657+`, `Chat:527`, `ShopRepository:177,210,225`, `VoiceRecorder:43,59`, `SyncBroadcastReceiver:101` → `?.let` + early return.
- [ ] `AppNavigation:547` — `URLDecoder.decode(email)` bla try/catch: zid guard bhal Chat/Voice routes.
- [ ] Agora leak: `DisposableEffect(Unit)` kayshed `null` — khdem `rememberUpdatedState` wla `DisposableEffect(manager)`.
- [ ] `createCall("")` guard: `if(userId.isBlank()){ toast; onEndCall(); return }`.
- [ ] ProGuard: zid `-keep io.agora.rtc2.** coil3.** facebook.** firebase.**` + testi `assembleRelease` 9bel Play.
- [ ] Runtime permissions `READ_MEDIA_IMAGES/VIDEO/AUDIO` (API33+) f `ReelEditor/AddProduct/Chat attach` — daba ghir manifest.
- [ ] FCM token: persist f `SecureStorage` + retry f `SyncWorker` (offline 3nd login = token daya3).
- [ ] Offline banners ghir Home/Explore — zid `OfflineBanner()` f Messages/Orders/Dashboard/Chat + `requireOnline()` 9bel send/publish.

### Reels P0 (aktar zone 7assasa 3ndek)
- [ ] **Editor publish local-only** (`ReelEditorScreen:295-332,642-677`): kaydir `insertReel(Room)` + toast success bla `uploadMedia()`/`createReelOnServer`. Khass: Editor → Room PENDING → Worker → `uploadToCdn(type=product)` → `createReelOnServer(same id)` → SYNCED.
- [ ] **Reel 403**: upload bla `?type=product` kaymchi `private/` w `downloadPrivate` kaytlb ACL ta3 messages → playback 403. Fix: sifet `type=product` l reels wla zid reel-visibility ACL.
- [ ] **Progress mkdob** (`0.8f` hardcoded `ReelEditor:716`): khdem counting `RequestBody` + `WorkManager.setProgress()` + constraints `CONNECTED` + backoff exponentiel. UI t-observi `getWorkInfoByIdLiveData` (survive rotation/process death).

---

## 3. P1 — performance + algorithm a9wa

- [ ] HttpClient sync 15s 3la `cpuPool(4)`/`notifPool(2)` kaystarviw login/notifs: Google/FB/Gemini/Groq → `aiPool`, PayPal → `webhookPool` + cache OAuth token 8h, FCM single-flight b `condition_variable` machi `sleep 100ms×200`.
- [ ] Cache: `shared_ptr<const string>` (bla copies 256KB), versioned keys + `del(product:id)` on delete, normalize `period→{day,week,month,year}`, `getOne` zid Redis.
- [ ] Feed ranking daba `0.6*likes/1000+0.4*fresh` (farmable): doz l `score/(ageh+2)^1.5` + Bayesian + affinity.
- [ ] Search `ILIKE %q%`: zid `pg_trgm + tsvector arabic` (أ/إ/آ، ة/ه normalization) wla Meilisearch; index `gin(title,description) WHERE is_deleted=false`.
- [ ] Recommendations `ORDER BY likes` safi: implicit ALS wla content embeddings.
- [ ] `resetPassword`: verify code 3la `criticalPool` **9bel** PBKDF2 (daba attacker kay7re9 cpuPool b random codes).
- [ ] `checkEmail` enumeration: auth wla CAPTCHA.
- [ ] Calls `initiate` bla rate-limit: `10/min` per caller.
- [ ] Webhook PayPal: check `transmission_time` (±300s) ضد replay + `cancel` f transaction.
- [ ] Feed client: cursor loop (`X-Next-Cursor`/`X-Has-More`) + Paging3 `RemoteMediator` (daba `page=1,limit=200` w server kay-ignori `page`).
- [ ] `views_count` mayta (write-only): zid `POST /reels/{id}/view` debounced (1/user/day, `UPDATE views+1`).
- [ ] Player: hajer l Media3 ExoPlayer (cache 200MB LRU + prefetch ±1) machi `MediaPlayer+TextureView`.
- [ ] APK size: `ffmpegkit-min` + `abiFilters [arm64-v8a, armeabi-v7a]` + AAB splits (daba universal +100MB `.so`).
- [ ] FFmpeg pre-flight: reject `>180s` wla `>1GB` + check `usableSpace > 2×source` + dialog.
- [ ] Rotation: `rememberSaveable`/`SavedStateHandle` l title/desc/uri + WorkManager observation.

## 4. P2 — design / a11y / hardening

- [ ] Colors: heyed hardcodes (`Explore:84-101`, `Login:61-65`, `Dashboard:195-196`, `AiChat:514+`) → `LocalAppColors` + `Brand`.
- [ ] `contentDescription=null` f 100+ IconButton (TalkBack): zid strings (bda b `AppNavigation:898`).
- [ ] `ic_statistik.xml` viewport `100×60` vs `24dp`: redraw `24×24` wla `40×24`.
- [ ] `nav_stats` label hardcoded عربية f `AppNavigation:736`: zid key `Localization`.
- [ ] Design tokens `AppSpacing/AppRadius` kaynin walakin 80% raw `.dp/.sp`: lint + replace + min touch 48dp.
- [ ] Coil `AsyncImage(fillMaxSize)` bla placeholder/size: zid `.size()` + placeholder + crossfade.
- [ ] `moderation/check` query-vs-body contract: confirmé wach server kay9ra query wla JSON.
- [ ] Server tmp sweeper + `comments_count` column + `getOne` Redis + `period` normalize.
- [ ] `document_root`, HSTS, `gzip_vary`, `OPTIONS→204` masking 404, `localhost.evil.com` prefix match — hardening nginx/Drogon headers.

---

## 5. Reels FFmpeg spec (bhal Facebook)

```bash
-y -i "$IN" \
 -c:v libx264 -preset veryfast -crf 24 \
 -maxrate 2000k -bufsize 4000k \
 -vf "scale=-2:720,format=yuv420p" \
 -r 30 -g 60 -keyint_min 30 \
 -c:a aac -b:a 128k -ac 2 -ar 44100 \
 -movflags +faststart -profile:v high -level 4.0 \
 "$OUT.mp4"
-y -ss 1 -i "$OUT.mp4" -vframes 1 -q:v 2 "$THUMB.jpg"
```

- `crf24 + maxrate 2M` ≈ 12–16MB/min → ≤60s reel dima ta7t 16M limit. `crf26` ila bghiti 90s.
- `yuv420p` = bla green/pink f decoders 9dam. `faststart` = streaming progressive mn nginx. `-g 60` = seek 2s.
- Passthrough: ila source deja ≤720p30 → skip re-encode (instant).
- Flow: Picker → FFmpeg 720p → Room PENDING → WorkManager (CONNECTED + backoff) → `/media/upload?type=product` → `/reels` → nginx immutable 30d → Redis feed 10s.

---

## 6. Adawat / maktabat / frameworks li nzido (bach twalli bhal kbar)

### Backend C++ (ib9a khfif, pointer-safe)
| Haja | 3lach | Option |
|---|---|---|
| Sanitizers CI | l9et leaks/UB 9bel prod | `ASAN+UBSAN` deja f CMake — zidha f GitHub Actions |
| mimalloc | ila benchmark atbatha | `USE_MIMALLOC=ON` deja option — benchmark w decision |
| libcurl multi | sync 15s kaykhn9 pools | async curl wla `drogon::HttpClient` |
| pg connection check | leak detection | `SELECT count(*) FROM pg_stat_activity` f `/ready` |
| OTEL tracing | correlation end-to-end | opentelemetry-cpp + `X-Correlation-ID` deja kayn |
| Trigram + FTS | search arabic | `pg_trgm` + `tsvector` (bla service jdid) |

### Android (stability + UX)
| Haja | 3lach | Option |
|---|---|---|
| Media3 ExoPlayer | pager jank + leaks | `androidx.media3:media3-exoplayer,exoplayer-hls,cache` |
| Media3 Transformer | badil FFmpeg ila fork mat | `media3-transformer` (poids sghir, API21+) |
| Paging3 RemoteMediator | feed infinite | `androidx.paging:paging-runtime` + cursor loop |
| WorkManager progress | upload 0→100% + offline queue | deja dependency? sinon `work-runtime-ktx` + `setProgress` |
| Room queue | PENDING/SYNCED reels | `ReelUploadEntity` + `flushOfflineQueue` l reels |
| DataStore + Tink | token storage | badal plain prefs → `EncryptedSharedPreferences`/`DataStore` |
| Coil3 + OkHttp cache | OOM images | deja — zid `.size()` + placeholder |
| Crashlytics NDK | l9et crash 3nd install | deja `firebase.crashlytics.ndk` — vérifi mapping upload |
| Baseline Profiles + R8 | startup + size | `baselineprofile` plugin + full `assembleRelease` test |
| Screenshot tests | design regression | Paparazzi / Roborazzi l colors/spacing |

### Infra / DevOps (bhal kbar)
| Haja | 3lach |
|---|---|
| Pin kolchi + Renovate | `cloudflared:latest` daba drift — pin + auto-PR |
| Trivy scan f CI | CVE scan l images + ffmpeg `.so` |
| Prometheus + Grafana | `/metrics` deja kayn — scrape + dashboards (p95, pool queue, Redis hit%) |
| Loki + Promtail | logs JSON mn Drogon + nginx f blasa whda |
| pgBackRest / Neon PITR | backup + restore test kol chher |
| Staging env | `docker compose --profile local-db` + seeded data 9bel prod |
| k6 / wrk | load test: 50r/s api, login 5r/s, upload 16M concurrent |
| Cloudflare R2 / S3 | ila multi-node: `/uploads` → object storage + CDN (daba disk local safi single-box) |
| HLS (`ffmpeg -hls`) | ila reels twalo: 720p segments + ExoPlayer adaptive |

### AI / Features (tzid 9owa)
- Meilisearch/Typesense l search + typo + arabic.
- Moderation pipeline async (Gemini vision 3la thumb + NSFW score) deja badi — kemlha + queue.
- Recommendations embeddings (product2vec mn orders/likes) + `feed/ranked` v2.
- SalesCoach streaming (SSE/WS) machi poll.
- Push smart batching (digest notifs) bach matspamich FCM quota.
- PayPal webhooks verify + idempotency key deja — zid plans endpoint l app (`GET payments/plans` n9ssa f Retrofit).

### Security checklist (ma tnsach)
- [ ] `openssl rand -hex 32` l JWT + REDIS_PASSWORD + POSTGRES_PASSWORD (prod).
- [ ] `GOOGLE_CLIENT_ID` + `FACEBOOK_APP_ID/SECRET` set (sinon fail-closed).
- [ ] CORS allowlist ghir domains dyalek, `X-Frame DENY`, `nosniff`, CSP deja.
- [ ] Rate-limit test (k6) + `X-Real-IP` trust ghir mn nginx.
- [ ] Secrets jamais f APK: `secrets.properties` + BuildConfig, backend-only verify.
- [ ] Backup restore drill + `02_hardening.sql..06_cleanup.sql` vérifiés 3la Neon copy.

---

## 7. Docker verification (dirha daba)

```bash
cd backend
docker compose build --no-cache
docker compose --profile local-db up -d        # wla bla profile ila Neon
docker compose ps                              # backend healthy, redis healthy, nginx healthy
curl -f http://127.0.0.1:8088/api/v1/health/live
curl -f http://127.0.0.1:8088/api/v1/health/ready
docker stats --no-stream                        # db≤1G backend≤1G redis≤600M nginx≤128M
docker logs ghassanstore_backend --tail 100     # bla "Log path does not exist" / CrashLoop
```

Ila chi wahed `Exit 1`: chouf `/app/logs`, `JWT_SECRET`, `DATABASE_URL`, `REDIS_PASSWORD`.

---

## 8. Ordre d'exécution (proposé)

1. **Semaine P0 backend+infra** (10 items lwelin §2) → rebuild docker → health green.
2. **Semaine P0 Android+Reels wiring** (publish queue + 403 + progress vrai + `!!` + permissions).
3. **Semaine P1 perf/algo** (pools, cache, ranking, search, cursor feed, ExoPlayer spike).
4. **Design polish** (colors, a11y, RTL, SVG) — bhal tlabti: **tal mn ba3d, maxi daba**.
5. Load test k6 + Trivy + backup drill → prod.

*Design freeze mon explicit request dyalek — matbdlouch UI 7ta ysaliw P0/P1.*
