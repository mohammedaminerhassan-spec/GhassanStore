# تقرير تدقيق شامل — خادم GhassanStore (C++ / Drogon)

**نطاق التدقيق:** `backend/src/**`، `backend/config.json`، `backend/Dockerfile`، `backend/docker-compose.yml`، `backend/nginx.conf`، `backend/CMakeLists.txt`، `backend/docker-entrypoint.sh`، `backend/scripts/verify_backend.ps1`، `backend/.env.example`.
**الحالة:** تحليل ملفات شجرة العمل الحالية (26 ملفاً معدَّلاً غير مُودَع). لم يُعدَّل أي ملف.

---

## 1. جرد المسارات الكامل

**الإجمالي: 97 تسجيل مسار HTTP + 4 مسارات WebSocket.** الرموز: `JWT` = رمز وصول صالح · `JWT+OID` = رمز + تحقّق ملكية · `ADMIN` = رمز + `merchants.is_admin=true` · `PUB` = عام.

### المصادقة (AuthController.h:8-23)

| Method | Path | Handler | المصادقة | الملف:السطر |
|---|---|---|---|---|
| POST | `/api/v1/auth/login` | `login` | PUB (محدِّد IP + محدِّد) | AuthController.h:8 / .cc:211 |
| POST | `/api/v1/auth/register` | `registerUser` | PUB | AuthController.h:9 / .cc:244 |
| POST | `/api/v1/auth/google-login` | `googleLogin` | PUB | AuthController.h:10 / .cc:274 |
| POST | `/api/v1/auth/facebook-login` | `facebookLogin` | PUB | AuthController.h:11 / .cc:298 |
| POST | `/api/v1/auth/firebase-login` | `firebaseLogin` | PUB | AuthController.h:12 / .cc:324 |
| POST | `/api/v1/auth/logout` | `logout` | PUB (refresh token = credential) | AuthController.h:13 / .cc:354 |
| POST | `/api/v1/auth/refresh` | `refresh` | PUB (refresh token) | AuthController.h:14 / .cc:363 |
| GET | `/api/v1/auth/me` | `me` | JWT | AuthController.h:15 / .cc:387 |
| DELETE | `/api/v1/auth/account` | `deleteAccount` | JWT | AuthController.h:16 / .cc:436 |
| GET | `/api/v1/auth/check-email` | `checkEmail` | PUB ⚠ | AuthController.h:17 / .cc:477 |
| POST | `/api/v1/auth/verify-email` | `verifyEmail` | PUB | AuthController.h:18 / .cc:502 |
| POST | `/api/v1/auth/request-password-reset` | `requestPasswordReset` | PUB | AuthController.h:19 / .cc:550 |
| POST | `/api/v1/auth/verify-reset-code` | `verifyResetCode` | PUB | AuthController.h:20 / .cc:597 |
| POST | `/api/v1/auth/reset-password` | `resetPassword` | PUB | AuthController.h:21 / .cc:652 |
| POST | `/api/v1/auth/push/register` | `pushRegister` | JWT | AuthController.h:22 / .cc:730 |
| POST | `/api/v1/agora/token` | `agoraToken` | JWT + فحص ملكية القناة في `calls` | AuthController.h:23 / .cc:768 |

### المنتجات (ProductController.h:7-11)

| Method | Path | Handler | المصادقة | الملف:السطر |
|---|---|---|---|---|
| GET | `/api/v1/products` | `list` | PUB (JWT اختياري) | ProductController.h:7 / .cc:99 |
| POST | `/api/v1/products` | `create` | JWT + `merchant_id==uid` | ProductController.h:8 / .cc:314 |
| GET | `/api/v1/products/{id}` | `getOne` | PUB ⚠ | ProductController.h:9 / .cc:455 |
| PUT | `/api/v1/products/{id}` | `update` | JWT+OID | ProductController.h:10 / .cc:610 |
| DELETE | `/api/v1/products/{id}` | `remove` | JWT+OID | ProductController.h:11 / .cc:806 |

### الريلز (ReelController.h:7-12)

| Method | Path | Handler | المصادقة | الملف:السطر |
|---|---|---|---|---|
| GET | `/api/v1/reels` | `list` | PUB | ReelController.h:7 / .cc:145 |
| POST | `/api/v1/reels` | `create` | JWT + `merchant_id==uid` | ReelController.h:8 / .cc:275 |
| GET | `/api/v1/reels/{id}` | `getOne` | PUB (بلا عرض مالك) | ReelController.h:9 / .cc:467 |
| DELETE | `/api/v1/reels/{id}` | `remove` | JWT+OID | ReelController.h:10 / .cc:531 |
| PATCH | `/api/v1/reels/{id}` | `update` | JWT+OID | ReelController.h:11 / .cc:576 |
| POST | `/api/v1/reels/{id}/view` | `addView` | JWT | ReelController.h:12 / .cc:696 |

### الطلبات (OrderController.h:6-10)

| Method | Path | Handler | المصادقة | الملف:السطر |
|---|---|---|---|---|
| POST | `/api/v1/orders` | `create` | JWT | OrderController.h:6 / .cc:142 |
| GET | `/api/v1/orders` | `list` | JWT (مشترٍ/تاجر) | OrderController.h:7 / .cc:277 |
| GET | `/api/v1/orders/{id}` | `getOne` | JWT + مشترٍ/تاجر | OrderController.h:8 / .cc:353 |
| PATCH | `/api/v1/orders/{id}/status` | `updateStatus` | JWT + تاجر (إلغاء للطرفين) | OrderController.h:9 / .cc:436 |
| POST | `/api/v1/orders/{id}/status` | `updateStatusPost` | JWT (اسم مستعار لـ PATCH) | OrderController.h:10 / .cc:453 |

### الدفع (PaymentController.h:6-11)

| Method | Path | Handler | المصادقة | الملف:السطر |
|---|---|---|---|---|
| GET | `/api/v1/payments/plans` | `plans` | PUB | PaymentController.h:6 / .cc:260 |
| POST | `/api/v1/payments/create-order` | `createOrder` | JWT | PaymentController.h:7 / .cc:281 |
| POST | `/api/v1/payments/capture-order` | `captureOrder` | JWT + ملكية الطلب | PaymentController.h:8 / .cc:355 |
| GET | `/api/v1/payments/subscription/status` | `subscriptionStatus` | JWT | PaymentController.h:9 / .cc:465 |
| POST | `/api/v1/payments/subscription/cancel` | `cancelSubscription` | JWT | PaymentController.h:10 / .cc:492 |
| POST | `/api/v1/payments/webhook` | `webhook` | توقيع PayPal (تحقّق عن بُعد) | PaymentController.h:11 / .cc:521 |

### الوسائط (MediaController.h:7-8)

| Method | Path | Handler | المصادقة | الملف:السطر |
|---|---|---|---|---|
| POST | `/api/v1/media/upload` | `upload` | JWT + حصة يومية | MediaController.h:7 / .cc:84 |
| GET | `/api/v1/media/private/{1}` | `downloadPrivate` | JWT + عضوية محادثة | MediaController.h:8 / .cc:250 |

### الإدارة (AdminController.h:7-12) — كلها ADMIN عبر `checkAdmin`

| Method | Path | Handler | المصادقة | الملف:السطر |
|---|---|---|---|---|
| GET | `/api/v1/admin/stats` | `stats` | ADMIN | AdminController.h:7 / .cc:35 |
| GET | `/api/v1/admin/users` | `users` | ADMIN | AdminController.h:8 / .cc:82 |
| GET | `/api/v1/admin/revenue` | `revenue` | ADMIN | AdminController.h:9 / .cc:110 |
| GET | `/api/v1/admin/products/pending` | `pendingProducts` | ADMIN | AdminController.h:10 / .cc:136 |
| POST | `/api/v1/admin/products/{id}/approve` | `approveProduct` | ADMIN | AdminController.h:11 / .cc:177 |
| POST | `/api/v1/admin/products/{id}/reject` | `rejectProduct` | ADMIN | AdminController.h:12 / .cc:184 |

> **لا يوجد أي مسار إدارة للريلز** — `AdminController.h:7-12` يغطي `products` فقط.

### الذكاء الاصطناعي (AiController.h:6-17) — كلها JWT + حصة يومية

| Method | Path | Handler | المصادقة | الملف:السطر |
|---|---|---|---|---|
| POST | `/api/v1/ai/products/analyze` | `productAnalyze` | JWT (heuristic) | AiController.h:6 / .cc:87 |
| GET | `/api/v1/ai/product/{id}/score` | `productScore` | JWT (heuristic) | AiController.h:7 / .cc:127 |
| POST | `/api/v1/ai/feed/ranked` | `rankedFeed` | JWT (heuristic) | AiController.h:8 / .cc:134 |
| POST | `/api/v1/ai/feed/signal` | `rankingSignal` | JWT | AiController.h:9 / .cc:183 |
| POST | `/api/v1/ai/search` | `search` | JWT | AiController.h:10 / .cc:189 |
| GET | `/api/v1/ai/search/autocomplete` | `autocomplete` | JWT | AiController.h:11 / .cc:200 |
| GET | `/api/v1/ai/search/trending` | `trending` | JWT | AiController.h:12 / .cc:201 |
| POST | `/api/v1/ai/recommendations` | `recommendations` | JWT (heuristic) | AiController.h:13 / .cc:202 |
| POST | `/api/v1/ai/vision/analyze` | `visionAnalyze` | JWT — **-stub يعيد 503 دائماً** | AiController.h:14 / .cc:228 |
| GET | `/api/v1/ai/analytics/report` | `analyticsReport` | JWT (نطاق صاحب المتجر) | AiController.h:15 / .cc:229 |
| POST | `/api/v1/ai/analytics/track` | `analyticsTrack` | JWT | AiController.h:16 / .cc:245 |
| POST | `/api/v1/ai/products/price-range` | `priceRange` | JWT (heuristic) | AiController.h:17 / .cc:261 |

### الإشراف (ModerationController.h:7-11) — كلها JWT

| Method | Path | Handler | المصادقة | الملف:السطر |
|---|---|---|---|---|
| POST | `/api/v1/moderation/check` | `check` | JWT | ModerationController.h:7 / .cc:85 |
| POST | `/api/v1/ai/salescoach/chat` | `salesCoach` | JWT | ModerationController.h:8 / .cc:135 |
| POST | `/api/v1/ai/groq/chat` | `groqChat` | JWT | ModerationController.h:9 / .cc:242 |
| POST | `/api/v1/ai/moderate-content` | `moderateContentCompat` | JWT (اسم مستعار لـ `check`) | ModerationController.h:10 / .cc:277 |
| POST | `/api/v1/ai/analyze-images` | `analyzeImagesCompat` | JWT (نص فقط) | ModerationController.h:11 / .cc:280 |

### الاجتماعي (SocialController.h:9-27) — كلها JWT عدا `listComments`

| Method | Path | Handler | المصادقة | الملف:السطر |
|---|---|---|---|---|
| POST | `/api/v1/users/follow` | `follow` | JWT | SocialController.h:9 / .cc:138 |
| DELETE | `/api/v1/users/follow/{id}` | `unfollow` | JWT | SocialController.h:10 / .cc:194 |
| GET | `/api/ai/following` | `following` | JWT | SocialController.h:11 / .cc:234 |
| GET | `/api/v1/users/following` | `following` | JWT | SocialController.h:12 / .cc:234 |
| GET | `/api/v1/ai/notifications/{id}` | `notificationsById` | JWT + `id==me` | SocialController.h:13 / .cc:319 |
| GET | `/api/v1/notifications` | `notificationsList` | JWT | SocialController.h:14 / .cc:343 |
| POST | `/api/ai/notifications/{id}/read` | `markRead` | JWT | SocialController.h:15 / .cc:353 |
| POST | `/api/v1/notifications/{id}/read` | `markRead` | JWT | SocialController.h:16 / .cc:353 |
| POST | `/api/ai/notifications/read-all` | `markAllRead` | JWT | SocialController.h:17 / .cc:373 |
| POST | `/api/v1/notifications/read-all` | `markAllRead` | JWT | SocialController.h:18 / .cc:373 |
| DELETE | `/api/v1/notifications/{id}` | `deleteNotification` | JWT + `user_id==me` | SocialController.h:19 / .cc:731 |
| GET | `/api/ai/reels/{id}/comments` | `listComments` | PUB | SocialController.h:20 / .cc:398 |
| POST | `/api/ai/reels/{id}/comments` | `addComment` | JWT | SocialController.h:21 / .cc:448 |
| GET | `/api/v1/reels/{id}/comments` | `listComments` | PUB | SocialController.h:22 / .cc:398 |
| POST | `/api/v1/reels/{id}/comments` | `addComment` | JWT | SocialController.h:23 / .cc:448 |
| DELETE | `/api/v1/reels/{reelId}/comments/{commentId}` | `deleteComment` | JWT + كاتب/مالك/ADMIN | SocialController.h:24 / .cc:532 |
| POST | `/api/ai/reels/{id}/like` | `likeReel` | JWT | SocialController.h:25 / .cc:587 |
| POST | `/api/v1/reels/{id}/like` | `likeReel` | JWT | SocialController.h:26 / .cc:587 |
| GET | `/api/v1/users` | `listMerchants` | JWT | SocialController.h:27 / .cc:675 |

### المحادثات (ConversationController.h:8-13)

| Method | Path | Handler | المصادقة | الملف:السطر |
|---|---|---|---|---|
| GET | `/api/v1/conversations` | `list` | JWT | ConversationController.h:8 / .cc:149 |
| GET | `/api/v1/conversations/{id}/messages` | `messages` | JWT + عضوية | ConversationController.h:9 / .cc:245 |
| POST | `/api/v1/conversations/{id}/messages` | `sendMessage` | JWT + عضوية | ConversationController.h:10 / .cc:387 |
| POST | `/api/v1/conversations/{id}/read` | `markRead` | JWT + عضوية | ConversationController.h:11 / .cc:565 |
| POST | `/api/v1/conversations/{userId}` | `getOrCreate` | JWT | ConversationController.h:12 / .cc:600 |
| GET | `/api/v1/messages` | `legacyMessages` | JWT (اسم مستعار) | ConversationController.h:13 / .cc:663 |

### المكالمات والصحة والمقاييس

| Method | Path | Handler | المصادقة | الملف:السطر |
|---|---|---|---|---|
| POST | `/api/v1/calls/initiate` | `create` | JWT | CallController.h:7 / .cc:70 |
| POST | `/api/v1/calls/{id}/respond` | `respond` | JWT + `callee_id==me` | CallController.h:8 / .cc:198 |
| POST | `/api/v1/calls/{id}/end` | `end` | JWT + مشارك | CallController.h:9 / .cc:253 |
| GET | `/api/v1/calls/history` | `history` | JWT | CallController.h:10 / .cc:291 |
| GET | `/api/v1/analytics/overview` | `overview` | JWT (نطاق `merchant_id`) | AnalyticsController.h:6 / .cc:50 |
| GET | `/api/v1/health` | `health` | PUB | HealthController.h:6 / .cc:85 |
| GET | `/api/v1/health/live` | `live` | PUB | HealthController.h:7 / .cc:75 |
| GET | `/api/v1/health/ready` | `ready` | PUB ⚠ | HealthController.h:8 / .cc:80 |
| GET | `/metrics` | `metrics` | peer خاص + XFF كله خاص | MetricsController.h:6 / .cc:72 |

### WebSocket (ChatWsController.h:34-37)

| Path | المصادقة | ملاحظة | الملف:السطر |
|---|---|---|---|
| `/api/v1/ws/chat` | JWT في ترويسة `Authorization` | محادثة كاملة | ChatWsController.h:34 / .cc:237 |
| `/v1/ws` | JWT | اسم مستعار | ChatWsController.h:35 |
| `/ws/chat` | JWT | اسم مستعار | ChatWsController.h:36 |
| `/api/v1/ws/analytics` | JWT | `ping/pong` فقط | ChatWsController.h:37 / .cc:347 |

> **ملاحظة تصميمية:** لا يمكن لمتصفح الويب إرسال ترويسة `Authorization` في ترقية WebSocket القياسية. أي عميل ويب إجباري he'll يتعطّل. التطبيق الأندرويدyny فقط (OkHttp) قادر على ذلك.

---

## 2. المصادقة والتفويض

### 2.1 🔴 ثغرة IDOR حرجة في ذاكرة منتجات المالك — `ProductController.cc:474, 505, 601`

```cpp
474:  const std::string ownerKey = "product_own:" + id;   // ← بلا uid!
475:  const bool hasAuth = !viewerUid.empty();
505:  if (hasAuth && serveCacheKey(ownerKey, "HIT-OWNER")) return;   // ← يُقرأ لأي مستخدم مُصادَق
521:  const bool ownerView = hasAuth && ... == viewerUid;             // فحص الملكيةLate
590:  if (ownerView) { p["moderation_status"]=rowStatus; p["is_visible"]=rowVisible; }
601:  const std::string& storeKey = ownerView ? ownerKey : publicKey;
603:  RedisCache::instance().set(storeKey, body, 60);
```

**المسار:**
1. التاجر A (صاحب المنتج P غير المرئي/قيد الإشراف) يطلب `GET /api/v1/products/P` → `ownerView=true` → يُخزَّن الجسم الكامل في `product_own:P` (L1 + Redis، TTL 60 ثانية).
2. المستخدم B (أي حساب، ليس A) يطلب نفس المسار → `hasAuth=true` → **السطر 505 يُرجع جسم عرض المالك فوراً**.
3. فحص الرؤية في السطر 522 الذي كان سيُرجع 404 لم يُنفَّذ.

**الأثر:** تجاوز تفويض على مستوى الخادم؛ كشف منتجات `is_visible=false` و`moderation_status='pending'/'rejected'` لأي مستخدم مُصادَق خلال نافذة 60 ثانية — تنمو مع popularity المنتج وتبقى في Redis المشترك بين النسخ. **حرج.**

### 2.2 ⚠ فحص `is_banned` غير مطبَّق على مسارات الكتابة — **عال**

`is_banned` يُفحص فقط في: `AuthController::me` (.cc:422)، `AuthService::accountBanState` (AuthService.cc:38)، `ChatWsController::verifyWsBanAsync` (.cc:113)، `SocialController::listMerchantsBlocking` (المرشَّحات .cc:702).

**غير مفحوص:** `ProductController::createBlocking` (.cc:321)، `ReelController::createBlocking` (.cc:282)، `SocialController::addCommentBlocking` (.cc:455)، `SocialController::likeReelBlocking` (.cc:594)، `OrderController::create` (.cc:142).

> رموز الوصول صالح15 دقيقة (`JwtUtil.cc:87`) ولا توجد قائمة إبطال. `deleteAccount` (.cc:455-459) يحذف `refresh_tokens` فقط. النتيجة: **حساب محظور يحتفظ بقدرة كاملة على الكتابة لمدة ≤15 دقيقة بعد الحظر**، ويمكنه تسجيل الدخول مجدداً فقط بعد انتهاء الرمز (يمنعه `loginNormal` AuthService.cc:106). فجوة قابلة للاستغلال.

### 2.3 ✅Positive — ضوابط سليمة مُثبَتة

| الضابط | الموقع |
|---|---|
| JWT HS256 + `CRYPTO_memcmp` ثابت الزمن | `JwtUtil.cc:145-146` |
| فحص `exp`, `iat`, `type=="access"`, `iss`, `aud` | `JwtUtil.cc:150-159` |
| تدوير refresh tokens + كشف إعادة الاستخدام (tombstone) + إبطال العائلة | `AuthService.cc:815-1002` |
| إبطال العائلة عند إعادة التشغيل | `AuthService.cc:907-935` |
| تحقّق Google: RS256 + `aud`==`GOOGLE_CLIENT_ID` + `iss` + `email_verified` + الشهادة | `AuthService.cc:1012-1099` |
| تحقّق Firebase: RS256 + `aud`+`iss` = `FCM_PROJECT_ID` + `email_verified` | `AuthService.cc:597-660` |
| PBKDF2-HMAC-SHA256 بـ 600000 تكرار + `CRYPTO_memcmp` | `PasswordService.cc:41-90` |
| `OPENSSL_cleanse` على الأسرار | `JwtUtil.cc:120`, PasswordService.cc:50, AuthController.cc:222,254,700 |
| `JWT_SECRET`hex 64 إجباري في الإنتاج + رفض البدء | `main.cc:150-169` |
| `constantTimeEq` على رموز التحقق | `AuthController.cc:148-152` |
| حد 5 محاولات لرموز التحقق/استعادة | `AuthController.cc:536, 627, 686` |
| جلسات Drogon معطّلة | `config.json:6` |
| Propagate `Authorization` عبر Nginx للترقية؟ **لا** — `nginx.conf:142-156` لا يمرّر الترويسة | — |

### 2.4 ⚠ CORS — **متوسط**

`main.cc:424-508` — `registerPostHandlingAdvice` يعكس `Origin` المسموح مع `Access-Control-Allow-Credentials: true`.

- الإنتاج: 3 نطاقات فقط (`main.cc:442-444`) — صحيح.
- التطوير: `localhost` / `192.168.*` / نطاقات ngrok / trycloudflare — مقصور بـ `g_isDev` (`main.cc:481`). صحيح.
- **المشكلة:** لا يوجد `Vary: Origin` على الطلبات المرفوضة، ولا `Access-Control-Allow-Credentials` على préflight المرفوض. سلوك سطحي.
- **نقص فعلي:** لا توجد سياسة `SameSite` لأن الرموز في `Authorization` لا في الكوكيز — التخفيف كافٍ.

### 2.5 ⚠ كشف الحسابات — **متوسط**

- `AuthController::checkEmail` (.cc:490, 498) يعيد `{"exists": bool}` لمستخدم غير مُصادَق → تعداد حسابات. محدود بـ 20/300s (.cc:76).
- `SocialController::listMerchantsBlocking` (.cc:708-712) يعرض `email`/`phone` فقط لـ `isSelf` — تصميم صحيح.

### 2.6 ⚠ `/api/v1/health/ready` عام — **متوسط**

`HealthController.cc:80` — نفّذ `SELECT 1` على `healthPool` (سعة64، خيط واحد). ذاكرة مؤقتة 2 ثانية. `nginx.conf:129-136` لا يطبّق `limit_req` صريح (يرث `location /` بـ 50r/s burst 50). مهاجم غير مُصادَق يستطيع إجبار فحص قاعدة بيانات كل ~2 ثانية لكل عنوان.

---

## 3. الأمان

### 3.1 ✅ لا يوجد حقن SQL

كل الاستعلامات تستخدم معاملات `$N`. الأجزاء المبنية ديناميكياً **مقيّدة بالقيم من `const`** لا من مدخلات المستخدم:
- `ProductController::listBlocking` (.cc:225-247) — أرقام `$N` من `args.size()`، أنماط ILIKE مهرَّبة بـ `escapeLike` (.cc:21).
- `ProductController::updateBlocking` (.cc:678-683) — `pushSet` يبني `col=$N` من أسماء أعمدة ثابتة؛ القيم معاملات.
- `AnalyticsController::overviewBlocking` (.cc:90-141) — `cfg.unit/step/fmt/since/span` ثوابت مُصرَّحة في `.cc:36-39`، و`period` مُقيَّد بـ 4 قيم (.cc:61). آمن.
- `AiController::search` (.cc:196) — `LIMIT` من `std::to_string(fetch)` وهو عدد صحيح مُقيَّد.
- `PaymentController::parseCents` (.cc:65) — لا حقن.

### 3.2 ✅ Path Traversal في الوسائط — مُغلق

- `MediaCleanup::isSafeSegment` (.cc:47-57) يقبل فقط `[A-Za-z0-9._-]`، يرفض `..`، حد 128 بايت.
- `MediaController::downloadPrivate` (.cc:259-266) يبني المسار عبر `localRelativePath` المارّ بـ `isSafeSegment`.
- `deleteLocalFile` (.cc:186-201) يتحقّق من `weakly_canonical` + بادئة `uploadBase` + يرفض `..`.
- **X-Accel-Redirect** (`MediaController.cc:292`) يمرّر `filename` الخام — آمن لأن `isSafeSegment` مُطبَّق بالفعل، لكن **الأفضل استخدام `relative`** (درع دفاعي عميق).

### 3.3 ✅ التحقّق من الملفات المرفوعة

- قائمة امتداد مُغلقة: `MediaController::safeExtFrom` (.cc:63-73) — 20 امتداداً.
- **تحقّق من البصمة الثنائية (magic bytes)** حقيقي: `MediaCleanup::validateFileSignature` (.cc:383-461) — JPEG SOI/EOI، PNG 8-بايوت + IHDR، WebP RIFF/WEBP، PDF `%PDF-` + `%%EOF`، ftyp للفيديو، EBML لـ webm/mkv، ID3/sync لـ mp3، ADTS لـ aac، OggS، RIFF/WAVE.
- اسم ملف جديد = UUID + امتداد (.cc:191) → لا اسم من المستخدم على القرص.
- حد 16MB لكل ملف (.cc:130) + Content-Length (.cc:107-118) + حصة يومية عبر `reserve_upload_bytes` (.cc:179) + فحص مساحة القرص (.cc:157-161).
- حد 30 ملف/60 ثانية/مستخدم (.cc:54-55).
- `nginx.conf:79-98` يمنع `/uploads/private/` و`/uploads/` بـ 404؛ `internal_private_media` محلي داخلياً فقط (.cc:99-110).

### 3.4 ⚠ SSRF — **غير قابل للاستغلال لكن هشيم**

`MediaCleanup::isAllowedMediaUrl` (.cc:463-535) و`ReelController::hostAllowed` (.cc:68-115) — قائمة مضيفين بيضاء بإ Cain ثابت (`firebasestorage.googleapis.com`, `*.oraclecloud.com`, `*.supabase.co`, `*.r2.cloudflarestorage.com`, `*.cloudinary.com`) + `publicBaseUrl` + `STORAGE_PUBLIC_HOSTS`.

**لا يُجرى أي طلب شبكة على هذه الروابط من الخادم** — فقط تُخزَّن في قاعدة البيانات وتُعاد للعميل. لا يوجد SSRF فعلي. ✓

**لكن:** `*.oraclecloud.com` و`*.supabase.co` نطاقات فرعية واسعة — أي حاوية سحابية يستطيع المهاجم نشرها تصبح مصدر وسائط مقبولاً (محتوى مستخدم خارجي في `logo_uri`). **متوسط.**

### 3.5 ⚠ Webhook PayPal — **سليم مع فجوتين**

**سليم:** تحقّق التوقيع عبر `/v1/notifications/verify-webhook-signature` (.cc:567)، ترويسة `PAYPAL-CERT-URL` مقيّدة بقائمة PayPal بيضاء (.cc:50-55, 539)، حداثة الطابع الزمني ±300 ثانية (.cc:220-239, 543)، حد حجم الحمولة 256KB (.cc:533)، تحقّق من المبلغ والعملة مقابل الخطة (.cc:646-658)، تحقّق من ملكية الطلب في `captureOrder` (.cc:368-371)، `CRYPTO_memcmp` على التوقيع (.cc:826 في AuthService).

**فجوة 1 — سباق اشتراك مكرر (متوسط):** `.cc:659` `SELECT id FROM payments WHERE paypal_order_id=$1 AND status='completed' LIMIT 1` **ليس `FOR UPDATE`**. حدثان متزامنان لنفس الطلب يمرّان كلاهما، ثم `.cc:665` `INSERT ... ON CONFLICT DO NOTHING` يبتلع الثاني، لكن `.cc:669-673` ينفّذ `DELETE FROM subscriptions` + `INSERT INTO subscriptions(active)` → **اشتراكان نشطان لنفس الطلب**. نفس النمط في `captureOrder` (.cc:430-442).

**فجوة 2:** `.cc:588` `if (!orderId.size() > 64) return newHttpResponse();` يعيد **200 OK بجسم فارغ** لـ `orderId` مُitize — ابتلاع صامت.

### 3.6 ⚠ أسرار

- ✅ `backend/ghassanstore-76c33-firebase-adminsdk-fbsvc-5b5dd77030.json` موجود على القرص لكنه **غير متعقَّب في git** (`git ls-files backend` لا يُظهره) ومستثنى بـ `.gitignore:59,61`. يُنصح بحذفه من شجرة العمل ودوران `private_key`.
- ✅ لا أسرار مُضمَّنة في الكود — كل شيء عبر `std::getenv`.
- ⚠ `docker-entrypoint.sh:4-5` ينفّذ `chmod -R a+rwX` على `/app/uploads` — permissive (يعمل كمستخدم `app` بعد `setpriv`).

### 3.7 ⚠ تحديد المعدل| النوع | التنفيذ | التقييم |
|---|---|---|
| Auth (13 مُحدِّداً) | Redis + احتياطي محلي | ✅ ممتاز — AuthController.cc:22-90 |
| Agora token | Redis `agora:tok:<uid>` 10/60s + IP | ✅ AuthController.cc:796 |
| رفع الوسائط | Redis + محلي، 30/60s | ✅ MediaController.cc:46-53 |
| Webhook PayPal | محلي، 120/600s للـpeer + 3/10min للـtransmission | ✅ PaymentController.cc:89-142 |
| WebSocket | محلي 20 رسالة/ثانية/مستخدم | ✅ ChatWsController.cc:176-206 |
| إجراءات اجتماعية | **محلي فقط** (لا Redis) | ⚠ `SocialController.cc:37-81` — يُضاعَف مع عدد النسخ |
| حصص AI | `AiController` **محلي فقط** 60/يوم | ⚠ AiController.cc:38-71 — 50000 مُدخل، يُبطَل التصفية عشوائياً (.cc:50-53) |
| حصص الإشراف | Redis + محلي | ✅ ModerationController.cc:60-83 |

### 3.8 ⚠ Nginx — **ممتاز مع فجوة**

**سليم:** `proxy_cache_bypass/no_cache $http_authorization` (.cc:172-173) يمنع تسريب ذاكرة عرض المالك؛ `X-Accel-Redirect` + `internal` (.cc:99-110) يمنع الوصول المباشر للخاص؛ `/metrics` مقيّد (.cc:119-128) مع تحقّق مزدوج في `MetricsController.cc:72-80`؛ `HSTS` + `CSP default-src 'none'` + `Referrer-Policy` على كل location؛ `Permissions-Policy` يسحب `camera` و`microphone` و`geolocation` (قد يكون مرغوباً لتطبيقات الاتصال لكنه يقيّد).

**فجوة:** `.cc:137` تعبير نمطي `\.(log|conf|cnf|ini|htaccess|git|env)$ { return 404; }` — لا يغطي `.sql` أو `.json`؛ لكنه داخل `location /` المقيّد بـ `proxy_pass` فلا وصول لنظام الملفات. **منخفض.**

---

## 4. الأداء والمعمارية

### 4.1 🔴 ميزانية الخيوط على 2 vCPU — **حرج/عال**

`WorkerPools.cc:87-118` لـ VM بنسختين (quota≈2.0):

| | القيمة |
|---|---|
| `effCores = ceil(2.0) = 2` | `.cc:83` |
| `poolCeiling = max(2, 2*4) = 8` | `.cc:87` |
| `totalBudget = max(30, 2*12) = 30` | `.cc:88` |
| مجموع الافتراضيات | 2+2+2+1+1+3+4+4+2+2+3+2+3+2+1 = **34** |
| بعد التقليص النسبي | **21 خيط** |

| المكوّن | العدد | ملاحظة |
|---|---|---|
| خيوط pools | 21 | `WorkerPools.cc:119-133` |
| خيوط Drogon IO | 4 | `main.cc:321` (`DROGON_THREADS`) |
| `HeartbeatExecutor` | 1 | ChatWsController.cc:62 |
| جامع RSS | 1 | MetricsController.cc:57 |
| مشترك Redis (مفصول) | 1 | ChatWsController.cc:865 |
| **الإجمالي** | **≈28** | **≈14 خيط/ناة** |

**المشكلة管理中心:** `criticalPool` (`.cc:91`) يحمل **جميع** عمليات الكتابة: إنشاء/تحديث/حذف المنتجات (ProductController.cc:315,611,807)، إنشاء الطلبات وتغيير حالتها (OrderController.cc:147,442)، كل إجراءات الاجتماعي (SocialController.cc:139,195,354,374,533,588,732)، التModeration، `resetPassword` (AuthController.cc:667)، تسجيل الخروج والتحديث. **خيط واحد** ⟹ ~200-500 عملية كتابة/ثانية كحد أقصى بـ execSqlSync متزامن، وp99 ينفجر عند التحميل.

في المقابل `readPool` (`.cc:95`) = 3 خيوط للمقابلات/القوائم/البحث.

**`DB_CONNS=10`** (`docker-compose.yml:190`) يشاركه **21 خيط عامل**. كل `execSqlSync` يحجز اتصالاً؛ ~11 خيطاً تنتظر. مع `statement_timeout=30000` (`.env.example` / `main.cc:286`) استعلام واحد عالق يحبس اتصالاً 30 ثانية. حدّي DB hit +30s timeout = **قفلة رأس-صف**.

### 4.2 🔴 مكالمة Groq الحاجبة داخل `chatPool` — **عال**

```cpp
ChatWsController.cc:556-568   // داخل lambda مُدرجة في chatPool (.cc:543)
if (g_groq && !text.empty()) {
    services::ModerationResult mod = g_groq->moderate("رسالة", "", text, "ar", 5);  // libcurl متزامن، مهلة 5s
```
```cpp
ConversationController.cc:429-438  // داخل lambda مُدرجة في chatPool (.cc:423)
mod = g_groq->moderate("رسالة", "", text, "ar", 5);
```

`GroqService::moderate` → `HttpClient::postJson` → `curl_easy_perform` **متزامن** (HttpClient.cc:49) بمهلة 5-20 ثانية.

**الأثر:** `chatPool` (3-4 خيوط) يخدم **أيضاً** حفظ الرسائل ومزامنة ws. إذا تباطأ Groq، تفشل 3-4 رسائل متزامنة في-confidence بالتوازي، فتتكدّس كل الرسائل الواردة. بعد ~2048 رسالة (`CHAT_QUEUE_CAPACITY`) يبدأ `enqueue` بالرفض → `SERVER_BUSY` للعميل (`.cc:742-748`). **خادم الرسائل becomes غير متاح بسبب مزوّد محتوى خارجي.**

نفس النمط في `aiPool` (2-3 خيوط) لـ `ModerationController::check/groqChat/salesCoach/analyzeImagesCompat` (.cc:90,140,247,283).

**الإصلاح:** فصل `moderationPool` مستقل أو تنفيذ `moderate` بعد الحفظ (post-commit) مع تراجع moderation.

### 4.3 🔴 لا مسار استرداد للريلز المعلّقة — **حرج**

```cpp
ReelController.cc:356-360   // تعطّل Groq عند الإنشاء
isVisible = false;  publishStatus = "pending_moderation";
...
ReelController.cc:442-459  // إعادة محاولة واحدة بعد 5 ثوانٍ
drogon::app().getLoop()->runAfter(5.0, [...] {
    ::utils::WorkerPools::aiPool().enqueue([...]);   // ← القيمة المعادة مُهمَلة
});
```

**ثلاثة مواضع فشل متسلسلة:**
1. `aiPool` مشبع ⟹ `enqueue` يرجع `false` (`.cc:99`) والمهمة **تُسقَط بصمت** — الريل يبقى `is_visible=false` للأبد.
2. `g_groq` ما زال معطلاً ⟹ `providerFailed` ⟹ لا تحديث (`.cc:447`).
3.Groq يعمل لكن يُرجع `unsafe` ⟹ `moderation_status='rejected'` بلا سبب مُسجَّل.

**ولا يوجد مسار إنقاذ:** `AdminController.h:7-12` يغطي `products` فقط. `ReelController::getOneBlocking` (`.cc:474`) لا يقبل `HttpRequestPtr` — **لا يمكن للمالك رؤية ريله المعلّق حتى**. النتيجة: **محتوى تجاري مفقود نهائياً عند أي انقطاع لـ Groq.** نفس المشكلة في المنتجات موجودة لكن **مُعالَجة** عبر `pendingProducts`/`approveProduct`/`rejectProduct`.

### 4.4 🔴 سباق بيانات على `RedisCache::pool_` — **حرج**

```cpp
// Cache.cc:274-277 (كل عملية Redis)
if (!pool_) return false;
auto conn = pool_->conns->fetch();     // ← pool_ قراءة غير ذرّية// Cache.cc:239-243  (initPool، من خيط آخر)
available_.store(healthy);
if (!healthy) {
    std::lock_guard<std::mutex> lk(initMtx_);
    pool_.reset();                      // ← إبطال أثناء القراءة
}
```

`pool_` هو `std::shared_ptr<Pool>` **بلا حماية ذرّية**. عند انهيار Redis، `probe()` (.cc:262-270) يسمح لخيط واحد فقط via CAS على `lastProbeSec_` بـ `initPool()`، بينما **كل** خيوط pools الـ21 الأخرى تقرأ `pool_` بالتزامن. نافذة سباق: تحقّق `!pool_` ← ثم إبطال من خيط آخر ← ثم `pool_->conns` على `nullptr` ⟹ **SIGSEGV**.

**الإصلاح:** `std::shared_ptr<Pool> p = pool_;` (نسخة محلية) ثم `p->conns->fetch()`.

### 4.5 🔴 `stopAll` يتشارك موعداً واحداً — **عال**

```cpp
// WorkerPools.cc:136
const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(8);
cpuPool().stop(deadline);        // قد يستهلك 8s
criticalPool().stop(deadline);   // بقي 0s
...13 مجمعاً آخر ←0s
```

`AsyncWorker::stop` (.cc:58-61) يكسر الحلقة عند انتهاء الموعد؛ `.cc:63-75` يفصل الخيوط (detach) عند `activeStuck`. النتيجة: **آخر 14 مجمعاً تُفصل فوراً**، تُسقط `SHUTDOWN_DRAIN_SECONDS=5` المُعلَن في `docker-compose.yml:171`، وتُفقَد مهام دفع/طلب/محادثة قيد التنفيذ.

**الإصلاح:** ميزانية زمنية لكل مجمع = `max(2s, 8s/15)`.

### 4.6 🔴 Redis حاجب على خيوط حلقة Drogon — **عال**

```cpp
AuthController.cc:438   if (rateLimitedIp(ip, accountLimiter)) ...   // على خيط الحلقة!
AuthController.cc:732   if (rateLimitedIp(ip, pushLimiter)) ...      // على خيط الحلقة!
```

`rateLimitedIp` → `AuthRateLimiter::allow` (`.cc:26-38`) → `RedisCache::incrWithTtl` → `pool_->conns->fetch()` + `cmd::eval` + `conn.recv()` **متزامن على خيط حلقة Drogon**.

مع `socket_timeout=600ms` و`wait_timeout=500ms` (Cache.cc:177-178)، يمكن لكل نداء تجميد خيط الحلقة حتى **1.1 ثانية**. 4 خيوط IO × 4 مسارات/ثانية = **تعليق كامل للخادم**.

**الإصلاح:** نقل فحص المُحدِّد داخل `offloadResponse`.

### 4.7 ⚠ مهام الخلفية تزاحم نفس المجمعات — **عال**

| المهمة | الفترة | المجمع | المصدر | المخاطرة |
|---|---|---|---|---|
| `expireStaleRingingCalls` | 30s | `callPool` (1) | main.cc:354-357 | `UPDATE ... RETURNING` كامل كل30s |
| تنظيف `push_tokens` | 300s | `metricsPool` (1) | main.cc:346-352 | نفس مجمع `analyticsTrack` + `pruneStaleToken` (FcmService.cc:76) |
| تنظيف المحادثة والمصادقة | 300s | `chatPool`/`authPool` | main.cc:337-345 |Memory فقط |
| `sweepStaleUploadTmp` + `MediaCleanup::sweepExpired` | 600s | **`mediaPool` (2)** | main.cc:358-363 | **يتنافس مع رفع الملفات**؛ 300 صف × حذف نظام ملفات |
| تقليم+تجميع `analytics_events` | 21600s | **`analyticsPool` (1-2)** | main.cc:364-394 | **`INSERT...SELECT` + `ANALYZE`** على نفس مجمع `/analytics/overview` و`/ai/analytics/report` |
| `SocialController::markAllRead` | — | `criticalPool` (1) | SocialController.cc:386-390 | **40 دفعة × 5000 صف = 200,000 تحديث في طلب واحد، بلا تحديد معدّل** |

### 4.8 ⚠ الذاكرة

- `LruCache`: `perShardMax = 10000/16+50 = 675` مفتاح، `PER_SHARD_BYTES = 40MB/16 = 2.5MB` ⟹ **سقف 40MB** (Cache.cc:78-79). على حجز 1GB (docker-compose.yml:137) هذا **4%** — مقبول لكنه غير مُعلن.
- **الرفض الصامت >256KB** (Cache.cc:109-119): يُسقط الكاش ويُسجّل تحذيراً **مرة كل 60 ثانية فقط** (.cc:114-115). أي استجابة كبيرة تصبح永久 MISS بلا إنذار قابل للاكتشاف.
- 8000 اتصال WS افتراضي (`ChatWsController.h:64`) × ~2KB ≈ 16MB + مخازن Drogon. على حجز 1GB مخاطرة.
- `AiController::AiQuota` خريطة حتى 50000 مُدخل (AiController.cc:45).
- `RedisCache`: `REDIS_POOL_SIZE=16` (Cache.cc:209-215) — 16 اتصال بـ `redis-cli` + مشترك. على `maxmemory 448mb` (docker-compose.yml:60).

### 4.9 ⚠ WebSocket fanout عبر Redis — **متوسط**

- `ChatWsController::sendToUser` (.cc:821-828) ينشر على `ws_fanout` — لكن **قيمة `enqueue` مُهمَلة**: إذا كان `chatPool` مشبعاً، **تُفقد الرسالة بين النسخ بصمت**.
- المشترك (`.cc:865-873`) خيط مفصول يعيد الاتصال بتراجع أُسّي حتى 60s. أثناء الانقطاع: **صمت كامل عبر النسخ**.
- **دوبلكة للتسليم:** يُسلَّم محلياً (.cc:798-820) **ثم** يُنشر لـ Redis؛ `deliverRemoteFanout` (.cc:838) يتخطّى `processInstanceId` — صحيح. لكن `RedisCache::publish` لا يمكنه الفشل صامتاً إلا عبر النقطة أعلاه.
- **`HeartbeatExecutor::submit` (.cc:74): `if (queue_.size() >= 4) return;`** — إسقاط صامت. مع 8000 اتصال ونبضة كل 30s، لا تُغلق الاتصالات الخاملة أبداً ⟹ **نموّ موارد لا محدود**.

### 4.10 ⚠ تناسق الكاش

| الملاحظة | الموقع | الشدة |
|---|---|---|
| `AnalyticsController`: L1=60s لكن Redis=**300s** ⟹ TTL فعلي 60-300 حسب أي كاش يردّ | AnalyticsController.cc:223-224 | متوسط |
| `ProductController::list` يرسل `Cache-Control: public` حتى لـ `ownView` (منتجات مخفية!) | ProductController.cc:297 | متوسط |
| `AdminController::stats` يخزّن الجسم بـ `Json::writeString(Json::StreamWriterBuilder(), out)` (**pretty**) بينما الاستجابة الفعلية مضغوطة عبر `jsonResponse` ⟹ HIT ≠ MISS | AdminController.cc:74 مقابل .cc:71 | منخفض |
| `HealthController::probeResponse`: السطر 58 يكتب قيمة ميتة (`g_probe.at = now - 2s + 1ms` = منتهٍ) — لا حل لسباق الخيوط | HealthController.cc:58 | منخفض |
| مسار `/api/v1/reels/{id}` بدون عرض مالك + كاش تفصيلي `reel:<id>` | ReelController.cc:474-525 | متوسط |

### 4.11 ⚠ إعدادات غير متسقة

| الملف | `number_of_threads` | `client_max_body_size` | `log_level` |
|---|---|---|---|
| `config.json:4,7,9` | **4** | **16M** | **WARN** |
| `config.json.template:4,7,9` | **8** | **17M** | **INFO** |
| `Dockerfile:37` | يستخدم `config.json.template` ← الإنتاج يحصل على **8** | | |
| `main.cc:331` | يتجاوز إلى **17MB** بعد التحميل | 17M | |
| `main.cc:245-250` | `LOG_LEVEL` من البيئة يتجاوز | | |

`config.json` مُستثنى في `.gitignore:30` — لكن `Dockerfile:37,68` ينسخ القالب، فأي بناء إنتاجي يخرج بـ **8 خيوط** و**INFO**. **متوسط.**

### 4.12 ✅ سلّم التفريغ والاستClosure

- `RequestOffload.h:63-88` — `offloadResponse` مع `OnceResponder` (م.compare-and-swap) يمنع الاستجابة المزدوجة.
- `queueToLoopSafe` (.h:24-44) — يعود لاستدعاء مباشر إذا لم يكن `getLoop()` متاحاً.
- رفض التحميل ⟹ **503 + `Retry-After: 2`** (.h:88-93) — سلوك ممتاز.
- `AsyncWorker::stop` يفصل بدل التجميد (.cc:63-75).
- لا يوجد أي `execSqlSync` أو libcurl على خيط حلقة Drogon عدا استثناءَي `rateLimitedIp` (§4.6). ✓

---

## 5. الأخطاء ومعالجة الفشل

### 5.1 ✅ اتساق استجابات الخطأ

`{"error": "<snake_case_token>"}` عبر `utils::jsonResponse` في كل المتحكمات (`makeError` في RequestOffload.h:60-66). **استثناء وحيد:** `AuthController::me` (.cc:423) يعيد `out["error"] = "Account suspended"` — نص إنجليزي بمسافات. **منخفض.**

### 5.2 ✅ المعاملات (Transactions)

| العملية | المعاملة | ملاحظات |
|---|---|---|
| `OrderController::create` | `.cc:178-254` | `FOR UPDATE` على المنتج، خصم المخزون + إدراج الطلب ذرّياً، `SET LOCAL statement_timeout='30s'`، استرجاع عند `ON CONFLICT` |
| `OrderController::updateStatus` | `.cc:385-416` | `FOR UPDATE OF o`، استعادة المخزون عند الإلغاء (.cc:408-411)، `validTransition` (.cc:33-40) |
| `ConversationController::sendMessage` | `.cc:439-514` | `FOR UPDATE` على المحادثة، تسلسل `conversation_seq` |
| `ChatWsController` WS message | `.cc:569-643` | `SET LOCAL statement_timeout='8s'`، كشف تصادم `idempotency_key` (.cc:578-589) |
| `PaymentController::captureOrder` | `.cc:426-449` | تحقّق المبلغ/العملة/المرجع |
| `PaymentController::webhook` | `.cc:592-676` | `paypal_event_id` dedup |
| `AuthController::deleteAccount` | `.cc:453-465` | حذف متسلسل للتوكنات والهويات |
| `AuthController::resetPassword` | `.cc:702-720` | قفل `FOR UPDATE` + `attempts<5` + حذف كل refresh tokens |

**⚠ `ProductController::updateBlocking` (.cc:727-730, 749):** التحديثات المتعددة (بما فيها `is_visible`/`moderation_status`) **خارج معاملة**. الفشل الجزئي يُنتج منتجاً معدَّلاً جزئياً مع حالة إشراف قديمة. **متوسط.**

**⚠ `ReelController::createBlocking` (.cc:393-416):** الإدراج في معاملة، لكن **الع Enlightenment التلقائي في الخلفية (.cc:449, 453) خارج أي معاملة** ومع `WHERE id=$1` فقط (بلا `is_deleted=false`) — يمكنه إعادة نشر ريل محذوف. **متوسط.**

### 5.3 ⚠ Idempotency

| العملية | الأداة | الفجوة |
|---|---|---|
| WS chat | `idempotency_key` + `ON CONFLICT` + كشف تصادم | ✅ ممتاز — ChatWsController.cc:536-643 |
| REST chat | `idempotency_key` + `ON CONFLICT` | ✅ — ConversationController.cc:465-512 |
| Orders | `ON CONFLICT (buyer_id, idempotency_key) WHERE <> ''` | ⚠ **إذا أرسل العميل `idempotency_key` فارغاً لا تنطبق الفهرس الجزئي** ⟹ كل إعادة محاولة تُنتج طلباً جديداً ويخصم المخزون. OrderController.cc:156-162, 215 |
| PayPal capture | فحص `already_completed` | ⚠ بدون `FOR UPDATE` ⟹ سباق (§3.5) |
| PayPal webhook | `paypal_event_id` dedup | ⚠ نفس السباق |
| Admin approve/reject | **بلا idempotency** | ⚠ `POST .../approve` متكرر ⟹ `UPDATE` متكرر + إبطال كاش + `incrementProductVersion()` ⟹ **إبطال كاش للعالم كله**. AdminController.cc:198-204 |

### 5.4 ⚠ مسارات الفشل

- **Groq moderated-out:** منتج يُكتب `is_visible=false, moderation_status='pending'` (ProductController.cc:402-405, 415-419) — **سلوك fail-closed صحيح**.
- **`g_groq` منعدم تماماً** (`GROQ_API_KEY` فارغ): `moderate` تعيد `providerFailed` فوراً (GroqService.cc:134-138) → **كل المنتجات الجديدة تبقى `pending`**. مع `AdminController`：adminي فقط يمكنها اعتمادها. **مقبول لكن يجب توثيقه.**
- **Redis معطّل:** كل الحواجز الاحتياطية ترتد للمحلّي (AuthController.cc:37, MediaController.cc:52, ModerationController.cc:77) — سلوك سليم. لكن `reel view debounce` (ReelController.cc:733) و`analytics overview` (AnalyticsController.cc:74) يتحوّلان إلى `readPool` كامل بلا كاش. **متوسط.**
- **DB معطّل أثناء الإقلاع:** `newPgClient` لا ينتظر الاتصال؛ `g_db` غير فارغ لكن كل استعلام يفشل → `500` لا `503`. HealthController.ready يكتشفه (.cc:35-39) لكن `docker-compose.yml:222` يستخدم `/live` (بلا فحص DB) ⟹ **الحاوية «سليمة» رغم أن DB معطّل**. **متوسط.**

### 5.5 ⚫ حرائق السجلات

`ChatWsController::handleNewMessage` (.cc:644-649) يبتلع الاستثناء بصمت (بلا `LOG_ERROR` في فرع `catch (...)`). `SocialController::pushNotification` (.cc:128) يبتلع كل شيء. `FcmService::pruneStaleToken` (.cc:82). `main.cc:349-350, 395` مبتلعة بالكامل.

`ReelController::createBlocking` (.cc:442) **`runAfter` على `getLoop()` يُستدعى من خيط `criticalPool`** — لا يوجد تحقق من `drogon::app().isRunning()` قبل `runAfter` ⟹ إمكانية UB عند الإغلاق المتزامن. **متوسط.**

---

## 6. الكود الميت والمشاكل

### 6.1 💀 كود ميت مؤكد

| العنصر | الموقع | التفصيل |
|---|---|---|
| **`providerPool`** | `WorkerPools.h:18`, `WorkerPools.cc:22, 130, 148` | **مُعرَّف، مُشغَّل، مُوقَف — ولا يستقبل مهمة واحدة في كامل المشروع** (`grep` يؤكد 4 إشارات فقط، كلها تعريف/تشغيل). 2 خيوط + طابور 64 مُهدوران. |
| **آلية `uploads/tmp` بالكامل** | `main.cc:32-57`, `docker-entrypoint.sh:2, 11-15` | `MediaController::uploadBlocking` يكتب مباشرةً `f.saveAs(savePath)` إلى المسار النهائي (`.cc:194`). **لا يُكتب ملف `.part` أصلاً** ⟹ المنظّف يجتاز مجلداً فارغاً. Drogon يملأ `/tmp` الخاص به. |
| **فرع Cloudinary كاملاً** | `MediaCleanup.h:9, 15-24, 71`؛ `MediaCleanup.cc:10, 34-41, 137-166, 246-269, 505-540` | `main.cc:172-177` **يرفض الإقلاع** إذا `STORAGE_MODE != local`. إذاً `StorageKind::Cloudinary`, `cloudinaryPublicId()`, فرع `sweepExpired` السحابي، `hosts` Cloudinary في `isAllowedMediaUrl` — **كلها غير قابلة للوصول**. |
| `kMaxConnectionsDefault` | `ChatWsController.h:65` | غير مستخدم؛ يُ hardcode `8000` في السطر 64. |
| `hasRefreshFamilyColumn()` كاش | `AuthService.cc:750-771` | مُستخدَم (`.cc:776, 876, 911, 919, 963, 978`) ✓ حي. |
| `RedisCache::clearPool()` | `Cache.cc:250-256` | غير مستخدم خارج المدمر (`.cc:219`). |

### 6.2 🔁 منطق مكرّر

| التكرار | المواقع |
|---|---|
| **13 نسخة من `authHeader.rfind("Bearer ",0)==0 && verifyAccessToken`** | AuthController.cc:390,441,741,772؛ ProductController.cc:118,324,471,621,816؛ ReelController.cc:285,541,586,706؛ SocialController.cc:20-27؛ CallController.cc:94,215,263,301؛ ModerationController.cc:19-28؛ AiController.cc:23-29؛ AnalyticsController.cc:15-19؛ OrderController.cc:16-19,148,292,360,443؛ MediaController.cc:92-97,251-253 |
| **6 دوال `resolveDb()/dbClient()` متطابقة** | ProductController.cc:196؛ ReelController.cc:216؛ SocialController.cc:32-36؛ OrderController.cc:20-23؛ PaymentController.cc:31-34؛ ConversationController.cc:27-30 |
| **9 دوال `errorResp`/`err` متطابقة** | AuthController.cc:97-104؛ ConversationController.cc:31-37؛ OrderController.cc:24-29؛ PaymentController.cc:245-250؛ AnalyticsController.cc:20-22؛ SocialController.cc:132-137؛ ReelController.cc:165-172 |
| **`parseCents`/`centsToStr`** | PaymentController.cc:65-88 **و** OrderController.cc:66-89 (نسختان متطابقتان) |
| **`normalizePhone`** | AuthController.cc:117-133 **و** AuthService.cc:57-73 |
| **`escapeLike`** | ProductController.cc:21-25 **و** AiController.cc:33 |
| **`hostAllowed`/`isAllowedMediaUrl`** | ReelController.cc:68-115 **و** MediaCleanup.cc:463-535 |
| **`AiQuota`** | AiController.cc:38-71 **و** ModerationController.cc:29-83 (نسختان، حدود مختلفة: 60/2000/20 مقابل 60/200) |
| **تخطيط تحليل `is_banned`** | AdminController.cc:22-30؛ AuthService.cc:43-50؛ ChatWsController.cc:122-127؛ SocialController.cc:718-719؛ ReelController.cc:167 — 5 نسخ |

### 6.3 🧱 Endpoints وهمية / Contradictory

| Endpoint | الموقع | الحكم |
|---|---|---|
| `POST /api/v1/ai/vision/analyze` | AiController.cc:228 | **.stub كامل**: يستهلك حصة (`.cc:228`)، يطلب `image_base64`، ثم يعيد **503 ثابت** مع `model:"none"`, `availability:"disabled"`. صادق (لا يدّعي القدرة) لكن **يُحرق حصة المستخدم بـ 429/يوم مقابل لا شيء**. **متوسط** |
| `POST /api/v1/ai/analyze-images` | ModerationController.cc:280-316 | **المسمّى يكذب**: يُبلّغ `images_analyzed:false`, `images_inspected:false`, `scope:"text_only"` (.cc:310-313) — يمرّر **الوصف النصي فقط** إلى Groq. **العقد مضلِّل**整机 لو عميل Android يتوقّع فحصاً بصرياً. **متوسط** |
| `productAnalyze`, `productScore`, `rankedFeed`, `recommendations`, `priceRange` | AiController.cc:122, 132, 179, 227, 261 | درجات **heuristic** (`strlen/30`, `likes/1000`) تُعاد بـ **HTTP 200** كأنها نتائج AI. الموسومة `authoritative:false` (صادقة)، لكن التطبيق قد تعرضها كتقييم جودة. **متوسط** |

### 6.4 🧹 مسارات مكرّرة (API surface)

- `SocialController.h:11-12` (`/api/ai/following` + `/api/v1/users/following`)، `.h:13` + `.h:14`، `.h:15-16`، `.h:17-18`، `.h:20-21`، `.h:22-23`، `.h:25-26` — **7 أزواج مسارات بنفس المعالج**، يوسّع superfície بدون قيمة.
- `OrderController.h:9-10` — PATCH + POST لنفس العملية.
- `ChatWsController.h:34-36` — 3 مسارات WS لنفس الغرض.
- `ConversationController.h:13` — `/api/v1/messages` اسم مستعار لـ `/api/v1/conversations`.
- `ModerationController.h:10` — `/api/v1/ai/moderate-content` يستدعي `check()` (-> `ModerationController.cc:278`).
- `HealthController.h:6` — `/api/v1/health` يستدعي `ready()` (-> .cc:86).

### 6.5 📛 تسميات مضلِّلة

| الاسم | الواقع | الموقع |
|---|---|---|
| `ChatWsController::sendToUserOnLoop` | لا يضمن تشغيلاً على خيط — يتكرّر على `c->send()` مباشرة | ChatWsController.cc:878-895 |
| `ChatWsController::checkRateLimit` | **غير ساكنة** لكن تعمل على `shards_` ساكن | ChatWsController.h:75 / .cc:176 |
| `ModerationResult::generatedDescription` | يُعيد نفس `description` عند `providerFailed` | GroqService.cc:133 |
| `RedisCache::alive()` | يضبط `available_` **قبل** إعادة التهيئة | Cache.cc:233-243 |

### 6.6 🚫订单 لا يراعي الإشراف

```cpp
// OrderController.cc:181-188
auto prow = trx->execSqlSync(
    "SELECT id,merchant_id,title,price,currency,quantity,is_deleted "
    "FROM products WHERE id=$1 FOR UPDATE", productId);
```
لا يوجد `AND is_visible=true AND moderation_status='approved'` — **يمكن لأي مشترٍ طلب منتج مخفي أو مرفوض أو قيد الإشراف**. **متوسط.**

### 6.7 🚫 كتابة في `readPool`

`SocialController::addComment` (-> `addCommentBlocking`) مُدرجة في **`readPool`** (SocialController.cc:449) رغم أنها `INSERT` في `comments` + `notifications` + استدعاء Groq. **عال** — يُنشئ كتابة في مجمع المقابلات، و`readPool` له 3 خيوط فقط.

### 6.8 ⚠ JSON مبني بالنصوص`OrderController.cc:127` و `.cc:133-134` تبني `metadata_json` وبيانات FCM عبر **دمج نصوص** لا `Json::Value`. آمن today (`orderId` يمرّ `validOrderId`)، لكن هشّ: أي توسعة في مُعرّف الطلب تُنتج JSON معطوباً. **منخفض.**

### 6.9 📄 سكربت التحقق

`verify_backend.ps1` — جيد بنيوياً (يخسر على `LASTEXITCODE`، يرفض وجود `FATAL`، ينتظر الجاهزية). **لكنه لا يختبر أي مسار كتابة أو مصادقة أو صلاحية.** الاختبار الوحيد (`.ps1:63-72`) يحلب: قائمة عامة + تفصيل أول منتج. **متوسط** — لا يغطي:

- تسجيل/دخول/تحديث (لا يمكن اختبارfamily-revocation)
- `merchant_id`_other (فحص OID)
- حصة الرفع、私Mediat-拒 webhook PayPal
- مسارات 503-overload

### 6.10 ⚠ `docker-compose.yml` ازدواجية

`.loggin` (`.yml:126-130`) مكرَّر مرتين في خدمة nginx (`.yml:229-233` و `.yml:237-241`). في YAML **المفتاح الثاني يُلغي الأول** — لا خطأ وظيفي لكنه دليل على عدم المراجعة.

`MIMALLOC_ARENA_LIMIT: 8` (`.yml:206`) مع `docker-compose.yml:135` `cpus: "4.0"`/reservations `"2.0"`: على Oracle VM بنسختين الحجز2.0 يحدّ CPU فعلياً، لكن الحد الأعلى 4.0 يسمح بـ burst. **`MIMALLOC_ARENA_LIMIT=8`** يحدد ذاكرة mimalloc إلى ~8*Gensize — على حجز 1GB يمكن أن يكون ضاغطاً مع 28 خيطاً. **متوسط.**

---

## 7. أهم ١٠ إصلاحات مرتبة حسب الأولوية

### 🔴 1. IDOR في كاش عرض المالك — تجاوز تفويضCritico
**`ProductController.cc:474, 505, 601-603`**

المفتاح `product_own:<id>` لا يحتوي `uid`، ويُقرأ عند `.cc:505` لأي `hasAuth` — **قبل** فحص الملكية في `.cc:521`.

```cpp
// الإصلاح
const std::string ownerKey = "product_own:" + viewerUid + ":" + id;
```
أو — وهو الأدق — انقل فحص `ownerView` إلى ما **قبل** `serveCacheKey`، ولا تخدم كاش المالك إلا بعد إثبات الملكية:
```cpp
const bool isOwnerCandidate = hasAuth && !viewerUid.empty();
if (isOwnerCandidate) {
    // اقرأ من products أولاً لإثبات الملكية، ثم استخدم الكاش
}
```
يُسقط الاستغلال كلياً. **اختبار انحدار:** منتج `is_visible=false` لمالكه → طلب كاتب مُصادَق آخر ⟹ يجب404.

---

### 🔴 2. سباق بيانات `RedisCache::pool_` — انهيارSegment
**`Cache.cc:274-277, 236, 242`**

```cpp
// الحالي (سباق):
if (!pool_) return false;
auto conn = pool_->conns->fetch();

// الإصلاح:
std::shared_ptr<Pool> p = pool_;          // نسخة محلية تحافظ على الحياة
if (!p) return false;
auto conn = p->conns->fetch();
```
طُبِّق على `get` (.cc:271)، `set` (.cc:296)، `del` (.cc:321)، `incrWithTtl` (.cc:342)، `publish` (.cc:376). **اختبار:** إسقاط Redis تحت الحمل ومراقبة crashes + `redis_cache_available` في `/metrics`.

---

### 🔴 3. الريلز المعلّقة بلا مسار استرداد
**`ReelController.cc:356-360, 440-460` + `AdminController.h:7-12`**

```cpp
// 1) لا تُهمل نتيجة enqueue
const bool ok = ::utils::WorkerPools::aiPool().enqueue([...]{...});
if (!ok) LOG_ERROR << "reel-moderation: retry dropped (aiPool saturated) id=" << cid;

// 2) عدّل الاستعلام杠杆 para não publicar deletados
g_db->execSqlSync("UPDATE reels SET is_visible=true, moderation_status='approved' "
                 "WHERE id=$1 AND is_deleted=false AND moderation_status='pending'", cid);
```
**3)** أضف `GET /api/v1/admin/reels/pending`, `POST /api/v1/admin/reels/{id}/approve|reject` بنفس نمط المنتجات. **4)** أضف عرض مالك في `ReelController::getOne` (يتطلب تمرير `req`).

---

### 🟠 4. فصل الإشراف عن `chatPool` — استقلالية العطل
**`ChatWsController.cc:556-568`، `ConversationController.cc:429-438`**

```cpp
// بعد COMMIT وقبل التسليم — لا يمنع الحفظ بسبب مزوّد خارجي
auto trx = ...; /* الحفظ */ trx.reset();
services::ModerationResult mod;
if (g_groq && !text.empty()) {
    try { mod = g_groq->moderate(...); } catch (...) {}
}
if (!mod.providerFailed && !mod.isSafe) {
    // أعد تحذيراً للمستخدم: "under review" + إخفاء الرسالة
}
```
أو، إن كان الإشراف قبل الحفظ مطلوباً: مجمع جديد `moderationPool` بـ 2 خيط مستقل عن `chatPool`. **اختبار حمل:** Groq ببطء 5s + 50 رسالة/ثانية ⟹ يجب أن تبقى الكتابة أقل من 200ms p99.

---

### 🟠 5. ميزانية خيوط `criticalPool` + موعد استنزاف مشترك
**`WorkerPools.cc:87-118, 136`؛ `main.cc:321-329`**

```cpp
//1) ميزانية لكل مجمع في stopAll
const auto base = std::chrono::steady_clock::now();
size_t idx = 0;
auto stop = [&](AsyncWorker& w) {
    w.stop(base + std::chrono::seconds(2) + std::chrono::seconds(idx++ / 4));
};
```

```cpp
// 2)箱子 إعادة توزيع ذات أولوية للكتابة
//    على 2 vCPU: critical 2-3، read 2، chat 2، notif 2، والباقي 1
//    المجموع المستهدف ≤ 14 خيط عامل
```
**3)** في `docker-compose.yml`، اربط `CRITICAL_THREADS=3` و`READ_THREADS=2` و`NOTIF_THREADS=2` و`AI_THREADS=1`. **اختبار:** p99 للطلبات أثناء حمل 200 RPS + مراقبة `ghassanstore_worker_queue_depth{pool="critical"}` و cgroup throttling.

---

### 🟠 6. نقل محدِّدات Redis من خيوط حلقة Drogon
**`AuthController.cc:438, 732`**

```cpp
// deleteAccount
- if (rateLimitedIp(ip, accountLimiter)) { cb(tooManyRequests()); return; }
  std::string auth = req->getHeader("Authorization");   // تحقّق سريع (CPU فقط)
  ... // ثم داخل offloadResponse:
  if (rateLimitedIp(ip, accountLimiter)) return tooManyRequests();
```
نفس الشيء لـ `pushRegister` (.cc:732). **اختبار:** `hey -z 60s -c 50` على `/api/v1/auth/account` مع Redis بطيء (600ms) ⟹ قياس p99 على مسار غير متأثر.

---

### 🟠 7. فرض `is_banned` على كل مسارات الكتابة + إبطال رموز الوصول
**`ProductController.cc:321`، `ReelController.cc:282`، `SocialController.cc:455, 594`، `OrderController.cc:142`**

```cpp
// مُساعد مشترك في utils/AuthGuard.h
inline bool callerActive(const std::string& uid) {
    auto db = g_db; if (!db) return false;
    auto r = db->execSqlSync(
        "SELECT is_banned FROM merchants WHERE id=$1 AND is_banned=false", uid);
    return !r.empty();
}
```
واستخدمه في كل معالج كتابة. مع **إبطال رموز الوصول**: عمود `token_version` في `merchants` يُدرج في حمولة JWT كـ `ver`؛ `verifyAccessToken` يقارنه. الحظر يرفع `token_version` ⟹ كل الرموز القائمة تصبح غير صالحة فوراً.

---

### 🟠 8. عزل مهام الخلفية عن مجمعات الطلبات
**`main.cc:346-352, 358-363, 364-394`؛ `SocialController.cc:386-390`**

```cpp
// 1) مجمع housekeeping واحد (خيط 1، طابور 32) — main.cc
::utils::WorkerPools::housekeepingPool().enqueue(...);

// 2) markAllRead: دفعة واحدة + تحديد معدّل — SocialController.cc:386
if (!socialActionAllowed(me, "mark_all_read", 3, 300)) {429 }
db->execSqlSync("UPDATE notifications SET is_read=TRUE WHERE id IN ("
 "SELECT id FROM notifications WHERE user_id=$1 AND is_read=false LIMIT 5000)", me);

// 3) مرّر总收入 الإجمالي للصف بدل 40×5000
```

---

### 🟡 9. إغلاق سباق الدفع + idempotency في الإدارة
**`PaymentController.cc:430, 659-675`؛ `captureOrder` .cc:430-442؛ `AdminController.cc:198, 217`**

```cpp
// قفل الصف قبل الفحص
trx->execSqlSync("SET LOCAL statement_timeout='30s'");
trx->execSqlSync("SELECT id FROM subscriptions WHERE paypal_order_id=$1 "
                 "ORDER BY created_at DESC LIMIT 1 FOR UPDATE", orderId);
```
وفي الإدارة، اجعل الاعتماد/الرفض **idempotent حقيقياً**:
```cpp
auto upd = db->execSqlSync(
    "UPDATE products SET is_visible=true, moderation_status='approved' "
    "WHERE id=$1 AND is_deleted=false AND moderation_status<>'approved' RETURNING id", id);
if (upd.empty()) { /* أعِد نفس الحالة دون incrementProductVersion */ }
```

---

### 🟡 10. إزالة الكود الميت + توحيد TTL وإصلاح KASC
**`WorkerPools.h:18` + `WorkerPools.cc:22, 130, 148` (providerPool)؛ `main.cc:32-57` + `docker-entrypoint.sh:2, 11-15` (uploads/tmp)؛ `MediaCleanup.cc:10, 34-41, 246-269, 505-540` (Cloudinary)؛ `AnalyticsController.cc:223-224` (TTL)؛ `config.json` مقابل `config.json.template`**

1. **احذف `providerPool`** (15 → 14 مجمعاً، -2 خيوط).
2. **احذف آلية `uploads/tmp`** من `main.cc` و`docker-entrypoint.sh` (لا تُستخدم).
3. **احذف فرع Cloudinary** كاملاً (`StorageKind::Cloudinary`, `cloudinaryPublicId`, `kMaxPurgeAttempts` السحابي) — `main.cc:172-177` يمنع الوصول أصلاً.
4. **وحّد TTL**: `AnalyticsController.cc:223-224` → 60/60.
5. **وحّد إعدادات الخيوط**: اجعل `config.json.template` مطابقاً لـ `config.json` (4 خيوط)، أو اجعل الإنتاج ينسخ `config.json` حقيقياً.
6. **اجعل رفض الكاش >256KB مرصوداً**: `Cache.cc:110-118` — استبدل تحذير 60 ثانية بمقياس `ghassanstore_cache_reject_total`.
7. **نظّف `deliverRemoteFanout`** (`ChatWsController.cc:841-844`) — الفرع الثنائي بتنسيق قديم لم يُستخدم أبداً.
8. **عالج إسقاط نبضات WS**: `ChatWsController.cc:74` — عند امتلاء الطابور، نفّذ المهمة **تزامنياً** بدل `return` الصامت.