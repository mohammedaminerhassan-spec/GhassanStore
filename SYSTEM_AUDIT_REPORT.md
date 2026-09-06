# تقرير الفحص الأمني والمعماري الشامل — Ghassanstore v1
**تاريخ الفحص:** 2026-09-06  
**النطاق:** Backend (C++ Drogon), Android Client (Kotlin / Compose), Nginx, Redis, PostgreSQL (Neon), Agora RTC, FCM, Gemini/Groq AI, PayPal.

---

## الفهرس
1. [نظرة عامة ومصفوفة فحص الخدمات (Health Matrix)](#1-نظرة-عامة-ومصفوفة-فحص-الخدمات-health-matrix)
2. [الأخطاء الكارثية والـ Showstoppers (P0)](#2-الأخطاء-الكارثية-والـ-showstoppers-p0)
3. [الثغرات الأمنية المدفونة (Security Vulnerabilities)](#3-الثغرات-الأمنية-المدفونة-security-vulnerabilities)
4. [تسريبات الذاكرة (Memory Leaks) ومشاكل الأداء والـ Algorithms](#4-تسريبات-الذاكرة-memory-leaks-ومشاكل-الأداء-والـ-algorithms)
5. [مشاكل البنية التحتية وتعارض المجلدات (Architecture Issues)](#5-مشاكل-البنية-التحتية-وتعارض-المجلدات-architecture-issues)
6. [دليل الإصلاح البرمجي الدقيق (Step-by-Step Code Patches)](#6-دليل-الإصلاح-البرمجي-الدقيق-step-by-step-code-patches)

---

## 1. نظرة عامة ومصفوفة فحص الخدمات (Health Matrix)

| الأداة / الخدمة | الحالة الحالية | التشخيص الفني | التأثير على التطبيق أو السيرفر |
| :--- | :---: | :--- | :--- |
| **Gemini AI** | ❌ **معطل كارثياً** | السيرفر يطلب موديل ملغى `gemini-2.0-flash` عبر رابط v1beta، وجوجل تُرجع `404 NOT_FOUND`. | كل Reels المنشورة تُرفض تلقائياً بـ "❌ المحتوى مرفوض" وميزة الفيديو متوقفة تماماً. |
| **Groq AI** | ❌ **معطل كارثياً** | الموديل `llama-3.3-70b-versatile` غير موجود في حساب المستخدم (`model_not_found`). | المساعد الذكي في التطبيق يفشل دائماً في الرد على أي استفسار. |
| **Firebase (FCM)** | ⚠️ **خلل قاتل بالمكالمات** | السيرفر يرسل كائن `notification` بدلاً من **Data-only push**. | عندما يكون التطبيق في الخلفية أو مغلقاً، المكالمة لا ترن إطلاقاً وواجهة الاتصال لا تظهر. |
| **Agora RTC** | ⚠️ **خطر كراش في أندرويد** | حذف علامة المساواة `=` (Base64 Padding) في خوارزمية توكن 006. | بعض أجهزة أندرويد ترمي `IllegalArgumentException` عند فك التوكن وتفشل المكالمة فوراً. |
| **Redis** | ⚠️ **مهدد بالاستنزاف** | الـ Caching يعمل، ولكن لا توجد سياسة استبعاد واضحة (Eviction Policy) عند امتلاء الذاكرة. | بطء أو رفض عمليات القراءة/الكتابة عند وصول الكاش للحد الأقصى. |
| **Nginx** | ⚠️ **عنق زجاجة للـ WebSockets** | ضبط `limit_conn addr_ws 10` بالتزامن مع فتح التطبيق لـ 3 سوكيت بالتوازي. | 3 أو 4 أجهزة متصلة من نفس شبكة الـ Wi-Fi تتعرض للحظر بـ `503 Service Unavailable`. |
| **PostgreSQL (Neon)** | ✅ **يعمل مع خطأ في Transactions** | الاتصال يعمل بكفاءة، لكن يوجد تسريب Transaction في PayPal Webhooks. | بقاء اتصالات مفتوحة بلا إغلاق مما يهدد استهلاك الـ Connection Pool المحدود. |

---

## 2. الأخطاء الكارثية والـ Showstoppers (P0)

### 🔴 1. توقف نشر الـ Reels نهائياً بسبب Gemini AI 404
* **الملف المتسبب:** [`backend/src/services/GeminiService.cc`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/backend/src/services/GeminiService.cc#L13)
* **المشكلة البرمجية:**
  ```cpp
  std::string target = "/v1beta/models/gemini-2.0-flash:generateContent?key=" + apiKey_;
  ```
  هذا الموديل غير متوفر في جوجل API ويرجع دائماً:
  ```json
  {"error": {"code": 404, "message": "models/gemini-2.0-flash is not found", "status": "NOT_FOUND"}}
  ```
* **الأثر:**
  دالة الفحص الأوتوماتيكي `moderate()` تعمل بنظام الأمان الصارم (Fail-Closed):
  ```cpp
  if (resp->statusCode() != k200OK) return {false, "API error"};
  ```
  أي مستخدم يرفع فيديو على التطبيق يظهر له الخطأ: **"❌ المحتوى مرفوض: لم يجتز الفحص الآلي"**.
* **الحل:**
  تحديث الموديل إلى `gemini-3.6-flash` (المعتمد حالياً والذي تم التحقق من نجاحه).

---

### 🔴 2. انهيار المساعد الذكي Groq AI (Model Not Found)
* **الملف المتسبب:** [`backend/src/services/GroqService.cc`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/backend/src/services/GroqService.cc#L15)
* **المشكلة البرمجية:**
  ```cpp
  {"model", "llama-3.3-70b-versatile"}
  ```
  حساب المستخدم على Groq لا يحتوي على هذا الموديل؛ الحساب يدعم حالياً: `openai/gpt-oss-20b`، `openai/gpt-oss-120b`، أو `qwen/qwen3.6-27b`.
* **الأثر:**
  المساعد الذكي معطل نهائياً وتظهر رسالة: *"تعذر الاتصال بالمساعد الذكي الآن. حاول لاحقاً."*
* **الحل:**
  تغيير الموديل إلى `openai/gpt-oss-20b` وجعل اسم الموديل يقرأ من `.env`.

---

### 🔴 3. مكالمات FCM لا ترن عندما يكون التطبيق في الخلفية (Background Death)
* **الملفات المتسببة:**
  - [`backend/src/services/FcmService.cc`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/backend/src/services/FcmService.cc#L141-L153)
  - [`android/src/main/java/com/example/ghassanstore/service/MyFirebaseMessagingService.kt`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/android/src/main/java/com/example/ghassanstore/service/MyFirebaseMessagingService.kt#L23)
* **المشكلة البرمجية:**
  عند إرسال إشعار مكالمة واردة `call_incoming`، السيرفر يضع كائن `notification`:
  ```cpp
  message["notification"] = { {"title", "Incoming Call"}, {"body", "Call from..."} };
  message["data"] = { {"type", "call_incoming"}, ... };
  ```
* **الأثر:**
  في نظام أندرويد: إذا كان الإشعار يحتوي على `notification` والتطبيق في الخلفية أو مغلق، يعرض أندرويد إشعاراً بسيطاً في شريط النظام **ولا ينفذ كود `onMessageReceived()` نهائياً**!
  وبالتالي:
  - لا يتم تشغيل `CallSessionManager.onIncomingCall()`.
  - لا تظهر واجهة المكالمة الكاملة (Full-screen incoming call).
  - لا يرن الهاتف كباقي تطبيقات الاتصال.
* **الحل:**
  إشعارات المكالمات وإشارات السيرفر يجب أن تكون **Data-Only** (حذف كائن `notification` بالكامل) مع تفعيل أولوية `high`:
  ```json
  "android": { "priority": "high" }
  ```

---

### 🔴 4. تسريب مفتاح الخدمة الإداري لـ Firebase داخل ملفات أندرويد
* **المسار المسرب:** [`android/Ghassanstore-firbase-service-fcm.json`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/android/Ghassanstore-firbase-service-fcm.json)
* **المشكلة:**
  هذا الملف هو المفتاح السري الإداري (Service Account Private Key) الخاص بالسيرفر (`firebase-adminsdk-fbsvc@ghassanstore-1c431.iam.gserviceaccount.com`).
* **الأثر:**
  وضعه في كود العميل (مجلد أندرويد) يعرضه لفك التشفير وحزم الـ APK، مما يتيح لأي مهاجم السيطرة الكاملة على مشروع Firebase وإرسال إشعارات جماعية مزورة أو حذف قواعد البيانات.
* **الحل:**
  حذف الملف فوراً من مجلد `android/`، ونقله لمكان آمن في السيرفر فقط مع التأكد من إضافته إلى `.gitignore`.

---

## 3. الثغرات الأمنية المدفونة (Security Vulnerabilities)

### 🔓 1. ثغرة قراءة الملفات الحساسة وسورس كود السيرفر عبر Drogon
* **الملفات:** 
  - [`backend/config.json`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/backend/config.json#L5)
  - [`backend/config.json.template`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/backend/config.json.template#L5)
* **السطر الخطر:**
  ```json
  "document_root": "./"
  ```
* **شرح الثغرة:**
  تحديد `document_root` بالمسار الحالي `./` يجعل سيرفر C++ يعمل كـ Static File Server لمجلد المشروع لأي مسار لا يطابق Controller محدد. وبما أن Nginx يمرر جميع المسارات غير المعرفة للسيرفر عبر `location /`، فإن أي شخص يمكنه طلب `GET /config.json` أو `GET /database/schema.sql` وقراءة إعدادات السيرفر والسورس كود.
* **الحل:**
  تعطيل تقديم الملفات من جذر المشروع بجعل القيمة فارغة:
  ```json
  "document_root": ""
  ```

---

### 🔓 2. ثغرة الاستيلاء على الحسابات في Facebook Login (Confused Deputy)
* **الملف:** [`backend/src/services/AuthService.cc`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/backend/src/services/AuthService.cc#L281-L306)
* **شرح الثغرة:**
  في السطر 282، يتم فحص التوكن عبر Graph API:
  ```cpp
  std::string url = "https://graph.facebook.com/v21.0/me?access_token=" + token + "&fields=id,name,email,picture.type(large)";
  ```
  إذا نجح الطلب (كود 200)، يعتمد السيرفر الـ User ID فوراً ويسجل دخوله!
  أما كود التحقق الحقيقي من التطبيق `debug_token` (الذي يتأكد أن التوكن خاص بمتجرك وليس بتطبيق فيسبوك آخر)، فقد تم وضعه بالخطأ داخل:
  ```cpp
  if (resp.code != 200) {
      // debug_token لا يعمل إلا إذا فشل طلب /me !!
  }
  ```
* **الخطر:**
  يمكن لأي مهاجم يملك تطبيق فيسبوك آخر أن يأخذ User Access Token لأي مستخدم من تطبيقه، ويرسله لـ Ghassanstore، فيقبله السيرفر ويسمح له بدخول حساب الضحية (Account Takeover).
* **الحل:**
  استدعاء `debug_token` أولاً والتأكد من مطابقة `app_id == fbAppId_` قبل قبول الـ ID.

---

### 🔓 3. ثغرة إعادة إرسال PayPal Webhooks وتجميد الـ Transactions
* **الملف:** [`backend/src/controllers/PaymentController.cc`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/backend/src/controllers/PaymentController.cc#L307-L354)
* **المشكلة:**
  1. لا يوجد تحقق من النافذة الزمنية لترويسة `PAYPAL-TRANSMISSION-TIME` لمنع هجمات الـ Replay.
  2. في حالة أحداث الاسترجاع `REFUNDED` أو الإلغاء، يتم تعديل حالة الاشتراك في قاعدة البيانات **دون تسجيل `eventId` في جدول `payments`**. هذا يسمح بتكرار نفس الـ Webhook عدة مرات.
  3. عند حدوث استثناء أو خطأ في استعلامات SQL داخل الـ Transaction، لا يتم استدعاء `trx->rollback()` صراحة، مما يترك الـ Transaction مفتوحة لحين الـ Timeout ويستنزف موارد قاعدة البيانات.
* **الحل:**
  تسجيل الـ `event_id` لجميع الأحداث فوراً والتحقق من الفارق الزمني (أقل من 300 ثانية)، وضمان استدعاء `rollback` في مسارات الفشل.

---

### 🔓 4. حظر فيديوهات الـ Reels بخطأ 403 Forbidden
* **الملف:** [`backend/src/controllers/MediaController.cc`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/backend/src/controllers/MediaController.cc#L177-L183)
* **المشكلة:**
  عند رفع ملف، إذا لم يكن `type == "product"`، يقوم السيرفر بحفظه في مجلد `uploads/private`. وعند طلب تحميل الملف من مجلد الخاص عبر `downloadPrivate`، يفحص السيرفر صلاحية الوصول بالرجوع حصراً لجدول رسائل المحادثات:
  ```sql
  SELECT 1 FROM messages WHERE (sender_id = $1 OR receiver_id = $1) AND media_url LIKE ...
  ```
* **الأثر:**
  فيديوهات الـ Reels المحفوظة كملفات خاصة، عند محاولة المستخدمين الآخرين تشغيلها في التطبيق، يرجع السيرفر كود `403 Forbidden` وتفشل المشاهدة.
* **الحل:**
  إضافة تصنيف صريح لنوع الملف `reel` وتخزينه في مسار عام أو تخصيص التحقق من كونه فيديو منشور في جدول `reels`.

---

### 🔓 5. حظر قراءة الـ Metrics عبر شبكة Docker Bridge
* **الملف:** [`backend/src/controllers/MetricsController.cc`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/backend/src/controllers/MetricsController.cc#L36)
* **المشكلة:**
  ```cpp
  if (req->peerAddr().toIp() != "127.0.0.1") {
      resp->setStatusCode(k403Forbidden);
  }
  ```
  عند تشغيل السيرفر داخل Docker خلف Nginx، فإن عنوان الـ IP المتصل بالسيرفر هو عنوان الـ Bridge (مثل `172.18.0.x`) وليس `127.0.0.1`.
* **الأثر:**
  سيرفر المراقبة أو Nginx يتلقى دائماً `403 Forbidden`، مما يعطل Prometheus Monitoring.
* **الحل:**
  فحص شبكة Docker المحلية الموثوقة أو الاعتماد على Nginx لحجب المنفذ من الخارج فقط.

---

## 4. تسريبات الذاكرة (Memory Leaks) ومشاكل الأداء والـ Algorithms

### ⚡ 1. استنزاف اتصالات الـ WebSockets في تطبيق أندرويد
* **المشكلة:**
  يقوم تطبيق أندرويد بفتح 3 اتصالات WebSocket متزامنة فور بدء التشغيل:
  1. `ChatWebSocketClient` على `/api/v1/ws/chat`
  2. `CallSignaling` على `/v1/ws`
  3. `AnalyticsWebSocketClient` على `/api/v1/ws/analytics`
* **عنق الزجاجة في Nginx:**
  في ملف `nginx.conf`:
  ```nginx
  limit_conn addr_ws 10;
  ```
  إذا اتصل 4 مستخدمين من نفس شبكة الـ Wi-Fi (نفس عنوان الـ Public IP):
  `4 مستخدمين × 3 سوكيت = 12 اتصال`، مما يتجاوز الحد المسموح به (10)، فيقوم Nginx فوراً بإرجاع `503 Service Temporarily Unavailable` للمستخدم الرابع وقطع الشات والمكالمات.
* بالإضافة إلى ذلك: مسار `/api/v1/ws/analytics` في السيرفر هو مجرد Stub فارغ لا يرسل أحداثاً حقيقية ويستهلك الموارد بلا فائدة.
* **الحل:**
  - دمج إشارات المكالمات والدردشة في اتصال سوكيت موحد.
  - إلغاء سوكيت التحليلات الوهمي.
  - رفع حد `limit_conn addr_ws` في Nginx إلى `50` أو أكثر.

---

### ⚡ 2. تسريب الذاكرة الرسومية وانهيار Decoders الفيديو في `ExploreScreen.kt`
* **الملف:** [`android/src/main/java/com/example/ghassanstore/ui/screens/ExploreScreen.kt`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/android/src/main/java/com/example/ghassanstore/ui/screens/ExploreScreen.kt#L490-L520)
* **المشكلة البرمجية:**
  1. استخدام `TextureView` مع إنشاء كائن `Surface(surfaceTexture)` بدون استدعاء `surface.release()` عند تدمير الكومبوننت أو التمرير في الـ Pager. هذا يسبب تسريباً ثابتاً في الـ Native GraphicBuffer للذاكرة الرسومية، مما يؤدي إلى بطء تراكمي يتبعه كراش للنظام بـ `OutOfMemoryError`.
  2. إنشاء كائن `MediaPlayer` جديد مع كل عنصر في الـ Pager. الأجهزة الذكية تدعم عدداً محدوداً من عتاد فك التشفير (Hardware Decoders). عند التمرير السريع، يفشل المعالج الرسومي في فتح ديكودر جديد فتصبح الشاشة سوداء ويتوقف الصوت.
* **الحل:**
  الاعتماد على مكتبة **Media3 ExoPlayer** مع استخدام `PlayerView` ومشاركة مشغل موحد عبر Pager مع تحرير الـ Surface داخل `DisposableEffect`.

---

### ⚡ 3. تجميد خيوط المعالجة (Thread Pool Starvation) في `FcmService`
* **الملف:** [`backend/src/services/FcmService.cc`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/backend/src/services/FcmService.cc#L58-L60)
* **المشكلة البرمجية:**
  ```cpp
  while (isRefreshingToken_.load()) {
      std::this_thread::sleep_for(std::chrono::milliseconds(100));
  }
  ```
  في ملف `WorkerPools.cc`، يملك `notifPool` خيطين فقط (2 Threads). عند تحديث التوكن، أي خيط يدخل في هذه الـ Loop يقوم بتجميد خيط الـ Event Loop بالكامل لمدة تصل إلى 20 ثانية، مما يوقف إرسال جميع الإشعارات لباقي المستخدمين.
* **الحل:**
  الاعتماد على Trantor Timers غير المتزامنة وتجنب استدعاء `sleep_for` نهائياً داخل خيوط المعالجة.

---

### ⚡ 4. خطأ Base64 Padding في توكن Agora RTC
* **الملف:** [`backend/src/services/AgoraService.cc`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/backend/src/services/AgoraService.cc#L89)
* **المشكلة البرمجية:**
  ```cpp
  while (!b64.empty() && b64.back() == '=') b64.pop_back();
  ```
  الكود يحذف علامات المساواة `=` عمداً من نهاية التوكن. خوارزمية توكن 006 تتطلب Base64 قياسياً. أجهزة أندرويد التي تستخدم Base64 Decoder صارم ترمي استثناء `IllegalArgumentException` عند تلقي سلسلة غير مكتملة الـ Padding، مما يؤدي لفشل المكالمة بكراش في التطبيق.
* **الحل:**
  إلغاء حلقة حذف الـ Padding وترك السلسلة القياسية كاملة.

---

## 5. مشاكل البنية التحتية وتعارض المجلدات (Architecture Issues)

### 📁 1. ازدواجية مجلدات كود أندرويد
* في جذر المشروع يوجد مجلدان: `app/` و `android/`.
* في ملف [`settings.gradle.kts`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/settings.gradle.kts#L26):
  ```kotlin
  project(":app").projectDir = file("android")
  ```
  هذا يؤكد أن المجلد الحقيقي والنشط هو `android/`، بينما مجلد `app/` هو مجلد قديم مكرر ومهجور يحتوي على نسخ سابقة من الملفات.
* **الإجراء:** حذف مجلد `app/` القديم لتفادي التعديل في المكان الخاطئ والتشتت في الصيانة.

### 🛡️ 2. قواعد ProGuard / R8 في أندرويد
* في ملف [`android/proguard-rules.pro`](file:///c:/Users/Ghassan%20PC/Documents/Ghassanstore%20v1/android/proguard-rules.pro):
  يجب التأكد من تثبيت أسماء الحقول الخاصة بموديلات البيانات (DTOs) وحزم Agora لتفادي ضياع البيانات أثناء عمل Minify في نسخ الإنتاج:
  ```proguard
  -keepclassmembers class com.example.ghassanstore.data.models.** { <fields>; }
  -keep class io.agora.** { *; }
  ```

---

## 6. دليل الإصلاح البرمجي الدقيق (Step-by-Step Code Patches)

### Patch 1: تصحيح موديل Gemini AI
في الملف: `backend/src/services/GeminiService.cc`
```diff
- std::string target = "/v1beta/models/gemini-2.0-flash:generateContent?key=" + apiKey_;
+ std::string target = "/v1beta/models/gemini-3.6-flash:generateContent?key=" + apiKey_;
```

### Patch 2: تصحيح موديل Groq AI
في الملف: `backend/src/services/GroqService.cc`
```diff
- {"model", "llama-3.3-70b-versatile"},
+ {"model", "openai/gpt-oss-20b"},
```

### Patch 3: إصلاح إشعارات المكالمات في FCM
في الملف: `backend/src/services/FcmService.cc`
```diff
- message["notification"] = {
-     {"title", "Incoming Call"},
-     {"body", callerName + " is calling..."}
- };
  message["data"] = {
      {"type", "call_incoming"},
      {"caller_id", callerId},
      {"caller_name", callerName},
      {"channel_id", channelId},
      {"has_video", hasVideo ? "true" : "false"}
  };
+ message["android"] = {
+     {"priority", "high"}
+ };
```

### Patch 4: إغلاق ثغرة استعراض الملفات في Drogon
في الملف: `backend/config.json` و `backend/config.json.template`
```diff
- "document_root": "./",
+ "document_root": "",
```

### Patch 5: تصحيح توكن Agora RTC
في الملف: `backend/src/services/AgoraService.cc`
```diff
- while (!b64.empty() && b64.back() == '=') {
-     b64.pop_back();
- }
```

### Patch 6: تعديل حدود الـ WebSockets في Nginx
في الملف: `backend/nginx.conf`
```diff
- limit_conn addr_ws 10;
+ limit_conn addr_ws 50;
```
