# VERDICT: **7 / 10**

The two sides agree on **every route the client actually calls (0 CLIENT-404)** and on nearly every request/response contract — login/register, products+cursor pagination, reels, conversations/chat, orders, PayPal subscriptions, Agora tokens, moderation, notifications, comments, follow, and health all line up field-for-field with exact `file:line` agreement. What holds it back from 8–9 is not the route table but four integration seams: the client ships `check-email` as a public path while the server demands a Bearer token (so the check always returns "not found"); all three WebSocket clients ignore the server's `{"type":"ping"}` heartbeat, so the server force-drops them every 300 s in a reconnect loop; FCM pushes are sent as *notification* messages, so `onMessageReceived` never fires in background and call/chat deep links silently degrade; and `RELEASE_BASE_URL` is pinned to an ngrok tunnel, which breaks both production traffic and the App-Links payment return. Order lifecycle and several push types are wired on one side only.

---

## 1. Route inventory diff

**Server:** 93 HTTP routes + 4 WebSocket paths. **Client:** 75 distinct Retrofit endpoints + 4 raw OkHttp paths.

### CLIENT-404 — client calls, server does not serve
**None.** Every Retrofit `@GET/@POST/@PATCH/@DELETE` path and every raw OkHttp path resolves to a registered `ADD_METHOD_TO` / `WS_PATH_ADD`.

### MISMATCH — route exists both sides, contract disagrees
| Route | Client | Server | Defect |
|---|---|---|---|
| `GET /api/v1/auth/check-email` | listed as public → **no** `Authorization` header sent `NetworkModule.kt:178`, `NetworkModule.kt:207-208` | requires Bearer, returns `401 {exists:false,"check requires auth"}` `AuthController.cc:474-483` | Always `isSuccessful=false` → `checkEmailExists()` **always returns false** `RepositoryImpls.kt:139-142`, `RepositoryImpls.kt:159-162`. Password-reset pre-check never finds the account `AuthViewModel.kt:227-230`; duplicate-email guard silently disabled. |

### SERVER-DEAD — server route no client code path invokes (21)
| Route | Server | Note |
|---|---|---|
| `GET /api/v1/admin/stats` | `AdminController.h:7` | no admin client surface |
| `GET /api/v1/admin/users` | `AdminController.h:8` | " |
| `GET /api/v1/admin/revenue` | `AdminController.h:9` | " |
| `POST /api/v1/ai/groq/chat` | `ModerationController.h:9` | client uses `/ai/salescoach/chat` only |
| `GET /api/v1/health/live` | `HealthController.h:8` | client calls `/health` only `AiApiService.kt:9` |
| `GET /api/v1/health/ready` | `HealthController.h:9` | " |
| `GET /metrics` | `MetricsController.h:7` | ops endpoint |
| `POST /api/v1/payments/webhook` | `PaymentController.h:12` | PayPal→server, expected |
| `GET /api/v1/orders/{id}` | `OrderController.h:9` | declared `OrderApiService.kt:27`, never called |
| `PATCH /api/v1/orders/{id}/status` | `OrderController.h:10` | declared `OrderApiService.kt:30`, never called |
| `POST /api/v1/orders/{id}/status` | `OrderController.h:11` | declared `OrderApiService.kt:36`, never called |
| `POST /api/v1/reels/moderate` | `ReelController.h:9` | — |
| `POST /api/ai/reels/{id}/view` | `ReelController.h:13` | legacy alias |
| `GET /api/ai/following` | `SocialController.h:14` | legacy alias |
| `GET /api/v1/users/following` | `SocialController.h:15` | follows tracked locally `ShopViewModel.kt:140-150` |
| `POST /api/ai/notifications/{id}/read` | `SocialController.h:19` | legacy alias |
| `POST /api/ai/notifications/read-all` | `SocialController.h:21` | legacy alias |
| `GET /api/ai/reels/{id}/comments` | `SocialController.h:25` | legacy alias |
| `POST /api/ai/reels/{id}/comments` | `SocialController.h:26` | legacy alias |
| `POST /api/ai/reels/{id}/like` | `SocialController.h:32` | legacy alias |
| `WS /ws/chat` | `ChatWsController.h:30` | client uses `/api/v1/ws/chat` `ChatViewModel.kt:161` |

### OK — representative verified matches
| Route | Client | Server |
|---|---|---|
| `POST /api/v1/auth/login` | `AuthApiService.kt:111` | `AuthController.h:9`, handler `AuthController.cc:207` |
| `POST /api/v1/auth/register` | `AuthApiService.kt:114` | `AuthController.h:10`, `AuthController.cc:242` |
| `POST /api/v1/auth/refresh` | `NetworkModule.kt:107`, `AuthApiService.kt:159` | `AuthController.h:15` |
| `POST /api/v1/auth/push/register` | `AuthApiService.kt:141` (`fcm_token`) | `AuthController.h:23`, reads `token`\|`fcm_token` `AuthController.cc:758-761` |
| `POST /api/v1/agora/token` | `AuthApiService.kt:144` | `AuthController.h:24`, `AuthController.cc:794` |
| `GET /api/v1/products` | `AiApiService.kt:176` | `ProductController.h:7`, headers `ProductController.cc:198-201` |
| `GET /api/v1/reels` | `AiApiService.kt:201` | `ReelController.h:7`, `ReelController.cc:71-72` |
| `POST /api/v1/orders` | `OrderApiService.kt:17` | `OrderController.h:7`, `OrderController.cc:49` |
| `POST /api/v1/payments/create-order` | `PayPalApiService.kt:15` | `PaymentController.h:8`, `PaymentController.cc:168` |
| `POST /api/v1/conversations/{id}/messages` | `AiApiService.kt:117` | `ConversationController.h:11`, `ConversationController.cc:193` |
| `WS /api/v1/ws/chat` | `ChatViewModel.kt:161` | `ChatWsController.h:28` |
| `WS /v1/ws` | `CallSignaling.kt:73` | `ChatWsController.h:29` |
| `WS /api/v1/ws/analytics` | `LiveAnalyticsViewModel.kt:38` | `ChatWsController.h:31` |
| all other 60 endpoints | see §4 | see `*.h` METHOD_LIST |

---

## 2. Flow-by-flow traces

**A. Cold start → login** — `AuthApiService.kt:111` → `AuthController.h:9` → `AuthController.cc:207` reads `identifier|email|phone` + `password`, returns `{token, refresh_token, user}`; `ShopRepository.kt:132-159` maps `401→WRONG_PASSWORD`, `404→USER_NOT_FOUND`, `409→GOOGLE_ACCOUNT`. Token stored `SecureStorage`, interceptor attaches it `NetworkModule.kt:216-218`. **Healthy.**

**B. Signup** — `AuthApiService.kt:114` → `AuthController.cc:242` → `AuthService.cc:114-160`. Server emits `400 + "email_already_exists" | "Password too short" | "Invalid email"`; client parses `error` via `ShopRepository.kt:243-251` and maps all three exactly (`ShopRepository.kt:181-186`). `201 {token,refresh_token,user}` → `RegisterResponseDto` (nullable) `AuthApiService.kt:43-47`. **Healthy.** Note the client's `409 → ALREADY_EXISTS` branch `ShopRepository.kt:181` is dead — the server never returns 409.

**C. Password reset** — `AuthViewModel.kt:244` → `requestPasswordReset` (`AuthController.cc:563`) → `verifyResetCode` (`:618`) → `resetPassword` (`:674`, wipes refresh tokens `:743`). **All three are public on both sides** (`NetworkModule.kt:180-182`) → healthy. The *pre-check* step `AuthViewModel.kt:227` is broken (§1 MISMATCH) but the flow proceeds past it.

**D. Email verification** — `EmailVerificationViewModel.kt:14` sends `@Query` params → server accepts body **or** query `AuthController.cc:517-518`. Resend (empty code) returns `200 {message}` `:536`; verify returns `200 {verified:true}` or `400 {error}` `:552`. Client only reads `isSuccessful` `EmailVerificationViewModel.kt:14` → **healthy**.

**E. Product browse + pagination** — `getProducts` `AiApiService.kt:176` → `ProductController.h:7`; server clamps `limit` 1–100 `ProductController.cc` listBlocking, sets `X-Has-More`/`X-Next-Cursor`/`X-Total-Count` `ProductController.cc:198-201`, exposed by CORS `main.cc:367`; client reads them `ProductRemoteMediator.kt:51-58`, `ServerProductPagingSource.kt:33-40`, `ShopRepository.kt:913-915`. Bare JSON array matches `Response<List<ProductSyncDto>>`; all 26 DTO fields present in the server row mapper `ProductController.cc:127-153`. **Healthy.**

**F. Cart → order** — `OrdersRepository.kt:102-122` fires `POST /api/v1/orders` **at add-to-cart time** with client-supplied `id` + `idempotency_key`; server honours both `OrderController.cc:57-64`, decrements stock `:96`, rejects self-purchase `:91` and insufficient stock `409` `:89`. **Response is discarded** (`catch (_: Exception) {}` `OrdersRepository.kt:120`, no `isSuccessful` check). `removeOrder`/`clearAll` `OrdersRepository.kt:124-140` are **local only** → phantom server orders and permanently decremented stock. Order status can never be advanced: `OrderApiService.kt:30/36` are declared but never invoked; local `OrdersRepository.kt:130-135` writes to Room only.

**G. Checkout → PayPal** — `PayPalApiService.kt:15` sends `{plan_id}` → `PaymentController.cc:168-171` → returns `{order_id, status, approval_url}` `:215-222` matching `PayPalCreateOrderResponse` `AllAiDtos.kt:302-306`. Capture sends `{order_id}` `AllAiDtos.kt:309` → server `PaymentController.cc:231`, ownership-checked `:241`, returns `{success,status,authoritative}` `:255-258` → `PayPalCaptureResponse{success,status}` ✓. Status/cancel/plans all match `PaymentController.cc:150-166, 271, 287`. **Contracts healthy**; return-URL deep link is the weak point (§5).

**H. Chat send/receive** — REST send `AiApiService.kt:117` → `ConversationController.cc:193` accepts `messageType ∈ text|voice|file|product|image` `:215`, acks `{id, createdAt, duplicate}` `:298` matching `SendMessageResponseDto{createdAt @FlexibleString}` `ChatDtos.kt:95`. Server fans out WS `{"type":"new_message","conversation_id","conversationId","message":{senderId,senderName,senderAvatar,text,messageType,mediaUrl,conversation_seq,createdAt,...}}` `:250-261` → client `ChatWebSocketClient.kt:135-140` + `parseMessage :363-389`. History envelope `{hasMore,messages,next_cursor}` `:152,183` → `MessagesListResponseDto` `ChatDtos.kt:76`. **Healthy.**

**I. WebSocket lifecycle (chat + calls + analytics)** — Client connects with `Authorization` `ChatWebSocketClient.kt:109` → server validates on upgrade `ChatWsController.cc:220-231` (401 on failure → `ChatWebSocketClient.kt:189-191` `AuthExpired`). Server pings every **30 s** `ChatWsController.h:52` and closes any *user* idle > **300 s** `ChatWsController.h:53`, `ChatWsController.cc:202-207`, via abnormal `shutdown()` `:93`. `lastSeen` is refreshed **only** when the client *sends* `:329`. **No client handles `"ping"`** — `ChatWebSocketClient.kt:134-179` has no `"ping"` case (despite `sendPong()` existing at `:321`), `CallSignaling.kt:119-153` sends nothing at all, `AnalyticsWebSocketClient.kt` likewise. Result: all three sockets are force-dropped every 5 minutes and reconnect in a loop.

**J. Calls (Agora)** — `createCall` `CallRepository.kt:27` → `CallController.cc:115-156` pushes FCM `call_incoming` (`FcmService.cc:197-214`) **and** WS `{"type":"call_incoming",call_id,channel,call_type,actor_id,actor_name,actor_avatar}` `CallController.cc:136-145` → both `MyFirebaseMessagingService.kt:326` and `CallSignaling.kt:120` parse identical keys ✓. Accept → `CallController.cc:206-209` sets `accepted`, WS `call_accepted` `:214`. Token: `AgoraTokenRequestDto(channel,0)` `CallRepository.kt:56`; server **ignores client uid**, derives `crc32(userId)` `AuthController.cc:817-823`, returns `{token,app_id,channel,channel_name,uid,expires_in}` `:835`; client joins with `tokenInfo.uid` `VoiceCallScreen.kt:98`, `VideoCallScreen.kt:104` ✓. Server gates the token on an existing `ringing|accepted` call `AuthController.cc:830` ✓. End: no-body POST is accepted (handler never reads the body) `CallController.cc:238`. **Healthy.** The WebRTC `signal` path is vestigial: server requires `status='accepted'` `ChatWsController.cc:460`, `sendSignal()` has **zero callers**, and the receive handler is an **empty block** `ChatViewModel.kt:126` — harmless only because media uses Agora.

**K. Push notifications** — Server emits `type ∈ {call_incoming, message, follow, comment, like}` only (`CallController.cc:129`, `ConversationController.cc:288`, `SocialController.cc:143,464,612`). Client also handles `product|new_product|reel|new_reel` `MyFirebaseMessagingService.kt:140` — **never sent** → dead branch. `FcmService::sendToToken` sets both `notification.title/body` **and** `data` `FcmService.cc:132-141`; in background Android suppresses `onMessageReceived` for notification-messages, so `handleCall`/`handleChatMessage` (and their `OPEN_*` extras) only run in foreground — background taps open MainActivity with no extras (`MainActivity.kt:179-210` finds neither `action` nor `notif_type`). Channels are created at startup `MainActivity.kt:64` ✓; all FCM `data` values are strings (FCM v1 requires it) ✓.

---

## 3. DTO / field mismatch table

| # | Area | Server | Client | Impact |
|---|---|---|---|---|
| 1 | check-email | `401 {exists:false}` `AuthController.cc:481` | `Response<EmailExistsResponseDto>`; `isSuccessful` gate `RepositoryImpls.kt:141` | **always `false`** — reset pre-check dead, dup-email guard dead |
| 2 | Health | `/api/v1/health` → `{status, service}` `HealthController.cc:13` | `HealthResponseDto{status,db,redis,workers}` `CommonDtos.kt:21` | defaults absorb it; `db` always `""`, `redis` always `false`. Real data lives on never-called `/health/ready` |
| 3 | Legacy conversations | `/api/v1/messages` → `otherUserOnline` `ConversationController.cc:80` | `MessageConversationDto.isOnline` `AllAiDtos.kt:222` | `isOnline` always `false` (has default, no crash) |
| 4 | Follow | `POST /users/follow` → `{ok:true}` only `SocialController.cc:144` | `FollowResponseDto{ok,following,message}` `CommonDtos.kt:31` | `following` falls back to its default `true`; state actually sourced from local store `ShopViewModel.kt:140-150` |
| 5 | FCM payload | `notification` + `data` `FcmService.cc:132-141` | requires `onMessageReceived` `MyFirebaseMessagingService.kt:130` | background: call ring screen & deep links never fire |
| 6 | Push types | sends `call_incoming,message,follow,comment,like` | also handles `product,new_product,reel,new_reel` `MyFirebaseMessagingService.kt:140` | dead client branch |
| 7 | WS heartbeat | `{"type":"ping"}` `ChatWsController.cc:195`; idle drop >300 s `ChatWsController.h:53` | no `"ping"` case `ChatWebSocketClient.kt:134-179`, `CallSignaling.kt:119-153` | 5-min force-drop / reconnect churn on all 3 sockets |
| 8 | WS signal | emits `signal` w/o `fromUserName` `ChatWsController.cc:469-475` | expects `fromUserName` `ChatWebSocketClient.kt:161`; handler empty `ChatViewModel.kt:126` | dormant (Agora used) |
| 9 | Order status | `validTransition` requires `pending→confirmed→shipped` `OrderController.cc:40-46` | `OrdersRepository.kt:130` allows `pending→shipped` locally, never calls API | server-side lifecycle unreachable from app |
| 10 | Register 409 | never returns 409 `AuthController.cc:271` | `code==409 → ALREADY_EXISTS` `ShopRepository.kt:181` | dead branch (400 path works) |
| — | *Confirmed matching* | `order{order,duplicate}`, `orders{orders,hasMore}`, `{notifications,count,hasMore}`, `{comments,count,hasMore}`, `{users,count,page,limit}`, `{messages,hasMore}`, `{id,createdAt,duplicate}`, `{conversationId,...}`, `{unreadCount}`, `{calls,count}`, `{call:{...}}`, `{cdn_url}`, `{plans:[...]}`, `subscription{active,plan_id,status,current_period_end}`, `is_safe/reason/violations/confidence_score`, `moderation` request body | `OrderDtos.kt:30-39`, `OrderDtos.kt:36`, `AllAiDtos.kt:214`, `CommonDtos.kt:36`, `AllAiDtos.kt:449`, `ChatDtos.kt:76`, `ChatDtos.kt:95`, `ChatDtos.kt:102`, `CommonDtos.kt:83`, `ChatDtos.kt:171`, `ChatDtos.kt:177`, `ChatDtos.kt:187`, `AllAiDtos.kt:328`, `AllAiDtos.kt:319`, `AllAiDtos.kt:171`, `CommonDtos.kt:91` | **all verified equal** |

---

## 4. Config / environment risks

| # | File:line | Risk | Severity |
|---|---|---|---|
| 1 | `gradle.properties:6` `RELEASE_BASE_URL=https://uniformed-porous-idly.ngrok-free.dev/` + `app/build.gradle.kts:70-73` | Release APK ships pointing at a **dev tunnel**, overriding the `https://api.ghassanstore.ma/` default `app/build.gradle.kts:72`. Tunnel dies → total outage; also `app/build.gradle.kts:138-140` hard-requires the property | **Critical** |
| 2 | Same + `AndroidManifest.xml:79-95` App Links | PayPal `return_url` becomes `https://uniformed-porous-idly.ngrok-free.dev/payment/success` (`PaymentController.cc:201`), which matches **no** `<data>` host → approval returns to a browser page, app never resumes | **Critical** |
| 3 | `NetworkModule.kt:213,112` — `ngrok-skip-browser-warning` only `if (BuildConfig.DEBUG)` | ngrok free-tier interstitial HTML returned in release → Moshi parse failures across all endpoints | High |
| 4 | `NetworkModule.kt:178` vs `AuthController.cc:474` | public-path list wrong for `check-email` (see §1) | High |
| 5 | `.env` (`JWT_SECRET`, `GEMINI_API_KEY`, `GROQ_API_KEY`, `AGORA_APP_ID`, `FCM_SERVICE_ACCOUNT`) + `.env` note that `ghassanstore-1c431` is stale while `ghassanstore-real` is live | secrets committed to repo; stale FCM project ID means pushes silently no-op if reverted | High |
| 6 | `network_security_config.xml:11` `cleartextTrafficPermitted="false"` globally; debug override only trusts user CAs `:4-9`; release has **no** user-CA trust `res/xml/network_security_config.xml:4-15` | correct posture, but a self-signed/localhost backend is untestable on release builds | Medium |
| 7 | `AndroidManifest.xml:75` `autoVerify="true"` with no visible `assetlinks.json` serving | App Links verification fails → `ghassanstore.ma/payment\|/product\|/reel` open in Chrome, not the app | Medium |
| 8 | `main.cc:362-367` CORS allows `Authorization, X-Correlation-ID` and exposes only `X-Next-Cursor, X-Has-More, X-Total-Count` | correct for current client; adding new response headers silently breaks the client until `main.cc:367` is updated | Medium |
| 9 | `NetworkModule.kt:199-201` `readTimeout 60s`, no gzip; `main.cc` never enables gzip | slow product/reel first paint over mobile networks | Low |
| 10 | `app/build.gradle.kts:77-80` debug default is also the ngrok URL | debug builds break whenever the tunnel rotates | Low |

---

## 5. Top 10 ranked integration fixes

1. **Stop shipping ngrok as `RELEASE_BASE_URL`** — `gradle.properties:6` → remove/blank it so `app/build.gradle.kts:72` falls back to `https://api.ghassanstore.ma/`. Fixes production traffic, App-Links payment return, and the missing `ngrok-skip-browser-warning` header in one change.
2. **Fix the `check-email` auth contradiction** — either drop `path.endsWith("/auth/check-email")` from `isPublicPath` (`NetworkModule.kt:178`) so a logged-in token is attached, or (better, since it's a pre-auth screen) delete the Bearer check in `AuthController.cc:478-483` so the server matches the public contract. Today `checkEmailExists()` always returns `false` (`RepositoryImpls.kt:139-142`).
3. **Answer the server heartbeat** — add a `"ping"` branch to `ChatWebSocketClient.kt:134-179` calling the already-written `sendPong()` (`:321`), add the same to `AnalyticsWebSocketClient.onMessage`, and send an initial `{"type":"pong"}` from `CallSignaling.onOpen` (`CallSignaling.kt:80-82`, which currently never sends anything). Eliminates the 300-second force-drop loop (`ChatWsController.h:53`, `ChatWsController.cc:202-207, 93`).
4. **Make FCM pushes data-only** — remove `msg["message"]["notification"]["title"/"body"]` from `FcmService.cc:132-133` (keep `data` + `android.notification`) so `onMessageReceived` (`MyFirebaseMessagingService.kt:130`) fires in background and the incoming-call screen / `OPEN_*` deep links actually run.
5. **Make cart operations mirror the server** — `OrdersRepository.kt:102-122` must check `response.isSuccessful` and surface `409 insufficient_stock` / `400 cannot_order_own_product` (`OrderController.cc:89,91`); `removeOrder`/`clearAll` (`:124-140`) must cancel the server order (or creation must be deferred from add-to-cart to checkout), otherwise every cart edit leaves a phantom order and leaked stock.
6. **Wire the order lifecycle** — invoke `OrderApiService.kt:30`/`:36` from the merchant orders screen so `PATCH /api/v1/orders/{id}/status` (`OrderController.h:10`) is reachable, and make local transitions obey `validTransition` (`OrderController.cc:40-46`).
7. **Delete or wire the dead push types** — either implement server-side `product|new_product|reel|new_reel` pushes (currently only `call_incoming,message,follow,comment,like` are ever sent) or remove `MyFirebaseMessagingService.handleContent` (`MyFirebaseMessagingService.kt:287-324`) to avoid shipping unreachable code.
8. **Serve `assetlinks.json`** for `ghassanstore.ma` / `api.ghassanstore.ma` so the `autoVerify="true"` filter (`AndroidManifest.xml:75`) passes and `/payment`, `/product`, `/reel` deep links open in-app.
9. **Drop the vestigial WebRTC signal path** — remove `ChatWebSocketClient.sendSignal` (`:300-319`) and the empty `ChatWsEvent.Signal -> {}` arm (`ChatViewModel.kt:126`), or implement it; today it is dead on both ends (server also requires `status='accepted'` `ChatWsController.cc:460` and omits `fromUserName`).
10. **Align `/api/v1/health` with `HealthResponseDto`** — have `HealthController.cc:13` also emit `db`, `redis`, `workers` (as `/health/ready` does at `:21-45`), or point `AiApiService.kt:9` at `/api/v1/health/ready`; currently `db=""`/`redis=false` on every health probe.