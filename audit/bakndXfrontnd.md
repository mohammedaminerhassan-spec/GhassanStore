# تقرير تدقيق التكامل بين تطبيق أندرويد وخادم Drogon — GhassanStore

**نطاق التحليل:** `app/src/main/java/com/example/data/**` و`core/{di,security,util}/**` مقابل `backend/src/controllers/**` على شجرة العمل الحالية (تعديلات غير مُودعة).
**تاريخ المراجعة:** 2026-10-18 · **نوع العمل:** تحليل فقط، دون أي تعديل.

---

## ١. مصفوفة العقود

### ١-١ `AiApiService` (Retrofit) — `app/.../data/ai/remote/AiApiService.kt`

| # | الدالة (file:line) | Method + Path | المسار في Drogون (file:line) | الحالة |
|---|---|---|---|---|
| 1 | `getHealth` (AiApiService.kt:7) | `GET api/v1/health` | HealthController.h:6 / HealthController.cc:85 | ✅ متطابق (غير مستدعى) |
| 2 | `moderateContentJson` (AiApiService.kt:9) | `POST api/v1/moderation/check` | ModerationController.h:7 / .cc:85 | ⚠️ متطابق المسار، ناقص الحقول (§3‑4) |
| 3 | `analyzeProduct` (AiApiService.kt:13) | `POST api/v1/ai/products/analyze` | AiController.h:6 / .cc:87 | ✅ متطابق |
| 4 | `getProductScore` (AiApiService.kt:17) | `GET api/v1/ai/product/{id}/score` | AiController.h:7 / .cc:127 | ⚠️ `product_id` لا يُعاد (منخفض) |
| 5 | `getRankedFeed` (AiApiService.kt:21) | `POST api/v1/ai/feed/ranked` | AiController.h:8 / .cc:134 | ⚠️ نقص ترتيب `product_ids` عند >200 |
| 6 | `sendRankingSignal` (AiApiService.kt:25) | `POST api/v1/ai/feed/signal` | AiController.h:9 / .cc:183 | ✅ متطابق (بقيم صفرية) |
| 7 | `search` (AiApiService.kt:29) | `POST api/v1/ai/search` | AiController.h:10 / .cc:189 | ✅ متطابق |
| 8 | `autocomplete` (AiApiService.kt:33) | `GET api/v1/ai/search/autocomplete` | AiController.h:11 / .cc:200 | ✅ متطابق |
| 9 | `getTrending` (AiApiService.kt:38) | `GET api/v1/ai/search/trending` | AiController.h:12 / .cc:201 | ✅ متطابق |
| 10 | `getRecommendations` (AiApiService.kt:42) | `POST api/v1/ai/recommendations` | AiController.h:13 / .cc:202 | ❌ **تعارض DTO حرج** (§3‑1) |
| 11 | `analyzeImage` (AiApiService.kt:46) | `POST api/v1/ai/vision/analyze` | AiController.h:14 / .cc:228 | ⚠️ 503 دائم عمداً (معالَج) |
| 12 | `getAnalyticsReport` (AiApiService.kt:50) | `GET api/v1/ai/analytics/report` | AiController.h:15 / .cc:229 | ✅ متطابق |
| 13 | `getDashboardOverview` (AiApiService.kt:54) | `GET api/v1/analytics/overview` | AnalyticsController.h:6 / .cc:50 | ✅ متطابق تماماً |
| 14 | `trackEvent` (AiApiService.kt:58) | `POST api/v1/ai/analytics/track` | AiController.h:16 / .cc:245 | ✅ متطابق |
| 15 | `getNotifications` (AiApiService.kt:62) | `GET api/v1/ai/notifications/{merchantId}` | SocialController.h:13 / .cc:319 | ⚠️ المعنى مختلف (§3‑6) |
| 16 | `getNotificationsList` (AiApiService.kt:66) | `GET api/v1/notifications` | SocialController.h:14 / .cc:343 | ✅ متطابق (غير مستدعى) |
| 17 | `markNotificationRead` (AiApiService.kt:68) | `POST api/v1/notifications/{id}/read` | SocialController.h:16 / .cc:353 | ✅ متطابق |
| 18 | `deleteNotification` (AiApiService.kt:72) | `DELETE api/v1/notifications/{id}` | SocialController.h:19 / .cc:731 | ✅ متطابق |
| 19 | `getConversations` (AiApiService.kt:76) | `GET api/v1/conversations` | ConversationController.h:8 / .cc:149 | ⚠️ بلا معاملات ترقيم |
| 20 | `getConversationMessages` (AiApiService.kt:78) | `GET api/v1/conversations/{id}/messages` | ConversationController.h:9 / .cc:245 | ⚠️ مسار `offset` المهجور |
| 21 | `uploadMedia` (AiApiService.kt:85) | `POST api/v1/media/upload?type=` | MediaController.h:7 / .cc:84 | ✅ متطابق |
| 22 | `sendConversationMessage` (AiApiService.kt:90) | `POST api/v1/conversations/{id}/messages` | ConversationController.h:10 / .cc:387 | ✅ متطابق |
| 23 | `markConversationRead` (AiApiService.kt:95) | `POST api/v1/conversations/{id}/read` | ConversationController.h:11 / .cc:565 | ✅ متطابق |
| 24 | `getOrCreateConversation` (AiApiService.kt:99) | `POST api/v1/conversations/{userId}` | ConversationController.h:12 / .cc:600 | ✅ متطابق |
| 25 | `initiateCall` (AiApiService.kt:103) | `POST api/v1/calls/initiate` | CallController.h:7 / .cc:70 | ❌ **تعارض DTO** (§3‑5) — غير مستدعى |
| 26 | `endCall` (AiApiService.kt:107) | `POST api/v1/calls/{callId}/end` | CallController.h:9 / .cc:253 | ⚠️ متطابق، كود ميت |
| 27 | `chatWithSalesCoach` (AiApiService.kt:112) | `POST api/v1/ai/salescoach/chat` | ModerationController.h:8 / .cc:135 | ✅ متطابق |
| 28 | `suggestPriceRange` (AiApiService.kt:116) | `POST api/v1/ai/products/price-range` | AiController.h:17 / .cc:261 | ✅ متطابق |
| 29 | `cancelSubscription` (AiApiService.kt:120) | `POST api/v1/payments/subscription/cancel` | PaymentController.h:10 / .cc:492 | ✅ متطابق |
| 30 | `getSubscriptionStatus` (AiApiService.kt:122) | `GET api/v1/payments/subscription/status` | PaymentController.h:9 / .cc:465 | ✅ متطابق |
| 31 | `createPayPalOrder` (AiApiService.kt:124) | `POST api/v1/payments/create-order` | PaymentController.h:7 / .cc:281 | ✅ متطابق |
| 32 | `capturePayPalOrder` (AiApiService.kt:128) | `POST api/v1/payments/capture-order` | PaymentController.h:8 / .cc:355 | ✅ متطابق |
| 33 | `markAllNotificationsRead` (AiApiService.kt:132) | `POST api/v1/notifications/read-all` | SocialController.h:18 / .cc:373 | ✅ متطابق |
| 34 | `getProducts` (AiApiService.kt:134) | `GET api/v1/products` | ProductController.h:7 / .cc:99 | ⚠️ `page` مُهمَل + استجابة ناقصة (§3‑3) |
| 35 | `createProductOnServer` (AiApiService.kt:143) | `POST api/v1/products` | ProductController.h:8 / .cc:314 | ⚠️ استجابة ناقصة (§3‑2) |
| 36 | `getProductById` (AiApiService.kt:147) | `GET api/v1/products/{id}` | ProductController.h:9 / .cc:455 | ✅ متطابق |
| 37 | `updateProductOnServer` (AiApiService.kt:151) | `PUT api/v1/products/{id}` | ProductController.h:10 / .cc:610 | ⚠️ رفض الروابط المحلية (§7) |
| 38 | `deleteProductOnServer` (AiApiService.kt:156) | `DELETE api/v1/products/{id}` | ProductController.h:11 / .cc:806 | ✅ متطابق |
| 39 | `getReels` (AiApiService.kt:160) | `GET api/v1/reels` | ReelController.h:7 / .cc:145 | ⚠️ `page` مُهمَل |
| 40 | `getReelById` (AiApiService.kt:167) | `GET api/v1/reels/{id}` | ReelController.h:9 / .cc:467 | ⚠️ لا رؤية للمالك (§9‑9) |
| 41 | `createReelOnServer` (AiApiService.kt:171) | `POST api/v1/reels` | ReelController.h:8 / .cc:275 | ❌ **تعارض DTO حرج** (§3‑2) |
| 42 | `verifyEmail` (AiApiService.kt:175) | `POST api/v1/auth/verify-email?email&code` | AuthController.h:18 / .cc:502 | ⚠️ `ok` لا يُعاد (§3‑7) |
| 43 | `getMerchants` (AiApiService.kt:180) | `GET api/v1/users` | SocialController.h:27 / .cc:675 | ✅ متطابق |
| 44 | `followUser` (AiApiService.kt:185) | `POST api/v1/users/follow` | SocialController.h:9 / .cc:138 | ⚠️ `following` غير مُعاد (§3‑8) |
| 45 | `unfollowUser` (AiApiService.kt:189) | `DELETE api/v1/users/follow/{followingId}` | SocialController.h:10 / .cc:194 | ✅ متطابق |
| 46 | `getReelComments` (AiApiService.kt:193) | `GET api/v1/reels/{id}/comments` | SocialController.h:22 / .cc:398 | ✅ متطابق |
| 47 | `addReelComment` (AiApiService.kt:199) | `POST api/v1/reels/{id}/comments` | SocialController.h:23 / .cc:448 | ✅ متطابق |
| 48 | `deleteReelComment` (AiApiService.kt:204) | `DELETE api/v1/reels/{reelId}/comments/{commentId}` | SocialController.h:24 / .cc:532 | ✅ متطابق |
| 49 | `likeReel` (AiApiService.kt:209) | `POST api/v1/reels/{id}/like` | SocialController.h:26 / .cc:587 | ✅ متطابق |
| 50 | `reportReelView` (AiApiService.kt:214) | `POST api/v1/reels/{id}/view` | ReelController.h:12 / .cc:696 | ⚠️ `OkResponseDto` بلا معنى |
| 51 | `deleteReelOnServer` (AiApiService.kt:218) | `DELETE api/v1/reels/{id}` | ReelController.h:10 / .cc:531 | ✅ متطابق |
| 52 | `updateReelDescription` (AiApiService.kt:222) | `PATCH api/v1/reels/{id}` | ReelController.h:11 / .cc:576 | ✅ متطابق |

### ١-٢ `AuthApiService` — `AiApiService/AuthApiService.kt:87‑131`

| الدالة (file:line) | Method + Path | Drogon (file:line) | الحالة |
|---|---|---|---|
| `login` (:88) | `POST api/v1/auth/login` | AuthController.h:8 / .cc:211 | ✅ |
| `register` (:90) | `POST api/v1/auth/register` | AuthController.h:9 / .cc:244 | ✅ |
| `googleLogin` (:92) | `POST api/v1/auth/google-login` | AuthController.h:10 / .cc:274 | ✅ |
| `facebookLogin` (:94) | `POST api/v1/auth/facebook-login` | AuthController.h:11 / .cc:298 | ⚠️ نوع الرمز (§9‑7) |
| `firebaseLogin` (:96) | `POST api/v1/auth/firebase-login` | AuthController.h:12 / .cc:324 | ✅ |
| `getMe` (:98) | `GET api/v1/auth/me` | AuthController.h:15 / .cc:387 | ✅ |
| `logout` (:100) | `POST api/v1/auth/logout` | AuthController.h:13 / .cc:354 | ✅ |
| `deleteAccount` (:105) | `DELETE api/v1/auth/account` | AuthController.h:16 / .cc:436 | ✅ |
| `checkEmailExists` (:107) | `GET api/v1/auth/check-email` | AuthController.h:17 / .cc:477 | ✅ |
| `registerPush` (:109) | `POST api/v1/auth/push/register` | AuthController.h:22 / .cc:730 | ✅ |
| `agoraToken` (:111) | `POST api/v1/agora/token` | AuthController.h:23 / .cc:768 | ✅ |
| `createCall` (:113) | `POST api/v1/calls/initiate` | CallController.h:7 / .cc:70 | ✅ (`callee_id`) |
| `respondCall` (:115) | `POST api/v1/calls/{id}/respond` | CallController.h:8 / .cc:198 | ✅ |
| `endCall` (:117) | `POST api/v1/calls/{id}/end` | CallController.h:9 / .cc:253 | ✅ |
| `callHistory` (:119) | `GET api/v1/calls/history` | CallController.h:10 / .cc:291 | ✅ |
| `refreshToken` (:121) | `POST api/v1/auth/refresh` | AuthController.h:14 / .cc:363 | ✅ |
| `requestPasswordReset` (:123) | `POST api/v1/auth/request-password-reset` | AuthController.h:19 / .cc:550 | ✅ |
| `verifyResetCode` (:125) | `POST api/v1/auth/verify-reset-code` | AuthController.h:20 / .cc:597 | ⚠️ `valid` يُعاد لا `message` |
| `resetPassword` (:127) | `POST api/v1/auth/reset-password` | AuthController.h:21 / .cc:652 | ✅ |
| `getSubscriptionStatus` (:129) | `GET api/v1/payments/subscription/status` | PaymentController.h:9 | ✅ (تكرار مع `PayPalApiService`) |

### ١-٣ `OrderApiService` / `PayPalApiService` / `AiContentModerationService`

| الدالة (file:line) | Method + Path | Drogon (file:line) | الحالة |
|---|---|---|---|
| `createOrder` (OrderApiService.kt:16) | `POST api/v1/orders` | OrderController.h:6 / .cc:142 | ✅ |
| `listOrders` (:18) | `GET api/v1/orders?role&limit&offset` | OrderController.h:7 / .cc:277 | ⚠️ `offset` مسار مهجور |
| `getOrder` (:24) | `GET api/v1/orders/{id}` | OrderController.h:8 / .cc:353 | ✅ |
| `updateStatus` (:26) | `PATCH api/v1/orders/{id}/status` | OrderController.h:9 / .cc:436 | ✅ |
| `updateStatusPost` (:31) | `POST api/v1/orders/{id}/status` | OrderController.h:10 / .cc:453 | ✅ (مكرّر) |
| `createOrder` (PayPalApiService.kt:14) | `POST api/v1/payments/create-order` | PaymentController.h:7 | ✅ |
| `captureOrder` (:16) | `POST api/v1/payments/capture-order` | PaymentController.h:8 | ✅ |
| `getSubscriptionStatus` (:18) | `GET api/v1/payments/subscription/status` | PaymentController.h:9 | ✅ |
| `cancelSubscription` (:20) | `POST api/v1/payments/subscription/cancel` | PaymentController.h:10 | ✅ |
| `getPlans` (:22) | `GET api/v1/payments/plans` | PaymentController.h:6 / .cc:260 | ⚠️ `price` نصي في الخادم (§3‑9) |
| `moderateContent` (AiContentModerationService.kt:9) | `POST api/v1/ai/moderate-content` | ModerationController.h:10 / .cc:277 | ⚠️ `is_safe=false` عند تعطّل المزوّد |
| `analyzeProductImages` (:11) | `POST api/v1/ai/analyze-images` | ModerationController.h:11 / .cc:280 | ✅ (نص فقط، موثَّق) |

---

## ٢. مسارات مفقودة أو زائدة

### ٢-١ نقاط نهاية في الخادم لا يستدعيها التطبيق إطلاقاً| Endpoint | file:line | الأثر |
|---|---|---|
| `GET /api/v1/health/live` | HealthController.h:7 / .cc:75 | فحوص بنية تحتية فقط |
| `GET /api/v1/health/ready` | HealthController.h:8 / .cc:80 | معرّفة في `PUBLIC_PATHS` (NetworkModule.kt:205) بلا استدعاء فعلي |
| `GET /metrics` | MetricsController.h:6 | مقيّسة داخلية |
| `GET /api/v1/messages` (legacy) | ConversationController.h:13 / .cc:663 | مسار قديم يُعيد `/conversations` |
| `GET /api/v1/users/following` و`/api/ai/following` | SocialController.h:11‑12 / .cc:234 | التطبيق يبني المتابعة محلياً (EngagementRepository.kt:76‑81) |
| `POST /api/ai/notifications/{id}/read` و`/api/ai/notifications/read-all` | SocialController.h:15,17 | نسخة legacy مكرّرة |
| `GET/POST /api/ai/reels/{id}/comments` و`POST /api/ai/reels/{id}/like` | SocialController.h:20,21,25 | نسخ legacy |
| `POST /api/v1/ai/groq/chat` | ModerationController.h:9 / .cc:242 | chat عام غير مستخدم (يستخدم التطبيق salescoach) |
| `POST /api/v1/payments/webhook` | PaymentController.h:11 / .cc:521 | اتصال من PayPal مباشرة (خارجي) |
| 6 مسارات `admin/*` | AdminController.h:7‑12 | لا توجد شاشة إدارة في التطبيق |
| `GET /api/v1/media/private/{1}` | MediaController.h:8 / .cc:250 | غير مستدعى صراحةً لكن **مطلوب ضمنياً** رابط `cdn_url` (§7) |

### ٢-٢ نقاط نهاية في التطبيق بلا مقابل في الخادم

| العميل (file:line) | الحالة |
|---|---|
| `AiApiService.getNotificationsList()` — `GET /api/v1/notifications` (AiApiService.kt:66) | موجود في الخادم لكنه غير مستدعى؛ التطبيق يستخدم المسار المربك `/api/v1/ai/notifications/{id}` بدلًا منه (RepositoryImpls.kt:166) |
| `PayPalApiService.getPlans()` (PayPalApiService.kt:22) | غير مستدعى |
| `AuthApiService.getSubscriptionStatus()` (AuthApiService.kt:129) | تكرار لـ `AiApiService.getSubscriptionStatus` |
| المفضلة والإعجابات وكيكرات البحث (`EngagementRepository.kt`) | **لا توجد أي نقطة نهاية مقابلة في الخادم** — بيانات محلية فقط؛ لا تُرسل `favorite` لـ `/ai/analytics/track` من مسار المفضلة |

### ٢-٣ معاملات مُعلَنة في Retrofit ويهملها الخادم

| المعامل | العميل | الخادم |
|---|---|---|
| `page` في قائمة المنتجات | AiApiService.kt:135 | ProductController.cc:107‑130 لا يقرأ `page` إطلاقاً |
| `page` في قائمة الريلز | AiApiService.kt:161 | ReelController.cc:153‑181 لا يقرأ `page` |
| `value` و`user_id` في إشارة الترتيب | AllAiDtos.kt:8‑9 | AiController.cc:187 يقرأ `signal_type/product_id/query/results_count/session_id` فقط |
| `sort_by/typo_correction/synonyms/lang` في البحث | SemanticSearchRepositoryImpl.kt:76‑79 | AiController.cc:190‑198 يتجاهلها |
| `currency/merchant_id` في تحليل المنتج | ProductAnalysisDto.kt:10,12 | AiController.cc:90‑92 يتجاهلهما |
| `uid` في رمز Agora | AuthApiService.kt:55 | AuthController.cc:785‑792 يولّد `uid` عشوائياً |
| `durationSeconds` في إنهاء المكالمة | ChatDtos.kt:169 | CallController.cc:272 يحتسب المدة من `accepted_at` |

---

## ٣. تعارضات DTO

### ٣-١ `RecommendationSectionDto.algorithm` مفقود في الخادم — **حرج**
- **العميل:** `AllAiDtos.kt:107‑113` — `algorithm: String` **بلا قيمة افتراضية** ⇒ حقل مطلوب في Moshi codegen.
- **الخادم:** `AiController.cc:222` يبني القسم الأول `RECOMMENDED_FOR_YOU` بالمفاتيح `type/title/subtitle/items` فقط، **دون `algorithm`**؛ القسم الثاني `TRENDING` يضعه في `AiController.cc:227`.
- **النتيجة:** عند امتلاء `category_interests` يرمي Moshi استثناء `JsonDataException`، ويلتقطه `catch (e: Exception)` في `RecommendationRepository.kt:40` ⇒ **تراجع صامت إلى توصيات محلية** بدل توصيات الخادم، بلا أي تسجيل.
- **الخطورة:** عالية.

### ٣-٢ `CreateReelResponseDto` / `CreateProductResponse` — خلط camelCase مع snake_case — **حرج**
- **العميل:** `CommonDtos.kt:53‑59` ‑ `moderationStatus: String` و`isVisible: Boolean = true` **بلا `@Json`**؛ و`AllAiDtos.kt:389‑392` ‑ `CreateProductResponse(id, title)` بلا `moderation_status/is_visible`.
- **الخادم:** `ReelController.cc:422‑423` يعيد `moderation_status` و`is_visible`؛ `ProductController.cc:443‑444` يعيد `moderation_status` و`is_visible`.
- **النتيجة:**
  - `ReelUploadWorker.kt:120` ‑ `body?.isVisible ?: true` ⇒ دائماً `true`. ريل处于Moderation pending (`ReelController.cc:357‑360` يخفّض `is_visible=false` عند تعطّل Groq) يُخزَّن محلياً كمنشور ويُحذف من صندوق الصادر (`ReelUploadWorker.kt:130`) ⇒ **لا إعادة محاولة ولا إشارة للمستخدم**.
  - `ProductStore.kt:142‑150` ‑ `if (resp.isSuccessful)` فقط ⇒ منتج `pending` يُحفظ ويُحتسب في `productsCount` (`:165`) ويظهر للتاجر كمنشور، بينما لا يظهر لأي مستخدم آخر لأن `ProductController.cc:121` يقيد العام بـ`is_visible=true AND moderation_status='approved'`.
- **الخطورة:** حرجة (سلامة بيانات + امتثال).

### ٣-٣ قائمة المنتجات ناقصة الحقول مقارنةً بـ DTO — **عالٍ**
- **العميل:** `ProductSyncDto` (`AllAiDtos.kt:332‑359`) يتوقع `description, images_uris, merchant_phone, latitude, longitude, address, commercial_zone, facebook_link, instagram_link, whatsapp_number, barcode_*, created_at`.
- **الخادم:** `ProductController.cc:198‑220` (دالة `buildArr`) يُصدِر فقط `id,title,price,currency,category,merchant_id,merchant_name,quantity,likes,rating,logo_uri,date_added`.
- **الأثر:** `ServerProductPagingSource.kt:39‑50` و`ProductStore.syncProductsFromServer` (`:357‑400`) يبنيان `ProductEntity`把这些 الحقول فارغة — subt园的 منتجات بلا معرض صور ولا موقع ولا باركود. والحقول الفارغة تُكتب فوق بيانات محلية صحيحة في فرع `else` (`ProductStore.kt:391‑400`) أي **|data-loss|=مFade**. (نفس الفجوة تسبق وجود `getProductById` التفصيلي).
- **الخطورة:** عالية.

### ٣-٤ استجابة الرقابة لا تحمل `evaluated/verdict` — **عالٍ**
- **العميل:** `AllAiDtos.kt:154‑160` ‑ `ContentModerationResponseDto(is_safe, reason, violations, generated_description, confidence_score=0.5f)`.
- **الخادم:** `ModerationController.cc:122‑133` ‑ `{evaluated, is_safe, verdict, reason, generated_description}`؛ عند `providerFailed` ⇒ `is_safe=false, verdict="unavailable"` (`:124‑126`).
- **الأثر:** العميل لا يرى `verdict`، فيعتبر عطل المزوّد «محتوى مخالف»:
  - `ShopAiCoachController.kt:30‑34` و`:59‑63` ⇒ `Rejected` وقت **منع نشر منتج سليم**.
  - `ContentModerationRepositoryImpl.kt:29` ينقل `is_safe=false` بلا تمييز.
  - `confidence_score` و`violations` غير مُعادين ⇒ قيم افتراضية مُلفّقة (`0.5f`).
- **الخطورة:** عالية.

### ٣-٥ `initiateCall` يرسل `receiverId` بدل `callee_id` — **عالٍ (كود ميت)**
- **العميل:** `ChatDtos.kt:124‑127` ‑ `{receiverId, callType}`؛ مستدعى من `AiApiService.kt:103`.
- **الخادم:** `CallController.cc:79‑87` يقرأ `callee_id` / `calleeId` / `call_type` / `callType` فقط ⇒ `calleeId` فارغ ⇒ `400 invalid_callee_id` (`:106‑109`).
- **ملاحظة تخفّي:** لا يوجد أي استدعاء لـ `initiateCall`؛ المسار الحي هو `AuthApiService.createCall` بـ `CallCreateRequestDto(callee_id, call_type)` (`AuthApiService.kt:113`, مستدعى من `CallRepository.kt:25`). لذا الخطر **كامن** لا نشط.
- **الخطورة:** متوسطة عملياً / عالية كمخاطرة تصميم.

### ٣-٦ `/ai/notifications/{id}` يُعامَل كـ«قائمة» لا كـ«معرّف» — **متوسط**
- **العميل:** `AiApiService.kt:61‑64` ‑ `getNotifications(merchantId)`؛ يُستدعى بـ`user.id` من `RepositoryImpls.kt:166` و`NotificationIntelligenceRepository.kt:16`.
- **الخادم:** `SocialController.cc:333‑336` يفرض `id == me` وإلا `403`، ثم `:341` **يتجاهل `id` تمامًا** ويعيد قائمة إشعارات المستدعي.
- **الأثر:** يعمل侥幸 فقط لأن الاستدعاء يمرّر معرّف المستخدم نفسه؛ أي استخدام ثانٍ (إدارة تقارير تاجر آخر) يفشل بـ403 ثم يتراجع صامتًا إلى إشعارات محلية (`NotificationIntelligenceRepository.kt:33`).
- **الخطورة:** متوسطة.

### ٣-٧ `/auth/verify-email` لا يعيد `ok` — **متوسط**
- **العميل:** `CommonDtos.kt:47‑51` ‑ `VerifyEmailResponseDto(ok=false, message, verified)`؛ الاستدعاء `AiApiService.kt:174‑178` بـ`?email=&code=` (بلا جسم).
- **الخادم:** `AuthController.cc:505‑506` يقرأ الجسم ثم يسقط إلى `getParameter`؛ عند النجاح `:545` يعيد `{verified:true}` فقط ⇒ `ok` يبقى `false` و`message` فارغًا. المسار البديل (إعادة إرسال الرمز بلا `code`) يعيد `{message}` فقط (`:524`).
- **الخطورة:** متوسطة (سلوك واجهة مضلِّل).

### ٣-٨ `follow` لا يعيد `following` — **متوسط**
- **العميل:** `CommonDtos.kt:24‑28` ‑ `FollowResponseDto(ok, following=true, message)`.
- **الخادم:** `SocialController.cc:185‑186` ‑ `{ok, already_following}`.
- **الأثر:** `following` دائم `true`؛ لا يمكن للتطبيق تمييز «متابعة جديدة» عن «متابعة مكرّرة» (سلوك متطابق، لكن الحقل زائد).
- **الخطورة:** منخفضة.

### ٣-٩ `plans.price` نصي في الخادم و`Double` في العميل — **متوسط**
- **العميل:** `AllAiDtos.kt:299‑306` ‑ `SubscriptionPlan(id,name,price: Double, currency, interval, features)`.
- **الخادم:** `PaymentController.cc:272` ‑ `p["price"] = price` **نص** (`"49.00"`)، مُتحقَّق منه كسلسلة رقمية في `:265‑271`.
- **الأثر:** `JsonDataException` عند تحليل `SubscriptionPlansResponse` ⇒Plans غير قابلة للعرض.
- **الخطورة:** متوسطة (الوظيفة غير مستخدمة حالياً).

### ٣-١٠ حقول موجودة في الخادم ومُهمَلة في العميل (انحدار صامت)

| الحقل | الخادم (file:line) | العميل |
|---|---|---|
| `next_cursor` للمحادثات | ConversationController.cc:368‑374 | `MessagesListResponseDto` (ChatDtos.kt:80‑83) لا يحتويه |
| `X-Next-Cursor` للمحادثات | ConversationController.cc:239‑240 | `getConversations()` بلا معاملات (AiApiService.kt:76) |
| `nextCursor` للطلبات | OrderController.cc:336 | `OrdersListResponse` (OrderDtos.kt:31‑34) لا يحتويه |
| `views_count/deduped` | ReelController.cc:754‑757 | `reportReelView` → `OkResponseDto` (AiApiService.kt:216) |
| `last_read_seq` | ConversationController.cc:595 | `ConversationReadDto` (CommonDtos.kt:72‑77) |
| `authoritative/availability/model` | AiController.cc:122, :179, :244 | `ProductAnalysisResponseDto` (ProductAnalysisDto.kt:15‑34) لا تقرأها |
| `cover_uri/is_verified/has_subscription/is_banned` | AuthController.cc:418‑421 | `UserDto` (AuthApiService.kt:14‑25) لا تقرأها |
| `metrics`/`redis_required` | HealthController.cc:43 | `HealthResponseDto` (CommonDtos.kt:17‑22) |

### ٣-١١ تعارضات نمط التسمية والتاريخ/الوقت

| الحالة | العميل | الخادم | الخطورة |
|---|---|---|---|
| `createdAt` في الرسائل يُعاد رقماً (ms) | `ApiMessageDto.createdAt: String @FlexibleString` (ChatDtos.kt:60) + محوّل `FlexibleMoshiAdapters.kt:9‑21` | `ConversationController.cc:356` ‑ `Json::Int64` | متوسطة (مُعالَجة) |
| `time` في المحادثات نص رقمي | `ConversationResponseDto.time: String` (ChatDtos.kt:41) | `ConversationController.cc:226` ‑ `std::to_string(last_message_at)` | منخفضة |
| `created_at` للريلز نص | `ReelSyncDto.createdAt: String` (AllAiDtos.kt:375) | `ReelController.cc:59` | سليمة |
| `current_period_end` نص | `SubscriptionStatusResponse` (AllAiDtos.kt:292) | `PaymentController.cc:481` | سليمة |
| `score` بمقياسين | `ProductScoreDto(score, overall_score)` (CommonDtos.kt:66‑70) | `AiController.cc:132` ‑ `score` (0..1) و`overall_score` (0..100) | متوسطة (غموض وحدات) |
| تعداد التقييم `rating: Float` | `ProductSyncDto.rating: Float` (AllAiDtos.kt:353) | `ProductController.cc:214` ‑ `as<double>` | منخفضة |
| `ConversationReadDto.count` = `unreadCount + unread_count` | CommonDtos.kt:76 | الخادم يعيد `unreadCount` فقط (ConversationController.cc:594) | منخفضة (تعارض تراكمي محتمل) |

---

## ٤. المصادقة والرموز

### ٤-١ تدفق الدخول (سليم)
`AuthStore.performEmailPasswordLogin` (`AuthStore.kt:43‑69`) ⇒ `POST /auth/login` بـ`{identifier,password}` ⇒ `LoginResponseDto(token, refresh_token, user)` ⇒ `applySession` (`AuthStore.kt:148‑198`) يكتب في `EncryptedSharedPreferences` عبر `SecureStorage` بمخطط `AES256_SIV` للمفاتيح و`AES256_GCM` للقيم (`SecureStorage.kt:62‑73`). `googleLogin`/`firebaseLogin` تمرّان بنفس `LoginResponseDto` وتُخزَّنان بنفس المسار.

### ٤-٢ التخزين
- `SecureStorage.putString` (:85‑103) يرفض الحفظ في الذاكرة فقط للمفاتيح الحرجة (`AUTH_TOKEN`, `REFRESH_TOKEN`, `USER_ID`, `PIN_HASH`, `ENCRYPTION_KEY`) ويرمي استثناءً ⇒ سلوك fail-closed سليم.
- ⚠️ **متوسط:** عند تعطّر التخزين المؤمَّن، `getStringSafe` (:104‑122) **يعود إلى `uiPrefs` غير المشفَّر** (السطر 117‑119). المفتاح `AUTH_TOKEN` غير مُدرج في `UI_ONLY_KEYS` (`SecureStorage.kt:279‑293`) لكن مسار التراجع لا يستثنيه ⇒ احتمال تسريب رمز الوصول إلى `ghassanstore_ui_prefs`plaintext.
- ⚠️ **متوسط:** `TokenStore.init(context)` في `TokenStore.kt:5‑6` جسمه فارغ؛ الربط يتم في `GhassanStoreApplication.kt:93` ⇒ قبل `onCreate` يكون `getToken()` فارغاً (مقبول، لكن `TokenStore` زائد عن الحاجة أصلاً).

### ٤-٣ ترويسة `Authorization`
- المُعرِّف `NetworkModule.kt:234‑261` يضيف `Bearer` تلقائياً لكل طلب **غير عام** على **مضيف أول-party** فقط (`isFirstPartyHost` :266‑278). المسارات العامة مُعلَنة في :191‑206.
- `refresh_client` منفصل بلا مُعرِّف (:85‑90) ولا مُسجِّل ⇒ لا تسريب في السجلات. `HttpLoggingInterceptor` في وضع `HEADERS` مع `redactHeader("Authorization")` (:219‑222) ⇒ لا تُسجَّل الرموز إطلاقاً.
- **ملاحظة أمنية إيجابية:** `MediaController::downloadPrivate` لا يعيد الرابط على القرص، بل `X-Accel-Redirect` (`MediaController.cc:292`)، وnginx يمنع `/uploads/private/` و`/uploads/` بـ404 (`nginx.conf:93‑98`)، و`/internal_private_media/` معلَّم `internal` (:99‑101). التصميم سليم.

### ٤-٤ تدفّق التحديث (refresh)
`OkHttpClient.authenticator` (`NetworkModule.kt:93‑138`) + `performRefresh` (:139‑181) ⇒ `POST /api/v1/auth/refresh` بـ`{"refresh_token": …}` — يطابق `AuthController.cc:363‑386` الذي يقبل `refresh_token` أو `refreshToken` ويعيد `token` + `access_token` + `refresh_token` (‎:376‑378)، والمطابقة في :168‑176 تقرأ `token` أولاً. أقفال `ReentrantLock` + `RefreshFailFast` (‎:36‑49) تمنع عاصفة التحديث. **سليم.**
- ⚠️ **متوسط:** حدّ المحاولات `responseCount >= 2` (:99) يُعيد الطلب مرة واحدة فقط؛ ومع `retryOnConnectionFailure(true)` (:227) قد يتكرر الفشل على 401 من专业 مرجعية.

### ٤-٥ تسريب محتمل في السجلّات
- `SecureStorage.kt:95,98` يسجّل **المفتاح** لا القيمة ⇒ سليم.
- `AuthStore.kt:167,340` يسجّل رسالة الاستثناء فقط ⇒ سليم.
- **منخفض:** `DemoConfig.TOKEN = "demo-offline-token"` ثابت مُصرَّف في نسخة الإصدار (`DemoConfig.kt:5`)، والحارس `ENABLED=false` (:4,:7) يمنع الاستخدام فقط.

---

## ٥. إعدادات الشبكة

### ٥-١ `BASE_URL`
| النوع | القيمة | file:line |
|---|---|---|
| release | `https://api.ghassanstore.ma/` (افتراضي) | app/build.gradle.kts:97‑98 |
| debug | `http://10.0.2.2:8088/` (افتراضي) | app/build.gradle.kts:103‑104 |
| ترويسة لكل طلب | `X-App-Version`, `X-Platform`, `X-Correlation-ID` | NetworkModule.kt:242‑246 |
| ترويسة نفق | `ngrok-skip-browser-warning` (debug فقط) | NetworkModule.kt:154, 245 |

- `provideRetrofit` يضيف `/` عند الحاجة (:299) ⇒ لا انهيار في `baseUrl`.
- **حماية الإنتاج:** `build.gradle.kts:222‑245` يرفض بناءً بإصدار نفق أو `localhost/10.0.2.2/192.168.*` إلا مع `-PALLOW_TUNNEL_RELEASE=true` ⇒ ممتاز.

### ٥-٢ نصوص صريحة (Cleartext)
- `AndroidManifest.xml:52` ‑ `usesCleartextTraffic="false"`؛ `network_security_config.xml:4` و`:10` ‑ `cleartextTrafficPermitted="false"`.
- نسخة debug تُلغي ذلك لـ`10.0.2.2 / localhost / 127.0.0.1 / 192.168.1.134 / 192.168.1.102` فقط (`app/src/debug/res/xml/network_security_config.xml:25‑31`).
- ⚠️ **متوسط — عدم تطابق:** `isFirstPartyHost` (`NetworkModule.kt:272`) يعتبر **أي** `192.168.*` أو `10.*` مضيفاً موثوقاً فيُرسل إليه الرمز، لكن قائمة NSC لا تسمح إلا بعنوانين. أي عنوان شبكة محلية آخر أو نطاق ngrok عبر `http` يفشل الاتصال (لا يصل الرمز، لكنه يفشل صامتاً). كما أن ملف debug يثق بشهادات المستخدم (`:6,:21`) — مقبول في التطوير فقط.

### ٥-٣ المهلات وإعادة المحاولة
- العميل (`NetworkModule.kt:224‑232`): connect 10s، read 30s، write 30s، `retryOnConnectionFailure(true)`، `maxRequests=96`، `maxRequestsPerHost=24`، `ConnectionPool(20,5min)`.
- تعديل لكل الرفع: connect 60s / read 180s / write 180s (:251‑259) — يتجاوز30s الافتراضي.
- `ws_client` (:282‑291): connect 15s، `readTimeout(0)`، `pingInterval(25s)`.
- `refresh_client` (:85‑90): 15s/15s/15s.
- **منخفض:** لا يوجد `retryOnConnectionFailure` مخصّص ولا إعادة محاولة دلالية (idempotency) على مستوى المستودعات؛ الاعتماد على `idempotency_key` في الرسائل والطلبات فقط.

### ٥-٤ تثبيت الشهادات (Certificate Pinning)
- `CERT_PINS` يأتي من متغيّر بيئة/خاصية فقط، وقيمته الافتراضية **فارغة** (`build.gradle.kts:40‑42`، و`buildConfigField` في :54).
- `CertPinning.build()` (`NetworkModule.kt:54‑66`) يُعيد `null` عند الفراغ ⇒ **التثبيت معطَّل افتراضياً**؛ ويكتفي البناء بتحذير (`build.gradle.kts:255‑257`).
- عند التفعيل يُطبَّق على ثلاثة عملاء:رئيسي (:263)، refresh (:89)، WS (:289)، وCoil (`GhassanStoreApplication.kt:37`) ⇒ تغطية جيدة إن ضُبطت.
- **الخطورة:** متوسطة — لا يوجد تثبيت افتراضي، مع تحذير فقط في سجل البناء.

### ٥-٥ حدود Nginx المؤثرة على التطبيق
| القاعدة | file:line | الأثر على العميل |
|---|---|---|
| `limit_req zone=api burst=100 nodelay` | nginx.conf:158 | 429 عند تزامن عالٍ |
| `limit_req zone=ai burst=30 nodelay` على `/api/v1/ai/` | nginx.conf:197‑198 | 429 على `trackEvent`/`autocomplete` المتكرر |
| `proxy_cache_bypass $http_authorization` | nginx.conf:172‑173 | التطبيق **دائماً** يرسل `Authorization` للقوائم ⇒ **تعطّل تخزين nginx المؤقت عملياً** |
| `client_max_body_size 17M` للرفع | nginx.conf:207؛ main.cc:331‑332 | متسق مع حدّ 16 MiB في `MediaController.cc:130‑131` |

---

## ٦. WebSocket

### ٦-١ المسار والمصافحة
| العميل | الخادم |
|---|---|
| `ChatViewModel.kt:155‑161` ⇒ `wss://…/api/v1/ws/chat` | `ChatWsController.h:34` |
| `CallSignaling.kt:56‑60` ⇒ `wss://…/v1/ws` | `ChatWsController.h:35` |
| ترويسة `Authorization: Bearer` عند المصافحة | `ChatWsController.cc:238‑245` |
| `ws_client`: `pingInterval(25s)`، `readTimeout(0)` | نبض خادم كل 30s (`ChatWsController.h:71`، ‎.cc:211‑234)، إغلاق بعد خمول 300s (`ChatWsController.h:72`) |

> ⚠️ **متوسط:** يوجد **اتصال WebSocket منفصل لكل مستخدم** (دردشة على `/api/v1/ws/chat` ومكالمات على `/v1/ws`) ⇒ مضاعفة عدد الاتصالات وتفعيل مسار `Redis` لكل رسالة (`ChatWsController.cc:821‑828`) لكل اتصال. الخادم يدعم عدة اتصالات/مستخدم (`conns[userId]` مجموعة، ‎.cc:267)، فالتяхي ممكن لكنه مكلف.

### ٦-٢ صيغ الرسائل — متطابقة- صادر: `new_message` ‎(ChatWsController.cc:672‑698 / ConversationController.cc:516‑537) — يوفّر المفاتيح المزدوجة `conversation_id`+`conversationId`، `sender_id`+`senderId`، `message_type`+`messageType`، `media_url`+`mediaUrl`، `created_at`+`createdAt`، `conversation_seq`؛ المستقبِل `ChatWebSocketClient.parseMessage` (`:372‑407`) يقرأ الاثنين ⇒ متوافق.
- `typing` ‎(.cc:371‑382) ⇒ `ChatWsClient.kt:162‑167` متوافق.
- `subscribe/unsubscribe/mark_read` + `*_ack` ‎(.cc:410‑441) ⇒ `ChatWebSocketClient.kt:193‑197` متوافق.
- `ping/pong` ‎(.cc:351‑355) ⇒ `ChatWebSocketClient.kt:198‑200` متوافق.
- `signal` ‎(.cc:446‑483) ⇒ `ChatWebSocketClient.kt:179‑189` **مستقبل فقط**؛ لا يوجد في التطبيق أي إرسال لـ `targetUserId` (العمود الصوتي/المرئي عبر Agora: `AgoraCallManager.kt:79`). ⇒ مسار `signal` **ميت فعلياً** في التكامل الحالي.
- أحداث المكالمات `call_incoming/call_accepted/call_declined/call_ended/call_missed` ‎(`CallController.cc:60‑66, 171‑185, 240‑244, 277‑282`) ⇒ يعالجها `CallSignaling.handleMessage` (`:105‑142`) على اتصال `/v1/ws`. لكن `ChatWebSocketClient.onMessage` (`:155‑209`) **لا يعرف** هذه الأنواع، فإن وصلته ستُهمَل بصمت.

### ٦-٣ معالجات ميتة / أحداث ميتة

| الحدث | المرسِل | الحالة | file:line |
|---|---|---|---|
| `msg_ack` | الخادم ‎(ChatWsController.cc:664‑671) | **لا يُعالَج في العميل** ⇒ لا تبديل معرّف محلي بمعرّف خادمي | ChatWebSocketClient.kt:155‑209 |
| `type:"connected"` | الخادم ‎(.cc:289‑292) | غير مُعالَج (العميل يولّد `Connected` من `onOpen`) | ChatWebSocketClient.kt:128‑150 |
| `error` بـ`code/reason` أو `message` | الخادم ‎(.cc:560‑566, 582‑588, 742‑748) | العميل يقرأ `error` فقط ⇒ تظهر "Unknown error" | ChatWebSocketClient.kt:190‑192 |
| `user_online` / `user_offline` | **لا يُرسَلان أبداً** | معالجان فارغان | ChatWebSocketClient.kt:173‑178؛ ChatViewModel.kt:125‑126 |
| `LIVE_EVENT` | **لا يُرسَل أبداً** (تحقّق: لا وجود في `backend/src`) | معالج في العميل | ChatWebSocketClient.kt:201‑208 |
| `is_online` في `conversations` | يُقرأ ‎(ConversationController.cc:179) | لا يُكتب أبداً ⇒ دائماً `false` | — |

### ٦-٤ إعادة الاتصال
`ChatWebSocketClient.scheduleReconnect/calculateBackoff` (`:342‑359`)rafter-contact backoff أُسّي حتى30s + عشوائية، مع `generation` لمنع سباق الأجيال (:89, :121, :349) وإعادة اشتراك المحادثات (:135‑143) واستدعاء `onReconnected` (:144‑149) ⇒ **تصميم سليم**.
`CallSignaling.scheduleReconnect` (`:93‑102`) حتى 15s ⇒ سليم.
⚠️ `ChatWsClient` لا تتعامل مع انتهاء صلاحية الرمز على WS: عند `401`/كود `4401` (:218‑232) يُطلق `AuthExpired` ويتوقف بلا محاولة تحديث الرمز ⇒ WS يظل منفصلاً بعد انتهاء `access_token` حتى إعادة تشغيل الشاشة. **متوسط.**

---

## ٧. الوسائط والرفع

### ٧-١ نقطة الرفع
| الجانب | التفصيل |
|---|---|
| نقطة النهاية | `POST /api/v1/media/upload` — MediaController.h:7 / .cc:84 |
| اسم الجزء (multipart) | `MultipartBody.Part.createFormData("file", …)` — MediaStore.kt:39 ⇒ الخادم لا يقرأ الاسم (يقرأ كل الملفات) ⇒ متوافق |
| معامل `type` | `product` \| `private` فقط — MediaController.cc:139‑142؛ العميل: `MediaStore.kt:40` |
| الحد الأقصى | 16 MiB للملف، 17 MiB سلكياً — MediaController.cc:111, :130‑131؛ main.cc:331؛ nginx.conf:207 |
| حصص | 30 عملية/دقيقة (`:54‑55`) + `UPLOAD_DAILY_QUOTA_MB` (`:56‑62`, `:179‑184`) |
| الردّ | `{cdn_url, url, file_name, byte_size, file_size, mime_type, is_private}` — MediaController.cc:241‑248 |
| DTO العميل | `MediaUploadResponseDto(cdn_url)` — ChatDtos.kt:172‑174 ⇒ تُهمل `file_size`/`mime_type` |

### ٧-٢ `CDN_BASE_URL` مقابل عرض الصور — **عالٍ**
- الخادم يبني الرابط من `CDN_BASE_URL` وإلا `BASE_URL` (`MediaCleanup.cc:88‑110`)، والامتدادات الثابتة `/uploads/products/` و`/api/v1/media/private/` (`MediaCleanup.cc:14‑15`).
- `MediaUtils.resolveMediaUrl` (`MediaUtils.kt:5‑9`) **يلصق `BuildConfig.BASE_URL` بأي مسار نسبي**.
- ثلاث حالات:
  1. `CDN_BASE_URL=https://cdn.example/` ⇒ الخادم يعيد روابط CDN، والتطبيق يقبلها كما هي ⇒ سليم.
  2. `CDN_BASE_URL` فارغ و`BASE_URL=https://api.ghassanstore.ma/` ⇒ `https://api.ghassanstore.ma/uploads/products/x.jpg` ⇒ nginx يخدمها (`nginx.conf:79‑92`) ⇒ سليم.
  3. `CDN_BASE_URL` و`BASE_URL` فارغان ⇒ الخادم يعيد `/uploads/products/x.jpg`؛ `MediaStore.uploadToCdn` (:59) يقبله، لكن `MediaCleanup::isAllowedMediaUrl` يقبله أيضاً، بينما العرض محلي ⇒ **URL نسبي يُخزَّن في Room ويصبح غير قابل للتحميل**.
- ⚠️ **عالٍ:** استبدال `CDN_BASE_URL` بمضيف لا يطابق `BuildConfig.BASE_URL` يكسر العرض بصمت، لأن `resolveMediaUrl` لا يعيد كتابة روابط `http(s)`Absolute ولا يتحقق من المضيف.

### ٧-٣ الوسائط الخاصة في الدردشة — **حرج**
- التطبيق يرفع الرسائل الصوتية والمرفقات كخاصة: `ChatViewModel.kt:332` و`:370` و`ChatScreen.kt:1240,1256` ⇒ `privateMedia = true`.
- الرابط الناتج `/api/v1/media/private/<file>` يتطلب `Authorization` (‎`MediaController.cc:251‑284`، وفحص الملكية على `messages.media_url`).
- ✅ الصور: `GhassanStoreApplication.kt:52‑62` يضيف الرمز لمسارات `/media/private/` في مُحمِّل Coil.
- ❌ **الصوت/الفيديو: `ExoPlayerManager.kt:28‑30` يستخدم `DefaultDataSource.Factory(context)` بلا أي `DefaultHttpDataSource.Factory` مخصّصة ولا مُعترِض** ⇒ لا ترويسة `Authorization` ⇒ **401 ⇒ الرسائل الصوتية والمرفقات لا تُشغَّل إطلاقاً**.
- **الخطورة:** حرجة (ميزة أساسية معطّلة).

### ٧-٤ رفض الروابط المحلية عند التحديث — **عالٍ**
- `ProductStore.updateProduct` (`ProductStore.kt:202‑225`) يرسل `logoUri = product.logoUri` و`imagesUris` كما هما من Room.
- الخادم يفحصهما بـ`singleMediaUrlOk` → `MediaCleanup::isAllowedMediaUrl` (`MediaCleanup.cc:250‑290`) الذي يقبل فقط `/uploads/products/` أو `/api/v1/media/private/` أو `https://` على مضيف ضمن قائمة بيضاء (‎`oraclecloud.com`, `supabase`, `r2`, `cloudinary`, …) ⇒ **يرفض** `content://` و`file://` والمسارات المطلقة وبنوك demo مثل `picsum.photos`.
- النتيجة: `400 invalid logo_uri` ⇒ `serverOk=false` (:218) ⇒ **التعديل المحلي يُهمَل بصمت**، وواجهة `updateProduct` تُرجع `false` دون تفسير.
- **الخطورة:** عالية.

### ٧-٥ خطأ مصاحب: تحويل المسارات المطلقة إلى روابط HTTPS
`ProductEntity.resolved()` (`ShopDatabase.kt:48‑53`) يمرّر `logoUri` عبر `MediaUtils.resolveMediaUrl`؛ و`MediaStorage.copyUriToPersistent` (`MediaStorage.kt:40`) يُعيد `destFile.absolutePath` مثل `/data/user/0/ma.ghassanstore.app/files/product_media/…`. النتيجة `https://api.ghassanstore.ma/data/user/0/…` ⇒ رابط **404 دائماً** لكل منتج لم يكتمل رفعه. **متوسط.**

### ٧-٦ تحويل روابط الريلز
`ReelStore.syncReelsFromServer` (`ReelStore.kt:152‑179`) يُسقط `product_id` الفارغ و`created_at` ولا يعيّن `reels_uri` للمنتجات؛ و`ProductStore.syncProductsFromServer` (`ProductStore.kt:368`) يُفرغ `reelsUri = ""` دائماً ⇒ ريلز المنتج المرتبط تضيع محلياً عند المزامنة. **متوسط.**

---

## ٨. المزامنة والعمل دون اتصال

### ٨-١ البنية
- Room: `ShopDatabase` + `ShopDao` (`ShopDatabase.kt:11‑206`): `products, reels, reel_outbox, merchants, local_credentials, chat_history, comments, messages, conversations, followers, local_notifications`.
- محرّك المزامنة: `SyncManager` (`SyncManager.kt:23‑87`) ← `SyncWorker` كل 15 دقيقة (`SyncWorker.kt:82‑101`) + `ReelUploadWorker` لكل ريل (`ReelUploadWorker.kt:46‑177`).
- **صندوق صادر المنتجات**: `SyncStore.flushOfflineQueue` (`SyncStore.kt:18‑98`) يرفع المنتجات ذات البادئة `local_` ويعيد ترقيمها إلى معرّف الخادم عبر `removePrefix("local_")` (:33) — متسق مع إنشاء `ProductStore.addProduct` (:157).
- **صندوق صادر الريلز**: `ReelOutboxEntity` + `enqueueUniqueWork("reel_upload_$id", KEEP)` ⇒ لا ازدواج، وإعادة محاولة تصاعدية حتى 5 محاولات (`ReelUploadWorker.kt:27, 88‑164`).

### ٨-٢ هل تعكس المزامنة سلوك الخادم؟

| الحالة | الحكم | الدليل |
|---|---|---|
| حالة الرقابة عند إنشاء ريل | ❌ **لا تعكس** — تُقرأ `isVisible` camelCase فتبقى `true` | ReelUploadWorker.kt:120 ↔ ReelController.cc:423 |
| حالة الرقابة عند إنشاء منتج | ❌ **لا تعكس** — تُهمل `moderation_status` | ProductStore.kt:142 ↔ ProductController.cc:443 |
| نقص المخزون | ⚠️ جزئي — الطلب يخصم المخزون على الخادم (OrderController.cc:211) والتحديث يصل فقط عند `refreshOrders` بدمج **معرّف خاطئ** (§9‑6) | OrdersRepository.kt:230‑235 |
| قراءات الرسالة | ⚠️ **غير متزامنة/غير متسلسلة** — الخادم يعيد الأحدث أولاً مع `offset` (ConversationController.cc:308‑312) والتطبيق يفرز بـ`conversationSeq` محلياً (`MessagingStore.kt:351`) | — |
| الترقيم في القوائم | ❌ العميل يرسل `offset=0` دائمًا (`MessagingStore.kt:312, 380`) ⇒ يدخل مسار `legacyOffset` ويُضاف `Deprecation: true` ويُهمَل `next_cursor` | ConversationController.cc:274‑279, 376 |
| المفضلة/الإعجابات | ⚠️ **غير مرآوية إطلاقاً** — لا يوجد مقابل في الخادم | EngagementRepository.kt |
| الم~~
delete商家 | ✅ `softDeleteReel`/`deleteProduct` يطلبان الخادم أولاً ولا يحذفان محلياً عند الفشل | ReelStore.kt:101‑107، ProductStore.kt:318‑332 |
| مزامنة التجّار | ⚠️ تعتمد `page` المُهمَلة ⇒ الصفحة الأولى فقط لكل دفعة | MerchantStore.kt:22‑79 ↔ SocialController.cc:685‑694 |
| التزامن بعد الإقلاع/الشبكة | ✅ `SyncBroadcastReceiver` مسجَّل في `SyncManager.kt:21` وManifest.xml:120‑126 |

### ٨-٣ إدارة التعارض
لا توجد أي استراتيجية صriding (لا `updated_at` ولا `version`) بين Room والخادم؛ قاعدة العمل هي **«الخادم أولاً»** عند الكتابة و**«الدمج عند المعرّف»** عند القراءة. مع `is_deleted` المنطقي في الخادم (‎ProductController.cc:825، ReelController.cc:562) تظهر العناصر المحذوفة مجدداً إن أُعيد إدخالها محلياً بمعرّف غير موجود على الخادم (لا يوجد `409` في مسار القراءة). **متوسط.**

---

## ٩. أهم ١٠ مشاكل تكامل مرتّبة حسب الخطورة

| # | المشكلة | العميل (file:line) | الخادم (file:line) | الخطورة |
|---|---|---|---|---|
| 1 | **`CreateReelResponseDto.isVisible/moderationStatus` camelCase مقابل snake_case** ⇒ ريلز处于 `pending moderation` تُوسم محلياً كمنشورة، ويُحذف صندوق صادرها فلا تُعاد المحاولة | `CommonDtos.kt:53‑59`، `ReelUploadWorker.kt:120,130` | `ReelController.cc:422‑423` | **حرج** |
| 2 | **الرسائل الصوتية/مرفقات الدردشة لا تُشغَّل** — روابط `/api/v1/media/private/*` تتطلّب `Authorization` و`ExoPlayer` لا يرسلها | `ExoPlayerManager.kt:28‑30`، `ChatViewModel.kt:332,370` | `MediaController.cc:251‑284` | **حرج** |
| 3 | **تعديل المنتج يُرسل روابط محلية ⇒ `400 invalid logo_uri`** ⇒ التعديل المحلي يُهمَل بصمت | `ProductStore.kt:202‑225`، `MediaStorage.kt:40` | `ProductController.cc:648‑660`، `MediaCleanup.cc:250‑290` | **عالٍ** |
| 4 | **`RecommendationSectionDto.algorithm` مطلوب والخلفي لا يعيده** ⇒ استثناء Moshi وتجاهُل صامت لتوصيات الخادم | `AllAiDtos.kt:107‑113`، `RecommendationRepository.kt:34‑42` | `AiController.cc:222` | **عالٍ** |
| 5 | **استجابة الرقابة تُرجع `is_safe=false` عند تعطّل المزوّد**، والعميل يقرأها ك«محتوى مخالف» ⇒ منع نشر سليم | `AllAiDtos.kt:154‑160`، `ShopAiCoachController.kt:30‑34,59‑63` | `ModerationController.cc:123‑130` | **عالٍ** |
| 6 | **`OrdersRepository` لا يطابق المعرّفات** — `Order.id` محلي بينما معرّف الخادم UUID مختلف ⇒ `refreshOrders` لا يحدّث أي حالة، و`confirmed` يُسقط إلى `pending` | `OrdersRepository.kt:15,119,126,230‑235,73‑75` | `OrderController.cc:250‑253`، `rowToOrder` ‎.cc:104 | **عالٍ** |
| 7 | **استجابة `POST /products` و`POST /reels` لا تُقرأ حالة الرقابة** ⇒ منتج/ريل «pending» يظهر للتاجر كمنشور | `ProductStore.kt:142‑150,165`، `ReelUploadWorker.kt:120‑131` | `ProductController.cc:440‑448`، `ReelController.cc:418‑437` | **عالٍ** |
| 8 | **قائمة المنتجات تُعيد الحقول الأساسية فقط** ⇒ استبدال بيانات محلية صحيحة بحقول فارغة في المزامنة | `ServerProductPagingSource.kt:39‑50`، `ProductStore.kt:391‑400` | `ProductController.cc:198‑220` | **عالٍ** |
| 9 | **`GET /api/v1/reels/{id}` لاzcيّر للمالك** (يشترط `is_visible=true`) ⇒ ريل `pending` يُرجع `404` لتطبيق التاجر | `AiApiService.kt:166‑169`، `ShopViewModel.kt:215` | `ReelController.cc:507` | **متوسط** |
| 10 | **حزمة FCM تحتوي كتلة `notification`** ⇒ `onMessageReceived` لا يُستدعى خلف الكواليس، بأنواع `message/follow/comment/like`؛ ونوع `order` غير مُعالَج أصلاً | `MyFirebaseMessagingService.kt:115‑125` | `FcmService.cc:54‑57`، `OrderController.cc:131‑134` | **متوسط** |

### تعارضات ثانوية مُدرجة أعلاه也应的处理 (متوسط/منخفض)
`initiateCall` بـ`receiverId` (كامن) — `/ai/notifications/{id}` يتجاهل المعرّف — `verify-email` بلا `ok` — `plans.price` نصي/رقمي — ترقيم بالـ`cursor` مُهمَل مع مسار `offset` مهجور — `msg_ack` غير مُعالَج — انقطاع WebSocket عند انتهاء الرمز — روابط `resolved()` لأUNC خاصة مُسربة إلى الـCDN — تعطّل تخزين nginx المؤقت للتطبيق — تثبيت الشهادات معطَّل افتراضياً — عدم تطابق قائمة NSC مع `isFirstPartyHost` — `/api/v1/vision/analyze` يُرجع `503` دائماً (معالَج في `VisionAiRepository.kt:54‑55`).

---

**خلاصة كمّية:** 52 دالة في `AiApiService` + 19 في `AuthApiService` + 5 في `OrderApiService` + 5 في `PayPalApiService` + 2 في `AiContentModerationService` = **83 نقطة نهاية**. المسارات **(المسار + الأسلوب) متطابقة بنسبة 100%**؛ التعارضات كلها **دلالية** (أسماء حقول، حالات، ترقيم، وعود استجابة) لا في المسارات. **١٧ نقطة نهاية خلفية** بلا مستهلك، و**٤ مهلات/قيود** في nginx تقطع مسارات AI، و**٣ معاملات** معلنة في Retrofit ومُهمَلة في الخادم.