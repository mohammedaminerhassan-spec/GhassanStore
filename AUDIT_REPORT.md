# تقرير التدقيق العميق — GhassanStore Android + Drogon Backend

**تاريخ الفحص:** 15 أكتوبر 2026  
**نوع التدقيق:** Static code audit (قراءة الكود والإعدادات والربط بين الملفات).  
**الحكم التنفيذي:** المشروع فيه بنية وخيارات تقنية مزيانة، ولكن ما زال ما نقدرش نصنفه Production-ready قبل إصلاح مشاكل النشر والمزامنة والـ Reels والـ moderation والتخزين، ثم تشغيل اختبارات حقيقية.

## 1. حدود الفحص واللي تأكد فعلاً

- الـ ZIP تفتح بنجاح. البنية الرئيسية فيها تطبيق Android بلغة Kotlin، وBackend بلغة C++/Drogon، وملفات Compose/Docker، و22 ملف SQL ضمن migrations/schema.
- فالمراجعة الإحصائية: حوالي 204 ملف Kotlin فـ main source، و30 ملف C++ `.cc`، و33 header، و22 ملف SQL. هاد الأرقام كتصف الملفات، ماشي قياساً للجودة أو الأداء.
- قارنت 86 تعريف Retrofit فـ Android مع مسارات Drogon الموجودة: **ما بان حتى اختلاف مباشر فـ أسماء الـ route/methods بعد توحيد الصيغ**. هاد الاختبار كيثبت تطابق أسماء المسارات فقط؛ ما كيثبتش تطابق كل JSON field أو سلوك endpoint.
- لقيت 8 ملفات Android tests، ولكن ما لقيتش ملفات C++ tests ضمن الـ Backend.
- حاولت تشغيل `bash gradlew testDebugUnitTest --offline --no-daemon`، ولكن Gradle Wrapper حاول يحمّل Gradle 9.4.1 وما قدرش يوصل لـ `services.gradle.org` بسبب `UnknownHostException`. **بالتالي الاختبارات والبناء ما تشغلوش، وما كاين حتى ادعاء بأن التطبيق أو السيرفر كيتجمعو بنجاح.** كذلك ما تشغلش backend ضد PostgreSQL/Neon أو Redis أو Agora/FCM/PayPal حقيقيين.
- ما درتش benchmark فعلي للـ latency أو RAM/CPU أو APK size. هاد الأرقام خاصها تشغيل وقياس؛ ما غاديش نخترع نسباً أو نجوم أداء من الكود بوحده.

## 2. لائحة المشاكل بالأولوية

### P1 — مانع قبل الإطلاق العام

#### 2.1 بيئة الإنتاج تقدر تتشغل كـ dev من ملف الإعدادات المثال
**الملفات:** `backend/.env.example:1-5`، `backend/docker-compose.yml:152`، `backend/src/main.cc:104-128,199-247`.

`.env.example` فيه `DEPLOY_ENV=dev`، وCompose كيحوّل `DEPLOY_ENV` إلى `ENV` داخل الكونتينر. كود `main.cc` كيستعمل `ENV=prod` أو flags أخرى باش يفعّل بعض حواجز الإنتاج (بحال التحقق الصارم من JWT secret ومتطلبات قاعدة البيانات). إذا تنسخ المثال إلى `.env` ديال النشر وتنسى تبدل القيمة، فالسيرفر يقدر يخدم بوضع dev وتكون حواجز الإنتاج أقل صرامة. التعليق أعلى المثال كيعطي إحساساً معاكساً لهاد السلوك.

**الإصلاح:** خَلّي المثال `DEPLOY_ENV=prod` أو افصل ملفات dev/prod، وخلّي Compose يرفض الإقلاع إذا ما كانتش بيئة الإنتاج مضبوطة صراحة. زِد validation/health check كيأكد `ENV=prod` قبل فتح الخدمة للعامة.

#### 2.2 تحويل الفيديو فـ Android فيه استعمال غير صحيح للـ Media3 Transformer
**الملف:** `app/src/main/java/com/example/data/media/FFmpegEngine.kt:141-222,236-310,470-510`.

`prepareReelVideo()` و`prepareReelVideoCompact()` كيتنفذو داخل `Dispatchers.IO`. `runTransformer()` كينشئ `Transformer` تما، ومن بعد كينادي `start()`, `getProgress()` و`cancel()` من نفس IO dispatcher. إذا الـ Transformer كيستعمل application main Looper (وهو الافتراضي فحالة thread بلا Looper)، فالنداءات من IO ماشي من الـ Looper ديالو كتخالف شرط Media3، وقد ترمي `IllegalStateException` أو تفشل إعادة الترميز. الكود كيلتقط الخطأ وكيحوّلو إلى نتيجة فشل، لذلك المشكل غالباً غادي يبان كفشل في نشر Reels اللي كتحتاج ضغط/تحويل.

**الإصلاح:** عيّن Looper واضح باستعمال `Transformer.Builder.setLooper(...)`، ونفّذ جميع استدعاءات Transformer (`start/getProgress/cancel`) على نفس الـ Looper/dispatcher. خلي التشفير الداخلي ديال Media3 يخدم فالخلفية كما مصمم. زِد اختبار جهاز حقيقي لملف portrait وlandscape، ماشي unit test فقط.

#### 2.3 شرط أبعاد الفيديو كيتعامل مع Portrait كأنه Landscape
**الملف:** `FFmpegEngine.kt:271-278`.

الشرط الحالي هو `origHeight <= REEL_MAX_SHORT_EDGE && origWidth <= REEL_MAX_LONG_EDGE`. فالفيديو العمودي العادي، `height` هو الجانب الطويل؛ لذلك فيديو بحجم 360×640 مثلاً كيعتبر محتاج تحويل حتى إلا كان أصلاً صغيراً. `Presentation.createForShortSide(480)` يقدر حتى يرفع الجانب القصير من 360 إلى 480، وهي زيادة غير ضرورية فالحجم والـ CPU وممكن تزيد حجم الملف بدل ما تنقصه.

**الإصلاح:** استعمل `shortEdge = min(width,height)` و`longEdge = max(width,height)`، وقارن القصير مع 480 والطويل مع 854 وFPS مع 30. ما تديرش upscale إلا كان عندك سبب واضح. دير اختبار لمقاسات portrait/landscape وملفات بأحجام مختلفة.

#### 2.4 إضافة المنتج كتعلن النجاح قبل تأكيد السيرفر، وما كايناش مزامنة موثوقة للمنتجات المعلقة
**الملفات:** `app/src/main/java/com/example/data/repository/ProductStore.kt:54-175,360-446`؛ `ProductViewModel.kt:187-217`.

`addProduct()` كيدير رفع الوسائط وإنشاء المنتج داخل `appScope.launch` منفصل، بينما الدالة الأصلية كتقدر ترجع للـ ViewModel قبل ما يكمل الطلب. فالـ ViewModel كيتنادى `clearDraft()` بعد رجوع الدالة، ماشي بعد تأكيد السيرفر. إذا فشل الرفع أو الـ API، الكود كيدير إدراجاً محلياً بمعرّف `local_...`، وكيخبي الاستثناء. `syncProductsFromServer()` كيجبد المنتجات من السيرفر وكيعمل upsert ليها؛ ما بانش فيه مسار كيرفع local pending products إلى السيرفر. النتيجة المحتملة: البائع يشوف المنتج فالتطبيق ديالو، ولكن ما يتسجلش فـ Neon وبالتالي ما يشوفوهش المشترون من الأجهزة الأخرى.

كاين كذلك تحقق كيعتبر URL الفارغ مقبولاً (`isServerUrl("") == true`)، وبالتالي فشل رفع الصورة ممكن يدوز إنشاء المنتج بلا صورة بلا خطأ واضح.

**الإصلاح:** خلي نتيجة الإضافة `Result` صريحة: `pending_upload / uploaded / failed`. خزن عملية الإنشاء والوسائط فـ outbox بقاعدة Room، ورفعها بـ WorkManager مع retries وقيود network، واستعمل product ID ثابت idempotent من البداية. ما تمسحش draft حتى يتأكد السيرفر، وما تعرضش رسالة نجاح نهائي قبل ذلك. دير validation أن الصورة المطلوبة فعلاً عندها URL صالح.

#### 2.5 النشر Offline ديال الـ Reel غير محفوظ كطابور نشر
**الملفات:** `app/src/main/java/com/example/ui/screens/ReelEditorScreen.kt:~270-330`، `app/src/main/java/com/example/data/repository/ReelStore.kt:35-80,119-182`، `app/src/main/java/com/example/data/sync/SyncWorker.kt:90-103`.

واجهة تحرير الـ Reel كتقول: «تم الحفظ محليًا — سيُنشر تلقائيًا عند الاتصال». لكن `ReelStore.syncReelsFromServer()` كيجبد Reels من السيرفر وكيزامن Room؛ ما كيرفعش الـ Reels المحلية اللي مازال ما تصيفطاتش. ومسار `addReelDirectly()` كيستعمل `appScope.launch` وكيبتلع الاستثناءات بلا queue durable. إذن وعد النشر التلقائي ما عندوش implementation كافي.

**الإصلاح:** زِد جدول outbox للـ Reels فيه حالة صريحة (draft/queued/uploading/published/failed)، واستعمل WorkManager لرفع الملف ثم thumbnail/audio ثم إنشاء الـ Reel، بنفس ID وبـ idempotency، وحافظ على الحالة عند قتل التطبيق أو إعادة تشغيل الجهاز. UI خاصها تفرّق بين «محفوظ محلياً» و«منشور».

#### 2.6 الـ moderation ديال Reels fail-open، وتحليل الصور غير مفعّل فعلياً
**الملفات:** `backend/src/controllers/ReelController.cc:418-475`؛ `backend/src/controllers/AiController.cc:94-135,253`؛ `backend/src/services/GroqService.cc:142-235`.

الـ Reel كيتسجل `is_visible=true` والـ API كيرجع `published` قبل ما تكتمل مراجعة النص. إذا ما كانش Groq key، أو فشل provider، أو تعمر طابور AI، الكود كيخلي الـ Reel ظاهر. هادشي اختيار واضح فالكود، ولكن ما كيناسبش نظام كيعتبر moderation شرطاً قبل النشر. وزيادة على ذلك، المراجعة الحالية كتفحص النص (title/category/description)، وما كتحللش فعلياً محتوى الفيديو أو الصورة.

`visionAnalyze()` كيرجع scores ثابتة و`model=heuristic-stub-v1` و`availability=disabled`، وما كيفكّش الصورة ولا كيحللها. `productAnalyze()` كيعطي scores على أساس طول العنوان والوصف ووجود الصورة، وثلاثة أعلام بحال `appears_fake` و`is_blurry` و`is_duplicate` ثابتة `false`. هادي heuristics، ماشي AI vision/model فعلي.

**الإصلاح:** خزن المنشور `pending_moderation` و`is_visible=false` حتى ترجع نتيجة إيجابية؛ استعمل queue durable فيها retries وdead-letter/manual review. إذا تعطلت خدمة moderation، ما تعرضش المنشور كأنه مقبول نهائياً. للصور والفيديوهات خاص pipeline بصري حقيقي أو توضيح صريح للمستخدم أن الفحص غير متاح. حافظ على labeling ديال heuristic فـ UI وما تقدّمش النتائج كحقائق.

#### 2.7 ما كاينش مسار رفع فعلي إلى Cloudflare R2؛ التخزين ديال Backend محلي
**الملفات:** `backend/src/controllers/MediaController.cc:104-231`؛ `backend/src/utils/MediaCleanup.h:9` و`MediaCleanup.cc:115-145`؛ `backend/docker-compose.yml:215,256,263-289`؛ `app/src/main/java/com/example/data/media/CloudinaryUploader.kt:20-89`.

الـ Backend كيحفظ الملف فـ `/app/uploads/products` أو `/app/uploads/private`، وكيكتب `StorageKind::Local`. enum فيه `Local` و`Cloudinary` فقط. الـ Cloudflare الموجود فـ Compose هو `cloudflared` tunnel كيوصل الـ domain بالـ origin؛ ماشي R2 object storage. حتى `CDN_BASE_URL` غير كيبني URL قدّام المسار المحلي، وما كيرفعش الملف لشي bucket.

فالـ Android كاين رفع مباشر إلى Cloudinary (public assets) وfallback للرفع عبر Backend، والحد لكل ملف 16 MiB. اسم unsigned upload preset كيتضمّن فـ APK، وهذا متوقع فـ unsigned uploads ولكن ما خاصوش يتعامل كسر.

**الأثر:** تخزين الملفات كيبقى مربوطاً بالـ disk volume ديال السيرفر؛ توسعة أكثر من replica، durable retention، ومشاركة media بين instances كتحتاج حلّ تخزين مشترك. وإذا تزاد الضغط على الفيديوهات، الـ origin bandwidth والـ disk I/O كيولّيو نقط اختناق. كذلك كل ملف أكبر من 16 MiB مرفوض من مسار CloudinaryUploader والـ Backend؛ حتى بعد الضغط ما كاينش ضمان أن كل فيديو غادي يهبط تحت هاد الحد.

**الإصلاح المقترح:** إلى بغيتي R2 فعلاً، دير endpoint مصادق عليه كيعطي presigned `PUT` قصير الصلاحية، يقيّد bucket/key/content type/size؛ Android يرفع مباشرة إلى R2، ثم ينادي endpoint finalize باش يسجل metadata وملكية الأصل فـ PostgreSQL. خزّن public media فـ CDN domain وخلّي private chat media محمي بروابط موقّعة قصيرة أو download endpoint مصادق عليه. لا تمرّرش بايتات الفيديو الكبيرة عبر RAM ديال Backend بلا داعٍ. راجع Cloudinary unsigned preset وخليه محدوداً بالأنواع والتحويلات والمجلدات؛ استعمل signed upload حيث تحتاج تحكماً أكبر.

#### 2.8 إعدادات worker pools فـ `.env.example` كتطلق خيوط كثيرة مقارنة بـ 4 CPUs
**الملفات:** `backend/.env.example:20-48`؛ `backend/src/utils/WorkerPools.cc:44-81`؛ `backend/docker-compose.yml:141-147` و`backend/src/main.cc:265-280`.

قيم المثال كتجمع إلى **58 worker threads** موزعة على 15 pools، وزيد عليهم `DROGON_THREADS=4`، رغم أن backend container محدد بـ 4 CPUs. القيم الافتراضية داخل C++ أخف (حوالي 31 worker thread، ثم Drogon)، ولكن environment variables الموجودة فـ `.env` هي اللي كتغلب. Oversubscription كتقدر تزيد context switches وRAM ديال stacks والتنافس على CPU، خصوصاً فعمليات auth/hash وDB/AI؛ العدد بوحده ما يثبتش البطء، لكنه إعداد غير متوازن محتاج benchmark.

**الإصلاح:** بدا بإعداد صغير مناسب لأربع vCPU، قلل pools أو دمج اللي عندها نفس طبيعة العمل، وفرّق بين CPU-bound وI/O-bound، وراقب queue length وactive threads و503 وlatency p95/p99. ما تزِدش `DB_CONNS` عشوائياً، خصوصاً مع Neon/PgBouncer كما كيحذر المثال نفسه.

### P2 — مشاكل مهمة بعد معالجة الـ P1

#### 2.9 WebSocket fan-out ما كيوصلش لجميع الـ Backend replicas
**الملف:** `backend/src/controllers/ChatWsController.cc:786-831`.

`sendToUser()` كيوصل للاتصالات المحلية وإذا لقا حتى target محلي كيرجع قبل نشر الرسالة فـ Redis `ws_fanout`. فحالة Backend واحد، هادشي كيخدم محلياً. لكن إذا نفس المستخدم مفتوح على instance B، والـ request وصل لـ instance A اللي عندها connection كذلك، instance B ما كتتوصلش بالحدث. إذن كاين خلل عند scale-out أفقي.

**الإصلاح:** انشر fan-out لكل event عبر Redis مع `origin_instance_id` أو آلية تمنع duplicate محلي، وخلي كل instance يبعث فقط لاتصالاته. Redis Pub/Sub مناسب للتنبيه الآني ولكنه ماشي queue durable؛ قاعدة PostgreSQL هي المصدر النهائي للرسائل، وخاص reconnect يعمل history sync.

#### 2.10 تحديث المنتج يقدر يخلي Room تعرض البيانات القديمة
**الملف:** `app/src/main/java/com/example/data/repository/ProductStore.kt:195-220,269-307`.

بعد نجاح update في السيرفر، `updateProduct()` كينادي `fetchProductById()`؛ هاد الدالة كترجع المنتج من Room مباشرة إذا كان مخزوناً محلياً (`line 271`) وما كتجلبش النسخة الجديدة من الشبكة. حيث `fresh != null`، `updateProduct()` ما كتكتبش التغييرات المحلية، فالواجهة تقدر تبقى كتعرض القيم القديمة حتى تجي مزامنة لاحقة.

**الإصلاح:** حدّث Room بالمنتج المعدّل بعد نجاح الـ API، أو اجلب من الشبكة بشكل صريح وتأكد أن مصدر البيانات network قبل upsert. رجّع نتيجة update للـ UI وبيّن الفشل بدلاً من إسكات الاستثناء.

#### 2.11 وسائط المنتج المرفقة فـ `reelsUri` ما بايناش كتترفع مع إنشاء المنتج
**الملف:** `ProductStore.kt:70-72,129-160,177-192`.

الدالة كتنسخ `reelsUri` للـ storage المحلي، ولكن فمسار إنشاء المنتج كتترفع الصورة الرئيسية والصور الإضافية وصورة barcode، وما بانش أن `persistentReelsUri` كتترفع مع هاد الملفات أو كتتبعت فـ `CreateProductRequest`. من بعد كيدير `ReelEntity` محلي. خاص التأكد واش المقصود فيديو محلي للمنتج فقط أم Reel عام؛ بالشكل الحالي، ما خاصناش نفترض أن هاد الفيديو غادي يبان لباقي المستخدمين.

**الإصلاح:** فصل واجهة «فيديو المنتج» عن «Reel منشور»، وارفع كل نوع فالمسار الصحيح قبل حفظ الـ metadata. لا تستخدم `content://` أو مسار محلي كـ URL عمومي.

#### 2.12 Cloudinary preset موجود بالـ Client — يلزمو تقييد وحماية من الإساءة
**الملف:** `app/src/main/java/com/example/data/media/CloudinaryUploader.kt:40-75` و`app/build.gradle.kts:60-87`.

`CLOUDINARY_UPLOAD_PRESET` مضمّن داخل `BuildConfig` وبالتالي قابل للاستخراج من APK. هادشي ماشي API secret، ولكن أي شخص يعرف unsigned preset يقدر يجرب upload خارج التطبيق. الكود كيتحقق من الحجم محلياً، لكن هاد التحقق سهل التجاوز من عميل مخصص.

**الإصلاح:** قيد preset داخل لوحة Cloudinary بالـ allowed formats والمجلدات والتحويلات/الـ moderation حسب المتاح، راقب الاستهلاك ودوّر preset إذا وقع abuse. لا تضع API secret فـ APK. إلى كان محتاج تحكم صارم، ولّد توقيع الرفع من السيرفر.

#### 2.13 المكالمات ما عندهاش transition server-side واضح إلى `missed`
**الملفات:** `backend/src/controllers/CallController.cc:105,209-252`، `backend/database/schema.sql:281-298`.

الـ schema كيسمح بحالة `missed`، ولكن ما لقيتش من خلال البحث انتقالاً من `ringing` إلى `missed` أو job ينظف المكالمات اللي فات عليها وقت الرنين. التطبيق كينهي notification محلياً بعد 60 ثانية، لكن هذا بوحده ما كيغيّرش حالة السجل فـ PostgreSQL إذا ما جا حتى response من أحد الطرفين.

**الإصلاح:** خزّن `ring_expires_at`، وjob/worker ينقل المكالمات الفائتة إلى `missed` ويحدّث الطراف ويمنع إصدار Agora token لقناة انتهى وقتها.

#### 2.14 push ديال المكالمة كيقدر يضيع إذا طابور الإشعارات عامر
**الملف:** `backend/src/controllers/CallController.cc:126-132`.

`notificationPool().enqueue(...)` كيُستدعى لكل FCM token، لكن النتيجة (accepted/rejected) ما كتتراجعش وما كاينش retry durable فهاد المسار. فحالة queue saturation، اتصال WebSocket يقدر يوصل للمستخدم المتصل، ولكن push للمستخدم اللي التطبيق عندو مسدود يقدر ما يتبعتش.

**الإصلاح:** افحص `enqueue`، سجّل failure metrics، وخزّن الإرسال فـ queue قابل لإعادة المحاولة، مع dead-letter وexpiration مناسبين للمكالمات.

#### 2.15 فهارس PostgreSQL فيها تكرار محتمل يرفع كلفة الكتابة والتخزين
**الملفات:** `backend/database/schema.sql:409-413`؛ `backend/database/02_hardening.sql:29-30`.

`idx_products_title_trgm` و`idx_products_title_trgm2` كيبانو فهارس GIN على `products.title` بنفس `gin_trgm_ops`، ونفس الشيء للـ description. إذا تطبقو بجوج في قاعدة البيانات، هاد التكرار يزيد مساحة الفهارس وكلفة INSERT/UPDATE بلا فائدة واضحة.

**الإصلاح:** شوف `pg_indexes` و`pg_stat_user_indexes` وquery plans فـ Neon قبل أي حذف، ثم حيّد الفهرس المكرر عبر migration آمنة. ما تديرش DROP مباشرة بلا فحص استعمال الإنتاج.

#### 2.16 إعداد direct CMake build فيه مرجع إلى `config.json` غير موجود فـ الـ ZIP
**الملفات:** `backend/CMakeLists.txt` في POST_BUILD copy؛ `backend/config.json.template`؛ `backend/Dockerfile` ينشئ `config.json` من الـ template.

البناء داخل Docker كينشئ `config.json` قبل CMake، أما البناء المحلي المباشر من المصدر فيقدر يفشل فخطوة copy لأن الملف الموجود فالمصدر هو `config.json.template` فقط.

**الإصلاح:** خلّي CMake ينسخ الـ template أو أنشئ ملف build-time، وما تربطش إعدادات خاصة بالإنتاج داخل artifact مبني. Docker build ما تأكدش هنا بسبب عدم توفر الشبكة والاعتماديات.

#### 2.17 Debug OkHttp interceptor كيعامل أي Host كـ first-party
**الملف:** `app/src/main/java/com/example/core/di/NetworkModule.kt:238-275`.

فـ `BuildConfig.DEBUG`، `isFirstPartyHost()` كيرجع `true` لأي hostname، ومن بعد interceptor يقدر يضيف access token لأي request غير public مرّ من نفس OkHttp client. ما تأكدش أن الـ API الحالية كتبعث token لمضيف خارجي، لذلك هادي **مخاطرة latent** أكثر من كونها ثغرة مستغلة مثبتة.

**الإصلاح:** حتى فـ debug، قيد host إلى `BuildConfig.BASE_URL` أو loopback/LAN مُصرّح بهم؛ ما تخليش كون البناء debug يلغي host allowlist.

### P3 — جودة وصيانة

#### 2.18 تعليقات حجم APK كتذكر FFmpegKit مع أن مسار الضغط الظاهر يستعمل Media3 Transformer
**الملفات:** `app/build.gradle.kts:148-194`؛ `FFmpegEngine.kt`.

الكود ديال `FFmpegEngine` اللي شفت كيستعمل Media3 Transformer و`MediaMetadataRetriever`، وما لقيتش dependency مباشرة لـ FFmpegKit فـ version catalog/dependencies. ممكن المقصود مكونات native ديال Agora، لكن التعليق الحالي خاصو يتصحح باش ما يضللش قرار تقليل الحجم.

#### 2.19 الواجهات خاصها حالة مزامنة صريحة
إضافة المنتج والـ Reel كيعتمدو على `appScope.launch` و`catch` فارغ فبعض الحالات. حتى مع UI جميل، غياب حالات واضحة (محلي، كيرفع، منشور، فشل، إعادة المحاولة) كيعطي للمستخدم إحساساً أن العملية نجحات وهي ما زالت غير محلية. هادي مشكلة UI/UX ومنطق، ماشي ألوان فقط.

## 3. شنو مزيان فالمشروع؟

- **الـ API surface:** مطابقة أسماء الطرق بين Retrofit وDrogon كانت مزيانة فالفحص الثابت. ما لقيتش mismatch مباشر فالمسارات اللي قارنت.
- **Chat persistence:** الرسالة النصية كتتخزن فـ PostgreSQL transaction قبل fan-out؛ كاين conversation sequence وidempotency key. Android كيدير optimistic message وكيحيدها ويعرض خطأ إذا فشل طلب الإرسال، ثم كيدير history sync بعد النجاح.
- **Authorization:** بعض المسارات الحساسة كتتحقق من العضوية/الطرف، ومثال ذلك إصدار Agora token كيتحقق من مشاركة المستخدم فالمكالمة بحالة `ringing/accepted` قبل إصدار token.
- **Payments:** المبلغ وخطة الاشتراك كيتحددو من السيرفر، capture كيتحقق من ownership ومن القيمة/currency ومرجع المستخدم، وكاين webhook signature verification وevent ID checks. هادها أساس مزيان، ويبقى خاص اختبار التكرار/التزامن وحالات provider الحقيقي.
- **Media upload:** كاين JWT authentication، rate limit، سقف حجم، filename/path checks، file-signature validation، quota reserve وprivate-media access check. هاد الضوابط مزيانة لمسار local upload، رغم أن storage architecture ما زالت ماشي R2.
- **HTTP client backend:** `HttpClient` كيضبط timeouts والتحقق TLS ويمنع redirects غير الضرورية ويحط حد لحجم الاستجابة.
- **Worker queues:** `AsyncWorker` عندو queue capacity وكيقدر يرفض العمل الزائد بدلاً من تضخيم queue بلا حدود؛ `RequestOffload` يرجع 503 عند saturation. خاص غير monitor/retry للمهمات اللي ما خاصهاش تضيع.
- **Redis:** كاين cache L1/L2 واستخدام لـ Redis فبعض paths؛ السقوط إلى cache محلي مفيد للاستمرارية، ولكن Redis Pub/Sub ماشي بديل عن queue durable.
- **Android libraries:** Retrofit + OkHttp + Moshi، Room/Paging، Coroutines، Coil وMedia3 اختيارات معقولة لهذه الوظائف. ما بانش سبب مقنع لتبديل Retrofit إلى Ktor أو Room إلى مكتبة أخرى فقط على أساس السرعة؛ مشاكل الـ data flow والمزامنة أهم بكثير من تبديل المكتبة.
- **App size:** Gradle عندو ABI splits، واستثنى عدد من Agora extensions غير المستعملة. خاص قياس APK/AAB بالحجم الحقيقي قبل أي إزالة أخرى، لأن حذف codec/native library ضروري يقدر يكسر المكالمات على أجهزة معينة.

## 4. التقييم حسب طلبك

| المجال | نتيجة الفحص الثابت | ملاحظات مهمة |
|---|---|---|
| Backend speed / CPU / RAM | غير مقاس فعلياً | thread count فالمثال مبالغ فيه بالنسبة لـ 4 vCPU، خاص benchmark |
| HTTP / API | المسارات متوافقة مبدئياً | JSON fields والحالات الطرفية محتاجة integration tests |
| PostgreSQL / Neon | أساس جيد وفهارس كثيرة | indexes مكررة محتملة؛ خاص `EXPLAIN (ANALYZE, BUFFERS)` على بيانات واقعية |
| Redis | cache موجود | WebSocket cross-instance fan-out غير صحيح حالياً؛ Pub/Sub غير durable |
| Media upload | Cloudinary + local fallback | ما كاينش R2 upload implementation؛ cap 16 MiB؛ offline media queue ناقص |
| Reels | backend create/list موجود | transformer threading، شرط portrait، offline queue وmoderation blockers |
| Chat | persistence/idempotency جيدان | WS fan-out على عدة instances فيه bug؛ offline outbox ما تأكدش كحل دائم |
| Agora / FCM | مسارات token/call/push موجودة | status `missed` cleanup غائب وenqueue ديال push ما كيتراجعش |
| Google login | تحقق server-side موجود | اختبار حقيقي مطلوب مع Google cert rotation/audience/config الإنتاج |
| Payments | فيها safeguards أساسية | يلزم اختبار sandbox/live end-to-end وتأكيد الإعداد `PAYPAL_MODE=live` فالإنتاج |
| AI / moderation | Groq text moderation + heuristics | vision placeholder؛ publication fail-open؛ ماشي moderation بصري حقيقي |
| Android UI/UX | تمت مراجعة مصادر التنقل/الشاشات والمنطق الثابت | ما كاينش run على emulator؛ ما نقدرش نؤكد pixel-level design أو كل click flow |
| GPU | ما لقيتش inference GPU محلي فـ Backend | استدعاءات AI خارجية؛ تحويل الفيديو كيجري على جهاز Android وMedia3/codec، وليس على GPU السيرفر |

## 5. إصلاحات مقترحة بالترتيب

1. **تثبيت production configuration**: `DEPLOY_ENV=prod` enforced، وفشل إقلاع إذا كانت أسرار/قيم الإنتاج ناقصة.
2. **إصلاح `FFmpegEngine`**: thread/Looper صحيح ثم اختبارات على portrait، landscape، ملف صغير، ملف كبير، وأجهزة ضعيفة.
3. **بناء Outbox موحّد durable** للمنتجات والـ Reels ورفع الميديا؛ لا تحذف draft قبل تأكيد الخادم؛ WorkManager retries مع idempotency.
4. **تغيير moderation state machine** إلى pending → reviewed → published/rejected، وعدم ترك المحتوى عاماً بسبب outage إذا كانت المراجعة شرطاً.
5. **تصميم التخزين النهائي**: R2 أو Cloudinary بقرار معماري واضح؛ signed/presigned upload، metadata فـ Neon، وCDN للـ public media؛ إبقاء private chat media محمية.
6. **ضبط thread pools** بناءً على CPU/memory budget والقياس، ومراقبة queue saturation و503.
7. **إصلاح WebSocket distributed fanout** قبل تشغيل أكثر من instance، وإضافة انتهاء صلاحية للمكالمات وdurable FCM retry.
8. **تنظيف index redundancy بعد قياس الإنتاج**؛ اختبر خطط البحث/المنتجات والـ feed/chat.
9. **الاختبارات:** شغّل Android unit tests/build على بيئة فيها Gradle dependencies، ابنِ C++ backend داخل Docker، أضف C++ unit/integration tests، ثم سيناريوهات end-to-end تشمل login، إنشاء منتج، upload، Reel، chat بين جهازين، incoming call والتطبيق مغلق، payment، وفشل Groq/Redis/Neon.
10. **Benchmark قبل أي ادعاء سرعة:** اختبر بمزيج واقعي وبيانات مختلفة، سجّل throughput وp50/p95/p99 وCPU/RSS وDB pool waits وRedis hit-rate وqueue depths. قارن إعدادات thread pools وstorage/CDN؛ ما تعتمدش على benchmark صغير واحد.

## 6. توصية نهائية

**ما نوصيش دابا بإعادة كتابة المشروع أو تبديل Drogon أو Retrofit أو Room لمجرد السرعة.** الأولوية هي إصلاح المنطق اللي كيخلي النتائج المحلية ما توصلش للسيرفر، معالجة Reels، التخزين الحقيقي للوسائط، moderation، وإعدادات الإنتاج. من بعد، دير benchmark على البنية المصححة باش نعرفو واش Drogon/PostgreSQL/Redis فعلاً هما bottleneck ولا المشكل فالإعدادات أو الشبكة أو رفع الفيديو.

### مراجع تقنية استُعملت لتأكيد سلوك المكتبات

- Android Media3 Transformer thread model: https://developer.android.com/reference/androidx/media3/transformer/Transformer
- Cloudflare R2 S3 compatibility: https://developers.cloudflare.com/r2/api/s3/api/
- Cloudflare R2 presigned upload URLs: https://developers.cloudflare.com/r2/api/s3/presigned-urls/
- Cloudinary uploads and unsigned preset security: https://cloudinary.com/documentation/upload_images
