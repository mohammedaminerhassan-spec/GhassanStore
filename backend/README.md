# GhassanStore Backend — C++ Drogon + libcurl + Render

## 1. Database (PostgreSQL on Render)
- Render Dashboard → New → PostgreSQL → Name `ghassanstore-db`, Region `Frankfurt` (أقرب للمغرب), PostgreSQL 16.
- بعد الإنشاء: انسخ `Internal Database URL` (يبدأ بـ `postgres://`).
- في `psql` أو Render Shell:
  ```bash
  psql $DATABASE_URL -f backend/database/schema.sql
  ```
  أو من Dashboard → Connect → PSQL Command افتح وانسخ محتوى `schema.sql`.

- الجداول: `merchants, products, reels, followers, conversations, messages, comments, notifications, calls, subscriptions, payments, delivery_companies, ai_cache, chat_history, push_tokens, refresh_tokens` — كاملة وتطابق `ShopDatabase.kt` + ميزات JWT/FCM/Agora/PayPal.
- **JWT:** `refresh_tokens` kaykhzen hash dyal refresh token (7 days), access token 15m — `JwtUtil.cc` kaygeneri HS256 b smart pointers, bla memory leak.

## 2. Backend API — C++ Drogon + libcurl (smart pointers, no leaks)
**Structure:** `backend/src/{main.cc, controllers/*, services/*, utils/*}` — kolchi b `std::shared_ptr`/`unique_ptr`, `RAII` f `HttpClient`, `FcmService`, `GeminiService`, `GroqService`.

**Build local (Ubuntu/WSL):**
```bash
sudo apt install libdrogon-dev libcurl4-openssl-dev libjsoncpp-dev libpq-dev libssl-dev uuid-dev
mkdir build && cd build
cmake .. -DCMAKE_BUILD_TYPE=Release && make -j$(nproc)
./ghassanstore_backend
```

**Docker — Render:**
- `backend/Dockerfile` multi-stage (builder `drogonframework/drogon` → runtime `ubuntu:22.04`) — kaycopi ghir binary + config, ma-kayench FFmpeg f server (FFmpeg ghir f Android kima tlbti — server khfif ghir DB + Agora).
- Render → New → Web Service → Connect repo → Runtime `Docker` → Root Directory `backend` → Env:
  ```
  DATABASE_URL=postgres://...
  JWT_SECRET=طويل_وعشوائي_64_حرف  # kaygeneri JWT l normal + Google
  AGORA_APP_ID=xxxx
  AGORA_APP_CERTIFICATE=xxxx  # token kaytgenera f AgoraService.cc b HMAC-SHA256
  GEMINI_API_KEY=AIza...      # libcurl → gemini-2.5-flash (moderation qbel maytnchr reel)
  GROQ_API_KEY=gsk_...        # libcurl → api.groq.com/openai/v1/chat/completions
  FCM_PROJECT_ID=ghassanstor-1f3cbk
  FCM_SERVICE_ACCOUNT_JSON={"type":"service_account",...}
  ```

**Endpoints (kayn f Drogon):**
- `POST /api/v1/auth/login` + `/register` → **JWT** (access 15m + refresh 7d → `refresh_tokens` table)
- `POST /api/v1/auth/google-login` → JWT (verify `id_token` via `JwtUtil::verifyGoogleIdToken` + DB upsert `is_google_account=true`)
- `POST /api/v1/auth/facebook-login` → **kima howa bla JWT** (kayrje3 message "kept as-is" — Facebook/X ma-kaykhdmoch kima tlbti)
- `POST /api/v1/auth/refresh` → new access, `POST /api/v1/auth/logout` → revoke
- `GET /api/v1/health`, `GET/POST/DELETE /api/v1/products`, `GET/POST /api/v1/reels` (qbel insert kaydoz `GeminiService::moderate` — ila `is_safe=false` maytnchrch)
- `POST /api/v1/moderation/check`, `POST /api/v1/ai/salescoach/chat` (Gemini), `POST /api/v1/ai/groq/chat` (Groq) — **kolhom b libcurl direct**, bla server wassit
- `POST /api/v1/calls/initiate` → insert `calls` + `FcmService::sendCallIncoming` via libcurl HTTP v1, `POST /api/v1/agora/token` → `AgoraService::generateToken`

**Drogon controllers:** `AuthController`, `ProductController`, `ReelController`, `ModerationController`, `CallController`, `HealthController` — kollhom `HttpController` m3a `METHOD_LIST`.

## 3. Firebase FCM — لماذا المكالمات حقيقية 100%
- `app/google-services.json` الآن نظيف (package `com.example.ghassanstore` فقط) — هو **المسؤول الوحيد** عن تسجيل جهازك في FCM. عند تثبيت التطبيق، `MyFirebaseMessagingService.onNewToken` يرسل التوكن إلى `POST /api/v1/auth/push/register` (انظر `CallRepository.registerPushToken`).
- `MyFirebaseMessagingService.handleCall` يعرض إشعار عالي الأهمية `IMPORTANCE_HIGH` مع نغمة ورجّاج و `fullScreenIntent` — يظهر حتى لو التطبيق مغلق (مثل واتساب). `CallActionReceiver` يعالج زر الرفض.
- `CallSessionManager` + WebSocket `wss://api.ghassanstore.ma/api/v1/ws?token=JWT` يزامن حالة المكالمة لحظياً.
- **للتفعيل**: في Firebase Console > Project `ghassanstor-1f3cbk` > Cloud Messaging > أرسل اختبار إلى توكن الجهاز — إذا وصل، الـ FCM يعمل. الباكند يحتاج `FCM_SERVICE_ACCOUNT_JSON` لإرسال `call_incoming` و `follow` (انظر `MyFirebaseMessagingService:handleFollow`).
- لا حاجة لأي تعديل في التطبيق بعد وضع `FCM_SERVICE_ACCOUNT_JSON` في Render — المكالمات ستصبح حقيقية فوراً.

## 4. Agora RTC — كيف يعمل بدون وضع Secrets في التطبيق
- `AgoraCallManager.kt:19` يستقبل `appId` + `token` من الباكند عبر `CallRepository.fetchAgoraToken(channel)`. الباكند يولّد التوكن من `AGORA_APP_ID` و `AGORA_APP_CERTIFICATE` (موجودان فقط في `.env` للباكند، ليس في التطبيق — أمان).
- للتفعيل: في [Agora Console](https://console.agora.io) أنشئ مشروع → انسخ `App ID` و `App Certificate` → ضعهما في Render Env → أعد Deploy. التطبيق سيعمل تلقائياً (لا حاجة لتعديل `app/.env`).
- اختبار: اتصل بين جهازين على شبكتين مختلفتين؛ إذا سمعت الصوت/الفيديو، التوكن صحيح.

## 5. .env — ماذا تضع
- `app/.env` (Frontend, لا يُرفع لـ Git): `GEMINI_API_KEY, GROQ_API_KEY` فقط — موجود في `app/.env.example` مع شرح `AGORA_*` للتوضيح.
- Render Env (Backend): `DATABASE_URL, AGORA_APP_ID, AGORA_APP_CERTIFICATE, FCM_SERVICE_ACCOUNT_JSON, JWT_SECRET`.

## 6. الاختبار بعد النشر
- `curl https://api.ghassanstore.ma/api/v1/health` → `{"status":"ok"}`
- سجل دخول من التطبيق → افحص Logcat `CallRepository: registerPushToken` → يجب أن يرجع 200.
- أرسل Follow من حساب آخر → يجب أن يصل إشعار `handleFollow` حتى لو التطبيق مغلق.
- ابدأ Voice/Video call → يجب أن يرن الجهاز الآخر مع نغمة.

## 7. ملاحظات Clean Architecture
- `domain/model/Product.kt` + `data/mapper/DomainMappers.kt` الآن يفصلان Domain عن Data (Room/Moshi).
- `ui/navigation/components/` يقلل حجم `AppNavigation.kt` من 1096 إلى 782 سطر.
- `ic_reels_clapper.xml` يطبق التصميم المطلوب (clapper + play) مع الحفاظ على خلفية الـ BottomBar الأصلية.
