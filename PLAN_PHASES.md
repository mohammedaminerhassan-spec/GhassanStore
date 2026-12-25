# GhassanStore — خطة الإصلاح على Phases

> الحالة: خطة للمراجعة قبل أي تعديل. القاعدة: التعديلات بالـedit فقط، بلا build وبلا git من عند الـAI —
> التحقق (build/test) كيديرو صاحب المشروع في كل مرحلة بنفسو بالقوائم المرفقة.

## قرارات مقفلة من صاحب المشروع
- Facebook login: يبقى وهمي كما هو (Meta ما قبلاتش التفعيل) — بلا إصلاح وبلا حذف الواجهة.
- Ngrok/Cloudflare: غير وسيلة ربط مؤقتة دابا. السيرفر النهائي Oracle Cloud Ampere (12GB RAM / 200GB SSD).
- Moderation: **تحذف كاملة**. لا pending، لا فحص AI، لا frames. النشر مباشر.
- الوسائط: Neon S3 Object Storage. العامة publique بـURL مباشر. الخاصة (شات) في prefix خاص + رابط موقّع بعد تحقق الطرفية.
- الموديل: `qwen/qwen4-35b-a3b` عند Nvidia (بدل Nemotron الحالي، وبدل default ديال Qwen3-Next-80B).
- PayPal: sandbox حقيقي بالـcreds الحالية، مع حذف مسار الـfake نهائيا. Live لاحقا بتبديل MODE + creds.
- TURN: يتصلح (credentials في .env + coturn في compose + ports في Oracle).
- Rate limiting: fail-closed (in-memory fallback إلا طاح Redis)، الرفض كيكون رد عادي 429 بلا ما يطيح السيرفر.

---

## Phase 0 — تنظيف .env و Docker (بلا تغيير سلوك)
**الهدف:** .env منظم بالتعليقات ومطابق بالضبط للي الكود كيقرا، وdocker-compose نظيف وموثق.
- `backend/.env.example`: إعادة كتابة كاملة بأقسام معلقة (Server, Database, Redis, JWT, Storage S3, AI, Google/Facebook/Firebase, PayPal, Agora/TURN, Mail, Android) — كل مفتاح = كل حقل كيقراه `config.rs`، لا زيادة لا نقيصة. إضافة حقول جديدة غادي يحتاجها الكود في phases جايين (S3, Resend) قبل ما يبدا استعمالهم.
- `backend/.env` الحقيقي: حذف المفاتيح الميتة (Thread/Queue/Governor/LRU، PBKDF2_ITERATIONS، JWT_ACCESS_TTL_MIN/DAYS المكررة، DB_POOLED، BACKEND_*، NEON_REALTIME_*، NGROK_*) مع بقاء القيم السرية بلا مساس؛ توحيد `FIREBASE_SERVICE_ACCOUNT_JSON` في سطر واحد؛ `NVIDIA_CHAT_MODEL=qwen/qwen4-35b-a3b`؛ `PUBLIC_BASE_URL` كيتوسم بوضوح "dev tunnel فقط — الوسائط غادي تولي S3".
- `backend/docker-compose.yml`: ترتيب + تعليقات، coturn بـ`${TURN_USER:?}` و`${TURN_PASS:?}` و`${TURN_EXTERNAL_IP:?}` (كيوقف إلا ما كانوش)، توثيق ports ديال Oracle في تعليق، إزالة أي env وهمي.
- `backend/src/config.rs`: إضافة فيلدات `resend_api_key/resend_from_email` و`storage_*` (endpoint, bucket, region, access_key, secret_key, public_base_url, max_bytes, presign_ttl_secs) — بلا استعمال بعد، غير تهيئة.
**تحقق من عندك:** `docker compose config` + `cargo build` (خاص يبقى خدام كيفما كان).

## Phase 1 — إزالة Moderation + إصلاحات الباك الأساسية
**الهدف:** النشر يولي مباشر (approved + visible)، وتموت منظومة الـmoderation كاملة، ونصلحو أخطر bugs الباك.
- Backend `products.rs`/`reels.rs`: الإنشاء كيدخل `moderation_status='approved', is_visible=TRUE`. قوائم/detail ما بقاتش كتفلتر بـpending (الفلترة على is_visible/is_deleted فقط). الأعمدة في DB كتبقى (بلا migration مدمرة) غير ما كتستعملش.
- حذف من `ai.rs`: `analyze_product`, `analyze_images`, `moderation_check` (+`BLOCKED_TERMS`, `moderation_verdict`) والـroutes ديالها. كيبقى غير `llm_chat` للـSalesCoach + بقية endpoints التحليلية بـSQL (feed/search/recommendations/analytics) حيت حرة.
- حذف من `admin.rs`: endpoints ديال pending/approve/reject.
- Android: حذف `AiContentModerationService` وDI ديالو؛ حذف `moderateContent()` من UseCase؛ `ShopAiCoachController.inspect*` كيرجع Accepted بلا شبكة (حتى يتبدل الـReelEditor/AddProduct في phases جايين)؛ حذف `moderateContentJson` من AiApiService.
- `config.rs`: default ديال الموديل = `qwen/qwen4-35b-a3b`.
- إصلاحات الباك فهاد المرحلة:
  - `phone_normalized` في login وcheck-email (مطابقة ذكية للصيغ).
  - `require_professional` على reels create/update/delete.
  - تحقق `store_name` في professional-mode (حروف ≥2)؛ `update_profile` كيتجاهل القيم الخاوية.
  - Endpoint جديد `GET /api/v1/users/{id}` (بروفايل مصفى بلا email/phone) باش MerchantStore ما يبقاش يقلب في 120 تاجر.
  - Scheduler في `main.rs`: كل 60s كيستدعي `run_due_maintenance_jobs()` (الDB كتحرس بالـclaim).
  - Rate limit fail-closed: إلا غاب Redis، fallback in-memory limiter داخل AppState (نافذة ثابتة لكل bucket:key)، باش الـquota والحماية ما كيطيحوش بصمت.
  - `unread_count` في conversations list: كينقص رسائل المرسل نفسه بعد آخر قراءة.
  - `/metrics`: إلا كان METRICS_TOKEN مضبوط خاصو يكون في Authorization، وإلا loopback فقط.
**تحقق من عندك:** cargo build + curl: إنشاء منتج/ريلز كيبانو نيشان في list بلا admin.

## Phase 2 — Neon S3: رفع مباشر + metadata في Postgres
**الهدف:** الوسائط (منتجات، ريلز، أڤاتار، تعليقات، شات خاص) كترفع نيشان للتطبيق ← S3، والسيرفر كيوجد غير التوقيع والتحقق.
- `config.rs`: استعمال فيلدات `storage_*` من Phase 0. إلا ما كانوش مضبوطين، الـpresign كيرجع 501 واضح في اللوغ (fallback مؤقت لـmultipart حتى يتم الضبط — كيبقى غير مرحليا).
- `media.rs` جديد فعليا:
  - `POST /media/presign`: تحقق مستخدم نشط + quota يومية عبر دالة `reserve_upload_bytes` (موجودة أصلا في migration 004) + إدخال صف في `upload_reservations` و`media_assets` (status pending)، توليد object key بصيغة `{kind}/{uuid}.{ext}`، توقيع SigV4 PUT صالح 15 دقيقة (توقيع يدوي بـhmac/sha2 الموجودين أصلا — بلا crates جديدة). للمحادثات الخاصة: prefix `private-chat/`.
  - `POST /media/complete`: HEAD موقّع للتحقق من الحجم والوجود، تأكيد الصف، إرجاع `public_url` للعامة أو معرف داخلي للخاصة.
  - `GET /media/private/{key}`: تحقق أن الطالب طرف في محادثة فيها هذ الملف (نفس منطق LIKE الحالي ولكن على object key)، ثم redirect 307 لرابط GET موقّع 5 دقائق.
  - Caps: صور/منتج 16MB، ريلز 64MB (`STORAGE_UPLOAD_MAX_BYTES`)، شات 16MB. الأنواع مسموحة كيفما هي دابا.
- إلغاء: `POST /media/upload` (multipart) والـstatic serving ديال `/avatar` و`/comment` في `main.rs` (الكل ولا S3).
- Android `MediaStore`: المسار الأساسي كيولي presign → PUT بـ`@StorageClient` → complete → (نفس منطق إعادة استعمال presign عند retry في ReelOutbox كيبقى شغال). إلغاء الـmultipart fallback والـlatch ديال `presignUnavailable`.
- الروابط المخزنة في Postgres كتولي روابط S3 العامة مباشرة (`logo_uri`, `video_uri`...) — والخادم ما كيدوزش الحجم بتاتا.
**مخاطر واعرة هنا:** أسلوب عنوان Neon S3 (path-style مقابل virtual-host) — الخطة كتدير flag بيئي `STORAGE_VIRTUAL_HOST=0` قابل للتبديل بلا كود، والتحقق الأول كيكون بـPUT تجريبي واحد.
**تحقق من عندك:** رفع صورة منتج + ريلز + رسالة صوتية، والتأكد أن الرابط في الاستجابة كيفتح مباشرة من S3، وأن logging السيرفر ما فيه حتى بايت ديال الملف.

## Phase 3 — ضغط حقيقي بـMedia3 + إعادة تصميم ReelEditor
**الهدف:** ريلز مضغوطة فعلا بصورة واضحة، بشريط تقدم حقيقي، وواجهة نظيفة جديدة.
- ارتباط جديد media3-transformer (نفس رقم إصدار media3 الحالي) في `libs.versions.toml` + `app/build.gradle.kts`.
- `ReelVideoTranscoder` يعاد بناؤه: `probeVideo` كيبقى (حدود: 3 دقائق، 4K، حجم مدخل معقول)؛ الضغط كيولي بـTransformer: تصغير لأكبر حد 1280×720 مع الحفاظ على النسبة (أبعاد زوجية)، H.264 بمعدل بت تكيفي حسب الحجم الأصلي، صوت AAC 128k. تقدم حقيقي من `ProgressListener` (0..1) وقابل للإلغاء.
- خط النشر الجديد في الشاشة: اختيار الفيديو ← معاينة + عنوان/وصف/ربط منتج (بلا moderation، بلا frames strip) ← زر نشر ← **الضغط 0→70%** ثم **الرفع presign/PUT 70→100%** (نسبة بايتات حقيقية من CountingRequestBody) ← complete ← إنشاء صف الريلز (ظاهر مباشرة) ← انتقال لشاشة التتبع.
- إلا فشل Transformer على جهاز ما: fallback موثق = رفع الأصل إلا كان ≤ حد الرفع، وإلا رسالة خطأ واضحة (بلا ضغط وهمي).
- تصميم جديد كليا للشاشة: محرر بسيط ومهني (معاينة عمودية، حقول منظمة، شريط تقدم دائري/خطي واضح، حالة مناسبة للوضع الليلي/النهاري وRTL).

## Phase 4 — فصل Personal / Professional
**الهدف:** الحساب الشخصي ما ينشر والو أبدا — في الواجهة وفي الباك — والحساب التجاري عندو مساراتو الخاصة.
- Backend: تأكيد أن كل إنشاء/تعديل/حذف منتج وريلز كيمر بـ`require_professional` (الريلز تزادت في Phase 1؛ التحقق الكامل هنا).
- Android: حراسة الراوترات `AddProduct`/`ReelEditor`/`ContentManagement`/`Dashboard` — الشخصي كيتحول لشاشة ProfessionalMode. إزالة/إخفاء كل أزرار النشر من Profile والشاشات للشخصي. الـbottom bar الحالي (بلا + للشخصي) كيبقى كأساس، مع لمسات تصميمية كتفرق بصريا بين وضعي الحساب (بادج/ترويسة واضحة في Profile وDrawer).
**تحقق:** حساب شخصي جديد ما كيلقى حتى مدخل نشر في أي شاشة، ومحاولة API مباشرة كترجع 403 merchant_only.

## Phase 5 — Realtime
**الهدف:** الشات والنداءات صحيحة حتى لو توسع السيرفر.
- Fan-out عبر Redis pub/sub (`gs:ws:{user}`) إلا كان Redis موجود؛ fallback in-memory الحالي إلا ما كانش (مع توثيق أن Oracle بوحدو instance وحدة كافي).
- Presence فعلي: بث `user_online/user_offline` عند الاتصال/القطع لشركاء المحادثات (الواجهة أصلا كتعالجهم، الباك ما كانش كيصيفطهم).
- سقوف أمان: حجم إشارة call محدود، typing rate-limited لكل مستخدم، فصل عدادات socket ديال analytics على chat.
- إصلاح نداءات ringing: مهمة دورية (في نفس scheduler ديال Phase 1) كتحول المنتهية لـ`missed`.

## Phase 6 — PayPal حقيقي (Sandbox)
**الهدف:** مسار دفع واحد حقيقي، بلا أي كود fake.
- حذف `PAYPAL_FAKE_MODE` من الكود والـconfig والـ.env.example (الـcreate/capture/webhook الحاليين أصلا Orders API حقيقية مع تحقق توقيع webhook ومطابقة المبلغ/العملة — كيتقواو: رفض 400 عند mismatch بلاصت 200 صامت).
- Android: حذف أي تعامل مع حالة fake؛ مسار الشراء → approval → deep link capture (موجود ومتحقق من pending order) كيبقى.
- توثيق التحويل لـLive: `PAYPAL_MODE=live` + creds live فقط.
**تحقق من عندك (Sandbox):** إنشاء طلب ← موافقة بحساب Sandbox ← capture ← status active ← webhook كيوصل ← إلغاء كيرجع الحالة صحيحة.

## Phase 7 — TURN
- `.env`: `TURN_URLS` (udp+tcp)، `TURN_USER`، `TURN_PASS` (قيمة قوية كتولدها أنت)، `TURN_EXTERNAL_IP` = IP ديال Oracle.
- compose: خدمة coturn بالـprofile `turn` وبالمتغيرات الإلزامية؛ تعليق واضح بقائمة ports ديال Oracle Security List (3478 udp/tcp + 49152-65535 udp).
- الباك أصلا كيرجع TURN في ice-servers إلا كان مضبوط — بلا تغيير كود تقريبا، غير تحقق.
**تحقق:** نداء بين جوج شبكات مختلفة (Wi-Fi + 4G) كيتصل.

## Phase 8 — OTP حقيقي بـResend + إعادة تصميم شاشة الكود
- Backend: حقول Resend في Config؛ `send_email` كيتحقق من HTTP status وكيطبع الخطأ في اللوغ (بلا كود وبلا سر)؛ طلبات الاسترداد/التحقق كتحل المعرف بالبريد **أو** `phone_normalized` باش الرقم يخدم؛ إبقاء التخزين مشفر SHA-256 مع 5 محاولات/15 دقيقة؛ رسائل خطأ واضحة (`invalid_code` كتولي "رمز غير صحيح" في كل اللغات الأربع — مفتاح ترجمة جديد + اختبار parity كيحرص).
- شرط خارجي من عندك: التحقق من الدومين `ghassanstore.ma` في Resend (بلا هذشي، Resend كيرفض الإرسال لغير مالك الحساب).
- الواجهة `ForgotPasswordFlow`: بطاقة وحدة بحركة انزلاق أفقية (card slide) بين الحالات: الحقل (معرّف: بريد أو تيليفون — مع مفتاح لغة واسم ظاهر في نفس البطاقة) ← خانات الكود OTP ← كلمة سر جديدة ← نجاح. نفس النمط كيتطبق على EmailVerification إلا بقا الوقت.
**تحقق:** طلب رمز ← بريد كيوصل فعليا ← كود غلط = رسالة واضحة ← كود صحيح = كلمة جديدة كتخدم في login.

## Phase 9 — مسح أخير لكل الأخطاء المتبقية
- Android: إصلاح `loadOlderMessages` (الصفحة الأخيرة كتدخل وكتوسم exhausted)؛ `refreshOrders` كيجيب buyer+merchant؛ AuthViewModel theme/lang كيتحملو بشكل async بلا وميض؛ إزالة fallback الهوية الضعيف `token_` عند غياب sub.
- عشوائيات موثقة كتبقى كما هي بالقرار: Facebook الوهمي، tunnels دابا على Oracle ARCH.
- لائحة اختبار نهائية من عندك (تشغيل يدوي): تسجيل/دخول بكل الطرق، نشر منتج وريلز أونلاين/أوفلاين، شات WS + إرسال مؤجل، مكالمة صوت/فيديو عبر_TURN، OTP بريد كامل، PayPal sandbox كامل، شخصي ما ينشر والو، قتل Redis (rate limit كيبقى شغال بـin-memory).

## ملاحظات تنفيذ
- حتى migration مدمرة: الأعمدة والجداول ديال moderation وmedia القدامى كيبقاو في DB بلا استعمال، حتى يثبت أن الجديد خدام، عاد ممكن تنظيفهم بـmigration لاحقة منفصلة.
- كل Phase كتسالي كنوقف وكنعلمك بنتيجتها قبل ما نكمل اللي موراها.
- الترتيب قابل للتعديل، ولكن الاعتمادات ثابتة: Phase 2 (S3) قبل Phase 3 (الرفع بعد الضغط)، وPhase 0 قبل الكل.
