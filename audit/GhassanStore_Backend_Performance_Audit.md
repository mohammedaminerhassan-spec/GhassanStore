# تقرير التدقيق التقني المفصل — GhassanStore

**النطاق:** أداء الـ Backend بـ C++/Drogon، استهلاك CPU وRAM، الطوابير والـ worker pools، PostgreSQL، Redis، Docker/Nginx، التخزين والوسائط، وصحة تكامل API مع Android.  
**التاريخ:** 17 أكتوبر 2026.  
**المصدر:** الأرشيف `jdm-Ghassanstore-e-commerce-main(2).zip` الذي تم استخراجه محلياً.  
**حالة تغييرات المصدر:** لم يتم تعديل أي ملف من المشروع الأصلي. التقرير وملفات Skills منفصلة عنه. هذا تدقيق ساكن مفصل موجّه لمسارات عالية الخطورة والأداء، وليس ادعاءً بأن كل سطر تم اختباره ديناميكياً؛ لا تتوفر بيئة التشغيل والاعتماديات اللازمة لإثبات ذلك هنا.

## 0. خلاصة تنفيذية صريحة

المشروع ليس مجرد هيكل فارغ: فيه Backend حقيقي بـ Drogon، Controllers، PostgreSQL وSQL migrations، Redis cache، worker pools، Nginx، Docker Compose، وتكاملات خارجية، كما أن CMake مجهز بخيارات بناء Release وتحسينات أخرى. كذلك، أغلب مسارات API التي تمت مقارنتها مع ملفات Retrofit ذات الصلة لها نظير واضح في الـ Backend. لذلك لا يوجد أساس لقول إن المشروع كله سيئ أو أن كل المسارات غير متطابقة.

لكن التدقيق الساكن كشف مشاكل منطقية وتعارضات إعدادات حقيقية يجب علاجها قبل الاعتماد على ادعاء تحمّل ضغط كبير. أبرزها: مسارات المنتجات لا تستبعد المنتجات المخفية/المعلّقة؛ مسار migration يستخدم وظيفة غير متاحة في PostgreSQL 15 الذي يعرّفه Compose المحلي؛ سياسة ذاكرة Redis متضاربة مع حد ذاكرة الحاوية المعلن؛ تحليل الصور يحتوي Stub صريحاً أو يرسل وصفاً نصياً فقط؛ التخزين الحالي يكتب إلى القرص المحلي حتى لو تم ضبط اسم متغير CDN؛ وWebSocket لديه حد اتصالات ثابت مقداره 8,000 في العملية.

**لا يمكن من هذا التدقيق الساكن تأكيد أن الخادم ينهار تحت الضغط أو أنه سيتحمل/لن يتحمل عدداً معيناً من RPS.** لا توجد نتائج قياس على VM الفعلية، ولم يمكن بناء Backend في بيئة التدقيق لأن اعتماديات Drogon وmimalloc غير مثبتة هنا، كما أن أدوات Docker/psql/redis-cli غير متاحة. لذلك أميز أدناه بين: (أ) خلل ظاهر مباشرة في الكود/الإعداد، (ب) خطر مرجح يحتاج اختبار تشغيل، (ج) تحسين مقترح يحتاج Benchmark.

### أعلى الأولويات

1. **P0 — تصحيح شروط ظهور المنتجات والـ moderation** في كل الـ public reads، بما في ذلك تفاصيل المنتج والبحث والتوصيات. هذا خلل صحة/خصوصية عرض، لا مجرد تحسين أداء.
2. **P0 — توحيد نسخة PostgreSQL مع الـ migrations** وتجربة إنشاء قاعدة جديدة من الصفر بملف Compose الفعلي.
3. **P0 — حسم نموذج التخزين:** حاليّاً رفع الوسائط محلي؛ ضبط `CDN_BASE_URL` وحده لا يرفع المحتوى إلى Cloudflare R2 أو أي object storage.
4. **P1 — معايرة Redis والذاكرة الفعلية** وحسم ما إذا كانت قيود `deploy.resources` مفعّلة في بيئة Compose المستخدمة.
5. **P1 — توضيح ميزات الصور غير المكتملة** وعدم عرض نتيجة ثابتة على أنها تحليل فعلي.
6. **P1 — مراقبة الطوابير والـ pool saturation** وضبط أحجامها حسب الذاكرة والـ latency، وليس فقط عدد عناصر الطابور.
7. **P1 — فصل اختبارات WebSocket connections عن HTTP RPS** والتحقق من حد الـ 8,000 اتصال وإعدادات Nginx وfile descriptors.
8. **P1 — إضافة Benchmark + observability قابلة لإعادة الإنتاج** قبل أي استبدال مكتبات أو تغييرات واسعة.

---

## 1. المنهجية، ما تم فحصه، وما لم يتمكن التدقيق من إثباته

### 1.1 جرد الأرشيف

الأرشيف المستلم فُكّ إلى مجلد عمل منفصل. الجرد الأولي أظهر **362 ملفاً تقريباً، وحجم محتوى مفكوك نحو 6.6 MB، و102 ملفاً ضمن Backend، و65 ملف مصدر Backend، ونحو 200 ملف Kotlin**. عدد السطور التي جرى عدّها في مجموعة Backend C++/SQL والإعدادات كان قرابة 15 ألف سطر؛ الرقم تقديري ويتغير حسب امتداد الملفات التي تدخل في العد. لا يوجد APK/AAB ضمن هذا الأرشيف نفسه، مع أن المستخدم ذكر أن لديه بناء Release ناجحاً بشكل منفصل.

تم فحص ملفات بنيوية رئيسية، ومنها:
- `backend/CMakeLists.txt`, `backend/Dockerfile`, `backend/docker-compose.yml`, `backend/nginx.conf`, `backend/.env.example`.
- ملفات `backend/src/controllers/`, `backend/src/services/`, `backend/src/utils/` ذات الصلة بالـ API، الأداء، التخزين والكاش.
- SQL schema وملفات migrations، خصوصاً 21–23.
- ملفات Retrofit/NetworkModule ذات العلاقة بمسارات الـ Backend، وليس تدقيق UI/UX الكامل.

### 1.2 فحوصات الأدوات

الأدوات التالية لم تكن مثبتة في بيئة التدقيق: `docker`, `podman`, `psql`, `pg_isready`, `redis-cli`, `clang-tidy`, `cppcheck`. أداة `cmake` والمترجم `g++` موجودان. محاولة CMake باستخدام `USE_MIMALLOC=ON` توقفت لأن مكتبة mimalloc غير متاحة؛ وعند إيقافها توقفت عملية الإعداد لأن `DrogonConfig.cmake` أو حزمة Drogon غير مثبتة في هذه البيئة.

النتيجة: لم يتم تشغيل backend، ولم يتم تنفيذ migrations على قاعدة فعلية، ولم يتم تنفيذ load test أو sanitizer، ولم يتم قياس RAM/CPU أو p95/p99. هذه ليست إشارة إلى أن build المشروع عندك فاشل؛ هي حدّ بيئة الفحص الحالية. أي ادعاء بنجاح runtime هنا سيكون غير صحيح.

### 1.3 حدود التدقيق

- هذه المرحلة تخص الـ Backend والأجزاء التي تربطه بالـ Android، طبقاً لطلبك. لم أجرِ مراجعة شاملة لكل شاشة Compose أو UI/UX؛ هذه مرحلة ثانية مستقلة.
- لم أعدّل ملفات المصدر ولا نفذت refactor.
- أسرار الإنتاج الحقيقية غير مطلوبة للتدقيق، ولا ينبغي تضمينها في تقرير أو Skills.
- لا يمكن استنتاج RPS أو عدد المستخدمين المدعوم من عدد الـ threads، أو من كون التطبيق يبدأ بنجاح، أو من اسم framework.

### 1.4 تصنيف الثقة

- **عالية:** السلوك ظاهر مباشرة في الكود/الإعداد أو تعارض نسخ واضح.
- **متوسطة:** تحليل ساكن قوي، لكن يوجد احتمال أن إعداداً خارج الأرشيف أو خدمة خارجية تغيّر النتيجة.
- **يحتاج اختباراً:** تحديد الأداء الفعلي أو إعادة إنتاج خلل تشغيل يتطلب البيئة الحقيقية.

---

## 2. النتائج التفصيلية مرتبة حسب الأولوية

## B-01 — استعلامات المنتجات العامة تتجاهل حالة الإخفاء والـ moderation

**الخطورة: P0. الثقة: عالية.**  
**النوع:** صحة منطقية، سياسة ظهور المحتوى، ونتائج غير صحيحة من الـ API.

### الدليل في الملفات

- `backend/src/controllers/ProductController.cc:216` يبني الشرط العام بالشكل `FROM products WHERE is_deleted=false`.
- البحث البديل يستخدم الشرط نفسه تقريباً عند `ProductController.cc:256`.
- تفاصيل المنتج تستعلم عند `ProductController.cc:484` بعبارة تنتهي بـ `WHERE id=$1 AND is_deleted=false`.
- إنشاء المنتج في `ProductController.cc:390–412` يحدد `isVisible=false` و`moderationStatus="pending"` عندما يفشل مزود moderation أو يرمي استثناء.
- حقلا `is_visible` و`moderation_status` موجودان في schema والمigration `backend/database/23_p1_product_moderation.sql`.
- مسارات التوصيات في `backend/src/controllers/AiController.cc:226` تستخدم كذلك `WHERE is_deleted=false` فقط في استعلام TRENDING.

### لماذا هذه مشكلة مؤكدة؟

الإنشاء يستطيع عمداً حفظ منتج غير مرئي بحالة `pending`، لكن القراءة العامة لا تشترط أن يكون `is_visible=true` و`moderation_status='approved'`. لذلك الكود لا يضمن أن العنصر الذي وضعه في حالة انتظار سيبقى مخفياً عن listing أو البحث أو بعض مسارات التوصية. قد يتم استرجاع منتجات مخفية/معلقة وفق هذه الاستعلامات، حتى لو واجهة الإنشاء تتصرف بشكل محافظ.

### الإصلاح المقترح

1. عرف بوضوح استعلامات **public catalog** واستعلامات **merchant/admin** منفصلة. لا تستخدم شرطاً عاماً واحداً لكل الحالات.
2. كل public list/search/recommendation/product detail يجب أن يفرض على الأقل `is_deleted=false AND is_visible=true AND moderation_status='approved'` وفق معنى schema الفعلي.
3. صفحات التاجر ولوحة الإدارة تحتاج مسارات مستقلة يمكنها عرض `pending/rejected/hidden` بحسب الصلاحية، ولا تتجاوز الصلاحية من خلال `merchant_id` يرسله العميل فقط.
4. راجع كل أماكن `FROM products`, `JOIN products`, والاستعلامات المخزنة أو الـ cache keys. لا تصلح مسار listing وتترك details أو trending يتجاوزان الشرط.
5. أبطل cache keys القديمة للمنتج والبحث بعد تغيير سياسة visibility؛ راجع LRU وRedis وNginx cache. ملفات Nginx عند `backend/nginx.conf:158–179` تخزن بعض GETs الخاصة بالمنتجات/Reels لمدة قصيرة، لذلك لا بد من ضبط invalidation أو منع التخزين للبيانات ذات الحالة المتغيرة إذا تعارض ذلك مع صحة الرؤية.
6. اختبارات regression: منتج approved مرئي يظهر؛ pending لا يظهر في أي public endpoint؛ hidden لا يظهر؛ deleted لا يظهر؛ admin/owner يعرض حالة pending فقط بعد authorization؛ تعطل provider لا يؤدي لتجاوز moderation.

### معيار قبول الإصلاح

اجتياز اختبارات listing/search/detail/recommendations لكل حالات moderation، والتأكد من عدم تسرب عنصر pending عبر cache بعد تغيير الحالة. هذه أولوية أعلى من تحسين RPS.

---

## B-02 — تعارض migration 21 مع PostgreSQL 15.7 الموجود في Compose المحلي

**الخطورة: P0 لمسار التهيئة المحلية على PostgreSQL 15. الثقة: عالية في عدم التوافق؛ لم تتم إعادة الإنتاج فعلياً.**

### الأدلة

- `backend/docker-compose.yml:2–4` يعرف خدمة قاعدة بيانات محلية بالصورة `postgres:15.7-alpine` ضمن profile اسمه `local-db`.
- `backend/docker-compose.yml:47–49` يركّب migrations 21 و22 و23 داخل `/docker-entrypoint-initdb.d` لتعمل بالتسلسل عند إنشاء data directory جديدة.
- `backend/database/21_performance_and_correctness.sql:30–41` يستعمل `pg_input_is_valid(metadata_json, 'jsonb')`.
- توثيق PostgreSQL 16 يذكر الوظيفة ضمن تغييرات/توثيق PostgreSQL 16؛ لا ينبغي افتراض توفرها على PostgreSQL 15. روابط مرجعية: [PostgreSQL 16 release notes](https://www.postgresql.org/docs/16/release-16.html) و[PostgreSQL 16 information functions](https://www.postgresql.org/docs/16/functions-info.html).

### الأثر المحتمل

عند تهيئة قاعدة جديدة على PostgreSQL 15، من المرجح أن يفشل ذلك الجزء من migration 21 لعدم وجود الوظيفة، ويوقف تنفيذ بقية سكريبتات init التي تأتي بعده. وبذلك قد لا تُطبق إصلاحات migrations 22 و23 في البيئة المحلية الجديدة. هذا لا يثبت أن قاعدة الإنتاج عندك مكسورة؛ ربما تستخدم PostgreSQL أحدثاً أو أن قاعدة موجودة أصلاً ولم تعِد التهيئة.

### الإصلاح المقترح

- اختر قراراً واحداً موثقاً: إما رفع إصدار PostgreSQL المحلي والإنتاجي إلى إصدار مدعوم ومختبر، أو تعديل migration بطريقة متوافقة مع الإصدار الأدنى المطلوب. لا تخلط الإصدارات بين local/staging/prod.
- اختبر إنشاء قاعدة من **data directory فارغ** ثم شغّل كل migrations بالترتيب، مع `ON_ERROR_STOP=1` في مسار الاختبار حتى لا يبدو init ناجحاً بعد خطأ.
- سجل `SELECT version()` ونتائج أسماء/إصدارات migrations في release checklist.
- انتبه: ترقية Postgres لا تتم بتغيير tag فقط فوق مجلد بيانات موجود؛ استخدم طريقة ترقية رسمية/نسخة احتياطية واختبار restore.

### معيار القبول

الـ schema تنشأ من الصفر بنجاح على الإصدار المثبت في وثائق النشر، وجميع migrations 1–23 تطبق بلا أخطاء، ويمر اختبار استعادة backup على بيئة نظيرة.

---

## B-03 — حد ذاكرة Redis أقل من `maxmemory` المعرفة لـ Redis

**الخطورة: P1. الثقة: عالية في التعارض المكتوب؛ الأثر الفعلي يتوقف على تطبيق حدود الحاوية.**

### الأدلة

- `backend/docker-compose.yml:64`: Redis يبدأ بـ `--maxmemory 768mb --maxmemory-policy volatile-lru`.
- `backend/docker-compose.yml:75–79`: تحت `deploy.resources.limits`، ذاكرة الحاوية `600M`.
- توثيق Docker Compose يوضح أن دعم `deploy` اختياري حسب المنصة/التنفيذ: [Compose services reference](https://docs.docker.com/reference/compose-file/services/).
- سياسة Redis `volatile-lru` تختار مفاتيح لديها TTL فقط للإخلاء، حسب [Redis eviction docs](https://redis.io/docs/latest/develop/reference/eviction/).

### الأثر

إذا فُرض حد cgroup بقيمة 600M، فمن الممكن أن تتجاوز ذاكرة العملية/الـ allocator الحد قبل وصول Redis إلى 768MB المخصصة للبيانات؛ عندها قد يقتلها kernel أو تفشل الخدمة بسبب OOM. أما إذا الـ Compose runtime تجاهل `deploy.resources`، فلا يكون حد 600M فعالاً، لكن يبقى استهلاك Redis أكبر مما قد تتوقعه عند وضع الميزانية. لا يمكن تحديد السلوك الحقيقي من YAML فقط.

### الإصلاح المقترح

1. على VM افحص `docker inspect`, `docker stats`, و`/sys/fs/cgroup/.../memory.max`; لا تعتمد على القيم المكتوبة وحدها.
2. اترك فرقاً واضحاً بين Redis `maxmemory` وحد الحاوية لاحتساب overhead، sockets، buffers، allocator fragmentation، client buffers والعمليات المؤقتة.
3. اجرد المفاتيح التي لا تحمل TTL قبل تغيير `volatile-lru`. لا تستبدلها آلياً بـ `allkeys-lru` إذا كان Redis يحمل rate-limit state أو coordination/security keys؛ فصل cache عن الحالة التي لا يجب أن تُطرد قد يكون أفضل.
4. راقب `used_memory`, RSS, `evicted_keys`, misses/hits، زمن إرجاع الاتصال من pool، latency، و`rejected_connections` إن توفرت.

### معيار القبول

تجربة burst وsoak على حجم VM مماثل لا تسبب OOM، وسياسة eviction مختبرة، والذاكرة الفعلية أسفل حد الحاوية بهامش، مع تفسير لأي مفاتيح غير قابلة للإخلاء.

---

## B-04 — `visionAnalyze` يعيد قيماً ثابتة ولا يحلل الصورة

**الخطورة: P1 إذا كان التطبيق يعرض الناتج كتحليل حقيقي. الثقة: عالية جداً.**

### الأدلة

- `backend/src/controllers/AiController.cc:227`: الدالة تتحقق من وجود `image_base64` وأن حجمه النصي لا يتجاوز 12 MiB، ثم تستدعي `offloadCallback` مع lambda لا تلتقط `b64` أصلاً (`[]`).
- نفس الدالة ترجع قيماً ثابتة مثل `image_score=0.6`, `is_blurry=false`, `resolution_width=0`, مع `model="heuristic-stub-v1"`, و`availability="disabled"`, و`authoritative=false`، ونص صريح يقول إن النموذج غير متاح وأن النتيجة placeholder.

### الأثر

أي عميل يعرض `is_blurry=false` أو `image_score=0.6` على أنها نتيجة معالجة صورة سيعطي المستخدم معلومة غير حقيقية. كما أن قبول payload كبير ثم تجاهله يهدر bandwidth وJSON parsing وذاكرة/نسخ مؤقتة بلا فائدة، حتى لو لا يوجد استدعاء model.

### الإصلاح المقترح

- لا تغيّر هذه الدالة إلى algorithm يدعي تحليل الصورة من دون نموذج/معالجة حقيقية.
- إن كانت الوظيفة غير متاحة في الإنتاج، أرجع status صريحاً مثل `501` أو `503` مع `availability=disabled`، وفق عقد API الذي يستطيع Android التعامل معه؛ لا تُرجع قيماً رقمية تبدو مؤكدة.
- إذا كانت مطلوبة، نفّذها عبر provider أو خدمة vision فعلية، مع قيود الحجم ونوع الملف، deadlines، circuit breaker، ميزانية تزامن منفصلة، وإخفاء مفاتيح API. تجنب نقل ملفات base64 الكبيرة بين طبقات بلا داعٍ؛ الأفضل غالباً رابط/رفع آمن قصير العمر وفق threat model.
- أضف اختباراً يضمن أن API لا تعلن نجاح تحليل غير منفذ.

---

## B-05 — رفع الملفات يكتب على القرص المحلي؛ `CDN_BASE_URL` يغيّر الرابط فقط

**الخطورة: P1 للاستقرار والتوسع، ومتوسطة إذا كان قصدك حالياً استضافة محلية مؤقتة. الثقة: عالية.**

### الأدلة

- `backend/src/controllers/MediaController.cc:145–149` يبني مجلد الرفع تحت `MediaCleanup::uploadBase()`.
- `MediaController.cc:186–190` يولّد اسماً ثم ينفذ `f.saveAs(savePath)` على المسار المحلي.
- `MediaController.cc:204–210` يتحقق من توقيع الملف ثم يسجل `StorageKind::Local`.
- `backend/src/utils/MediaCleanup.cc:79–85` يختار `/app/uploads` إذا وجد، وإلا `./uploads`.
- `MediaCleanup.cc:86–103` يستعمل `CDN_BASE_URL` أو `BASE_URL` كـ prefix للرابط؛ لا يظهر في هذا المسار رفع object إلى R2/S3/OCI.
- `backend/docker-compose.yml:211–213` يركّب `./uploads:/app/uploads` داخل الـ Backend، و`nginx` عند `250–252` يرى المجلد نفسه للقراءة فقط.
- `MediaController.cc:130–132` يحدد الملف الواحد حتى 16 MiB، و`157–160` يرفض الرفع عندما يقل المساحة الحرة عن 512 MiB تقريباً.

### الأثر

1. إضافة `CDN_BASE_URL=https://...` لا تنقل الملف إلى Cloudflare R2. إذا كان النطاق يشير إلى CDN لا يستطيع قراءة الملفات الموجودة على الـ VM أو لم يُضبط origin صحيح، قد يعيد API روابط لا تعمل.
2. كل الملفّات تزيد على القرص المحلي؛ امتلاء القرص قد يؤثر في الرفع، logging، وربما خدمات أخرى على VM.
3. استبدال الـ VM أو حذف volume أو تشغيل أكثر من replica يجعل مشاركة الملفات وحفظها مسألة تشغيلية منفصلة.
4. Nginx يهيئ طلبات/ملفات، وDrogon يحفظها محلياً، ما قد يسبب I/O مؤقتاً إضافياً أثناء رفع ملفات كبيرة ومتزامنة. الخطر الفعلي يتطلب قياس disk throughput وtemp files.
5. هناك فحص للـ free disk، لكنه ليس حجزاً ذرّياً للسعة؛ دفعة uploads متزامنة قد تمر بعد فحص كل طلب وتستهلك المتبقي. و`catch (...) {}` عند فشل `filesystem::space` يعني أن الفحص قد يتم تجاوزه عند خطأ فحص نظام الملفات.

### الإصلاح المقترح

- اكتب بوضوح في config هل الوضع `local` أم `object-storage`. اجعل التطبيق يفشل بإعداد غير صالح إذا ضُبط `CDN_BASE_URL` على أنه تخزين خارجي بينما لا يوجد uploader فعلي.
- على المدى الطويل، خصوصاً للـ Reels والصور، استخدم object storage مع signed/presigned upload URLs أو خدمة رفع خفيفة؛ يخزن Backend metadata والملكية والحالة، ولا يمرر byte payload الكبير من خلاله دون داعٍ.
- اجعل تحويل التخزين الحالي إلى object store خطة migration: رفع الموجود، التحقق من hash/size، تحديث URLs، المحافظة على permissions، فترة توافق، ثم تنظيف القديم فقط بعد إثبات النسخة الجديدة.
- افصل public assets عن private files. لا تسمح بتقديم ملفات خاصة عبر Nginx static path بلا authorization/signed URLs.
- أضف مراقبة للـ disk free، inode availability، عدد الملفات، upload duration، failure reason، ومساحة temp upload إذا كان Nginx buffering مفعلاً.

### معيار القبول

رفع صورة عبر المسار المعلن، ثم التحقق من مكان البايتات الحقيقي، والرابط من شبكة خارجية، وصلاحيات الملف الخاص، واستمرار الوصول بعد restart/redeploy. لا يكفي أن يرجع JSON حقلاً اسمه `cdn_url`.

---

## B-06 — حد WebSocket ثابت: 8,000 اتصال في العملية

**الخطورة: P1 إذا كان المطلوب 10,000 اتصال WebSocket متزامن على عملية واحدة. الثقة: عالية.**

### الأدلة

- `backend/src/controllers/ChatWsController.h:54` يحدد `static constexpr std::size_t kMaxConnections = 8000`.
- `backend/nginx.conf:1–5` يستخدم `worker_processes auto`, `worker_rlimit_nofile 65536` و`worker_connections 8192`.
- `backend/nginx.conf:138–151` يضبط حدود اتصالات WebSocket حسب عنوان IP (منها `limit_conn addr_ws 10` حسب config).

### ما يمكن وما لا يمكن استنتاجه

- الكود الحالي يضع سقفاً صريحاً 8,000 اتصال داخل العملية المعنية. لذلك لا يمكن وعد المستخدمين بـ10,000 اتصال WebSocket في **عملية واحدة** قبل تعديل هذا الحد وإعادة التحقق من كل الحدود الأخرى.
- `worker_connections` في Nginx ليس مقياساً مباشراً لعدد المستخدمين فقط؛ الاتصالات مع upstream تستهلك موارد أيضاً، كما أن file descriptors وRAM لكل socket وbuffers والـ TLS والـ kernel limits عوامل مؤثرة.
- هذا لا يعني أن HTTP RPS الأقصى هو 8,000 ولا أن 10K requests/sec مستحيلة؛ الاتصالات المتزامنة والطلبات في الثانية قياسان مختلفان.
- حد 10 اتصالات/IP يمكن أن يؤثر على أشخاص خلف carrier-grade NAT أو شبكات مشتركة. وعند وجود Cloudflare Tunnel/Proxy، يجب التحقق من أن IP العميل الحقيقي يُستخدم بشكل آمن، وإلا تصبح حدود IP غير دقيقة. لا تثق برأس `X-Forwarded-For` من أي مصدر غير موثوق.

### الإصلاح المقترح

1. قياس RAM لكل اتصال WebSocket، والـ ping/pong traffic، وعدد الاشتراكات/الغرف، والـ fanout لكل رسالة.
2. تشغيل سيناريو connection churn: آلاف الاتصالات التي تدخل وتخرج، وليس اختبار بقاء sockets فقط.
3. راجع per-process cap، Nginx worker count وconnections، `nofile`, إعدادات الـ VM/host، proxy limits، والـ connection sharding قبل رفع الأرقام.
4. إذا كان هناك أكثر من instance، يجب تحديد كيف تصل الرسائل بين instances (Redis pub/sub أو broker/آلية أخرى) وكيف تتم المصادقة وإعادة الاتصال. لا تفترض أن WebSocket state يشارك تلقائياً.
5. اختبر سلوك الرفض عند الوصول للسقف برسالة واضحة، وعدم نمو الذاكرة بعد disconnect، وعدم تراكم connection objects أو stale subscriptions.

### معيار القبول

إثبات اختبار 10K+ WebSocket sessions (إن كان هدف المنتج) على نفس نوع VM/تكوين proxy، مع رسائل heartbeat/fanout واقعية، وRSS مستقر، وlatency/error metrics. اختبر ذلك منفصلاً عن اختبار HTTP RPS.

---

## B-07 — تعدد الـ worker pools وطوابير محسوبة بالعناصر لا بذاكرة المهام

**الخطورة: P1. الثقة: عالية في الأرقام المكتوبة؛ أثر CPU/RAM يحتاج قياساً.**

### الأدلة

- `backend/src/utils/WorkerPools.cc:7–21` ينشئ 15 pool منفصلة: cpu، critical، call، admin، health، read، chat، notification، media، webhook، ai، provider، auth، analytics، metrics.
- `WorkerPools.cc:47–52` يعتمد على `std::thread::hardware_concurrency()` (وبسقف 16) ثم يبني `totalBudget`. لا تظهر في هذا الجزء قراءة صريحة لـ CPU quota من cgroups مثل `cpu.max`.
- `WorkerPools.cc:53–81` يقرأ أحجام thread pools من env ثم يقيّم مجموعها ويخفض الأعداد إذا تجاوزت الميزانية المحسوبة.
- `WorkerPools.cc:82–96` يعطي لكل pool سعة queue قابلة للتخصيص، منها read 2048، chat 2048، notification 4096، webhook 1024، analytics 1000، metrics 2048 في defaults بالكود.
- `backend/.env.example` وCompose يحددان بعض overrides مثل `DROGON_THREADS=4`, وتوزيع pool threads، وعدة queue capacities. مجموع قيم الـ threads في المثال قد يكون حوالي 30 worker thread بالإضافة إلى Drogon threads، قبل احتساب المكتبات/خدمات أخرى؛ الرقم الدقيق في runtime يتوقف على env الفعلي، cgroup ونتيجة scaling في log عند startup.
- `backend/src/utils/AsyncWorker.cc:88–102` يرفض الإدخال عندما `q.size() >= capacity`; السقف هو **عدد tasks**، وليس مجموع bytes التي تحتفظ بها closures.
- `backend/src/utils/RequestOffload.h:84–88` يعيد response عند تشبع الطابور حسب سياسة الكود (منها 503/Retry-After) بدلاً من قبول كل شيء بلا حد.
- `AsyncWorker.cc:41–86` يوضح أن الإيقاف عند تجاوز deadline قد يفصل worker thread عالقاً (`detach`) أو يسقط queued tasks بعد مهلة الإيقاف؛ يجب التحقق من أثر ذلك على أي عمل غير قابل للفقد.

### تحليل الأداء

وجود pools مفصولة قد يساعد على عزل الأعمال: لا تريد طلب AI بطيئاً أن يجمد health checks أو authentication. لكن 15 pool مستقلة فيها overhead وthreads/queues وحالات تشغيل أكثر، ويمكن أن تؤدي إلى **siloing**: queue واحدة مشبعة بينما pool أخرى تملك عمالاً فارغين. كما أن `hardware_concurrency()` قد يرى CPUs مختلفة عن quota المحددة للحاوية؛ إذا لم يعكس quota الفعلية، فحساب scaling لا يضمن ألا يحدث oversubscription على VM صغيرة.

الطوابير الكبيرة لا تعني بالضرورة throughput أعلى. إذا كانت كل workers مشغولة بطلبات DB/HTTP بطيئة، queue أطول قد تزيد latency والذاكرة وتقبل عملاً لا يستطيع إنهاءه قبل deadline. ولأن السعة محسوبة بعناصر، task واحد قد يحتفظ بـ request body أو JSON أو بيانات كبيرة أكثر بكثير من task آخر. هذا مهم خصوصاً media/AI.

**لا أوصي بتقليل جميع الـ pools أو queue capacities بنسبة اعتباطية.** يجب أولاً تحديد طبيعة كل task، هل هي CPU-bound أو blocking I/O، متوسط/أسوأ bytes captured، مدة التنفيذ، والـ queue wait time. ما هو ظاهر هو غياب إثبات runtime/metrics أن الحدود المضبوطة مناسبة؛ أما أن كل pool بحد ذاته سيئ فليس مثبتاً من الملفات فقط.

### الإصلاح المقترح

- اجمع metrics لكل pool: thread count، active workers، queue depth، queue age/wait time، task duration، accepted/rejected count، timeout count، estimated bytes retained إن أمكن.
- ضف deadlines لكل request/task، وcancel downstream calls حين يفقد request قيمته، ولا تترك retry غير محدود.
- استخدم quota الفعلية للحاوية لتحديد worker budget، أو اجعل الإعداد explicit/verified من deployment. راقب startup log للتأكد من threads النهائية لا القيم المقصودة فقط.
- ضع حدود bytes للـ request body/uploads؛ تجنب وضع payloads كبيرة داخل closures والطوابير، واستعمل streaming أو references آمنة ذات ownership واضح.
- اجعل كل async offload موثقاً: لماذا هذه pool؟ هل العمل blocking؟ ما أقصى وقت انتظار؟ ما response عند الازدحام؟ هل يجوز إسقاط المهمة؟
- ادرس تجميع pools حسب resource class بعد profiling فقط، مع إبقاء isolation لأعمال provider البطيئة والمهام الحرجة حيث تبرره النتائج.
- المهام الدائمة مثل payment/webhook/outbox لا يجوز إسقاطها عند shutdown؛ خزنها durable/idempotent في DB أو broker، ثم استخدم worker كمنفذ لا كوسيلة التخزين الوحيدة.

### معيار القبول

عند burst/soak يجب أن تظهر حدود queue بوضوح، وتبقى RSS bounded، ولا تتجاوز task latency الموعد المتوقع من دون rejection/timeout صريح، وتعمل critical paths حتى إذا تشبعت AI/media queues.

---

## B-08 — تقرير analytics يقرأ الأحداث التاريخية كلها ويتجاهل المعامل `type`

**الخطورة: P1/P2 حسب حجم analytics_events. الثقة: عالية من الكود المرئي؛ الأثر الزمني يحتاج EXPLAIN/قياس.**

### الأدلة

- `backend/src/controllers/AiController.cc:228` يأخذ `type=req->getParameter("type")` ويلتقطه في lambda `[uid,type]`.
- `AiController.cc:231` ينفذ aggregation عبر `analytics_events` + `products` حسب merchant، من دون شرط وقت `event_at`.
- `AiController.cc:234` ينفذ aggregation آخر على `analytics_events` حسب المنتج/الفئة، أيضاً من دون نافذة زمنية.
- migration `backend/database/21_performance_and_correctness.sql:82–106` تنشئ وتملأ `analytics_events_daily` لأحداث ضمن حد تاريخي 90 يوماً، لكن الاستعلامات الظاهرة في `analyticsReport` لا تستعمل جدول daily هذا.

### الأثر

كلما زاد عدد الأحداث التاريخية، زادت كلفة التقرير ومنافسة الاستعلامات الأخرى على DB. إذا كانت واجهة التاجر تسحب التقرير بشكل متكرر، قد يصبح endpoint متزايد التكلفة. التقاط `type` من دون استعمال ظاهر في هذه الاستعلامات يعني أن اختيار النوع/النطاق لا يبدو فعالاً هنا، ويجب التأكد من باقي جسم الدالة قبل تقرير العقد النهائي. وفي الكود الظاهر، التحويلات/category aggregation يمكن أن تعيد فئات/أرقاماً بدون window واضحة.

### الإصلاح المقترح

1. قرر contract واضحاً: `24h`, `7d`, `30d`, أو فترة محددة بحد أقصى، وتأكد أن `type` يطبق ذلك فعلياً أو احذفه من API.
2. استخدم rollup يومي عند ملاءمته، مع التعامل الصحيح مع late events، إعادة بناء الـ aggregates، idempotency، timezone وUTC.
3. أضف/راجع indexes حسب WHERE/JOIN/ORDER BY الفعلية، ولكن لا تحذف أو تضف index على التخمين.
4. خذ `EXPLAIN (ANALYZE, BUFFERS)` على dataset ممثلة، وقارن buffers/read rows والوقت قبل وبعد.
5. لا تقرأ all-time data لكل refresh من التطبيق إذا لم يكن ذلك requirement، ولا تخزن نتيجة عامة لا تراعي نطاق التاريخ/merchant في cache key.

### معيار القبول

التقرير يرجع ضمن نطاق زمني معلن، وquery plans مختبرة، واستجابة endpoint لا تتدهور خطياً مع history غير محدود في الاختبار الممثل.

---

## B-09 — عمليات قاعدة بيانات وmoderation خارج دورة async بالكامل؟ يلزم مراجعة دقيقة لعزل الـ blocking I/O

**الخطورة: P1 إن وجد blocking I/O على event loop؛ الثقة: متوسطة بسبب كثرة الاستعمال واختلاف السياق.**

### الملاحظات من الكود

ظهرت استعمالات كثيرة لـ `execSqlSync` داخل Backend، منها مسار upload في `backend/src/controllers/MediaController.cc:169–180` لحجز quota وفحصه، وحفظ الملف عند `189`، والتحقق من signature عند `204`، ومسار الإنشاء في `ProductController.cc:383–421`. بعض الـ handlers تستخدم `offloadCallback` أو `offloadResponse` قبل تنفيذ الكود blocking، وهذا اتجاه صحيح عند الحاجة؛ لذلك **لا يصح اعتبار كل `execSqlSync` خطأً تلقائياً**.

في إنشاء المنتج، يعمل moderation الخارجي ضمن مسار blocking داخل الدالة المنفذة في worker، على سبيل المثال `ProductController.cc:392–412`، ثم معاملات DB sync في المسار نفسه. إذا أُرسل طلب moderation إلى provider بطيء/غير متاح، يشغل أحد العاملين حتى timeout. هذه حالة تتطلب فصل provider pool أو staged workflow، وقياس مدة curl الفعلية.

### المطلوب في المراجعة التالية

- احصر كل `execSqlSync`, `curl_easy_perform`/طلبات HTTP، filesystem operations ومهام resize/transcode.
- لكل موضع سجل: هل handler بالفعل داخل worker pool؟ هل الـ callback يرجع إلى event loop؟ ما timeout؟ ما حجم payload؟ ماذا يحدث إذا العميل أغلق الاتصال؟
- امنع synchronous network/database/file I/O على event-loop thread. إذا كان framework API يسمح async DB/HTTP والعملية غير ثقيلة، قارنها بالـ offload مع Benchmark بدل تحويل كل شيء آلياً.
- استخدم provider timeout منخفضاً ومعقولاً، bounded retry، circuit breaker، وعدم retry على عمليات غير idempotent إلا باستراتيجية واضحة.
- عمليات رفع الوسائط الثقيلة لا ينبغي أن تنافس عمليات auth/payment/health على pool مشتركة.

### معيار القبول

Code review/static search موثق لكل call sites الحساسة، ويثبت أن event-loop لا يتوقف بسبب HTTP خارجي أو disk/database sync. يعاد الاختبار مع provider يتأخر أو يتوقف، وتبقى auth/health/read requests ضمن SLO المحدد.

---

## B-10 — فحص Redis في Health لا يثبت أن Redis يستجيب فعلياً

**الخطورة: P2 للاستقرار/التشخيص. الثقة: عالية.**

### الأدلة

- `backend/src/utils/Cache.cc:220–228`: `initPool()` ينشئ connection pool ثم يضع `available_=true` مباشرة، من دون تنفيذ PING ظاهر في المقطع.
- `Cache.cc:251–258`: `probe()` يرجع `true` إذا كانت `available_` صحيحة، ولا ينفذ ping جديداً في هذه الحالة؛ وعندما تكون false يعيد تهيئة pool، وليس هناك تحقق ظاهر من PING في هذا المسار نفسه.
- `backend/src/controllers/HealthController.cc:20–42`: readiness يجمع نتيجة Redis، لكنه يعيّن `status=not_ready` فقط عندما DB ليست up عند السطر 41.
- `backend/docker-compose.yml:219–223` و`239–243`: Health checks لـ Backend وNginx تستخدم `/api/v1/health/live`, وليس endpoint readiness الذي يختبر dependencies.

### الأثر

قد تظهر Redis على أنها available قبل نجاح command حقيقي، وRedis outage قد لا يجعل readiness non-ready حتى لو كان Redis ضرورياً لوظيفة محددة. وفي المقابل، إذا Redis مجرد cache اختياري، فقد يكون بقاء الخدمة جاهزة صحيحاً لكن يجب إظهار degraded state بوضوح لا تعميم “ready” بلا تفاصيل. كما أن liveness وreadiness مختلفان: فشل DB لا ينبغي بالضرورة أن يسبب إعادة تشغيل متواصلة لحاوية سليمة، ولكنه قد يمنع توجيه traffic جديد إليها عند نشر نسخة جديدة.

### الإصلاح المقترح

- افصل ثلاثة مفاهيم في المراقبة: `live` (process/event loop يعمل)، `ready` (قادر على خدمة النوع المطلوب)، و`dependencies/degraded` (Redis/DB/AI providers).
- تحقق من connection بـ PING حقيقي عبر pool مع timeout مناسب، ولا تنفذ network ping بطيئاً على كل request health؛ استخدم cache قصير المدة لنتيجة الـ probe.
- قرر بوضوح هل Redis critical للـ request path أو cache اختياري. لا تجعل كل الـ API تتوقف بسبب فقدان cache إذا كانت تملك fallback آمن؛ ولا تعتبر عمليات chat/rate limiting ناجحة إذا كانت تعتمد على Redis وهو down.
- Compose/Nginx readiness على staging فقط يختبر السيناريو الذي تريده، مع `start_period` وretry؛ لا تستعمل dependency readiness لتوليد restart loops بلا داعٍ.

---

## B-11 — إعداد قاعدة البيانات المحلية وPgBouncer لا يتوافقان افتراضياً مع URL في المثال

**الخطورة: P2 للتطوير والاختبار المحلي؛ مشروط في الإنتاج. الثقة: عالية في YAML.**

### الأدلة

- `backend/docker-compose.yml:2–4` يضع `db` داخل profile `local-db`; و`pgbouncer` أيضاً داخل `local-db` في الأسطر 82–84.
- `docker-compose.yml:143–150` خدمة backend تعتمد على Redis الصحي فقط، وdefault `DATABASE_URL` يشير إلى `db:5432`.
- `backend/.env.example:3` يضبط كذلك `DATABASE_URL=...@db:5432/ghassanstore`.
- خدمة PgBouncer تستمع إلى 6432 وفق Compose في `backend/docker-compose.yml:97–109`, لكن default URL لا يستخدم `pgbouncer:6432`.
- `backend/scripts/verify_backend.ps1` يبدأ Backend بشكل مباشر (`docker compose up -d backend` في المقطع الذي تمت مراجعته) ولا يطلب profile `local-db`.

### الأثر

إذا أنشأ مطور `.env` من المثال كما هو ولم يضع قاعدة بعيدة، فخدمة `db` ليست مفعلة في Compose العادي بسبب profile، وقد تفشل اتصالات Backend إلى hostname `db`. أما إن كان الإنتاج يستخدم Neon/قاعدة خارجية في `DATABASE_URL` فعلي، فلا يؤثر ذلك عليه. وبالمثل، مجرد وجود PgBouncer في الملف لا يعني استخدامه؛ الخدمة profile-gated وURL يشير إلى `db:5432` افتراضياً.

### الإصلاح المقترح

- افصل ملفات/أمثلة البيئة المحلية عن الإنتاج بشكل لا يسبب التباساً: `DATABASE_URL` المحلي يتوافق مع compose profile المحلي، والإنتاج يتطلب URL خارجي واضحاً دون fallback مبهم إلى service غير مشغّلة.
- اجعل أوامر التحقق local تستدعي profile الصحيح، وتتحقق من `pg_isready` وmigration success قبل اختبار API.
- إن تقرر استعمال PgBouncer، أشر إليه صراحة في connection string وأجرِ اختبار توافق transaction pooling مع prepared statements/transactions/session state. لا تضف طبقة pooling ثانية عشوائياً إذا provider database نفسه يفرض pooler.
- لا تجعل التطبيق يعتمد على `DATABASE_URL` افتراضي يوحي أنه يعمل في الإنتاج من دون التأكد من host الذي تم resolve له.

### معيار القبول

مسار local fresh install ناجح بالخطوات المكتوبة في README، ومسار الإنتاج يستخدم قاعدة مقصودة ومحددة. Logs تعرض host/db mode بشكل آمن دون كشف credentials.

---

## B-12 — لا يوجد في الـ Controller routes الظاهرة مسار اعتماد/رفض لمنتج pending

**الخطورة: P2 للـ moderation operations. الثقة: متوسطة إلى عالية حسب الملفات الموجودة في الأرشيف.**

### الأدلة

- إنشاء المنتج قد يخزن `moderation_status="pending"` عند غياب/فشل مزود Groq، في `ProductController.cc:392–412`.
- `backend/src/controllers/AdminController.h:6–10` يعلن مسارات stats/users/revenue فقط.
- `backend/src/controllers/ModerationController.h:6–12` يعلن check وAI sales/chat/moderate-content/analyze-images، ولا يظهر فيه route لاعتماد/رفض منتج.
- البحث عبر `backend/src/controllers`/`services` عن approve/reject يوضح وجود retry/status changes لبعض الـ Reels (`ReelController.cc:449–454`) لكن لم يظهر مسار مماثل واضح لموافقة المنتجات.

### النتيجة الدقيقة

لم أجد في الـ HTTP controller routes الموجودة في الأرشيف طريقاً واضحاً يسمح لمسؤول معتمد بفحص قائمة المنتجات pending ثم approve/reject. هذا لا يستبعد وجود آلية خارج هذا المصدر أو تنفيذ عبر أداة داخلية غير موجودة في ZIP، لكنه يعني أنه لا يجوز افتراض وجود workflow كامل للمنتجات من الكود المرئي.

### الإصلاح المقترح

- ضع workflow موثقاً: حالة pending، فشل provider، إعادة المحاولة، عرض السبب، admin/merchant review حسب السياسة، approve/reject، audit log، وcache invalidation.
- إذا لا توجد مراجعة بشرية مقصودة، اجعل إعادة المعالجة الآلية واضحة ومحدودة، مع backoff وdeadline وdead-letter/manual recovery. لا تترك منتجات pending للأبد بصمت.
- لا تسمح للعميل بتغيير `moderation_status` مباشرة عبر update route؛ يجب صلاحية ومسار server-side محمي.
- اختبر حالة Groq key فارغ/timeout/429/provider failure ثم التأكد من أن المنتج يظهر أو يبقى معلقاً حسب السياسة، مع رسالة دقيقة في تطبيق Android.

---

## B-13 — AI `analyze-images` يرسل الوصف النصي وليس محتوى الصور للمزود

**الخطورة: P1 إذا كانت واجهة المنتج تعتمد على تحليل الصور. الثقة: عالية.**

### الأدلة

- `backend/src/controllers/ModerationController.cc:287–296` يجمع حتى 12 صورة URL ويسمح فقط بالروابط التي تجتاز `MediaCleanup::isAllowedMediaUrl`.
- `ModerationController.cc:297–302` يقرأ `description` كنص ثم يستدعي `g_groq->moderate("تحليل صور", "", desc, "ar")`; لا يظهر تنزيل الصور أو إرسال محتواها كـ vision input في هذه الدالة.
- `app/src/main/java/com/example/data/ai/remote/AiContentModerationService.kt:19–23` يرسل `image_urls`, `title`, `description`. الخادم في هذا المسار لا يستخدم `title` في الاستدعاء المرئي ولا يمرر الـ URLs للـ provider؛ فقط يرجع عدد URLs والقائمة.

### الأثر والإصلاح

هذا endpoint قد ينجح HTTP-wise ويعيد `evaluated=true` بناءً على moderation النصي، بينما لا يجري تحليل الصور نفسها. يجب إما تغيير الاسم/contract ليكون text moderation مع قائمة مرفقات مسجلة فقط، أو استخدام مزود vision قادر فعلاً على استلام الصور بعد حماية SSRF والتحقق من نطاقات URLs والحجم والمحتوى والtimeout. لا تسحب URL اعتباطياً من المستخدم إلى خادمك لأن ذلك قد يفتح SSRF؛ استخدم storage object ownership أو allowlist صريحة أو signed URLs موثوقة.

أضف tests تثبت الفرق بين نص الوصف ومحتوى الصورة، وتضمن أن provider failure لا يرجع `evaluated=true`، وأن الـ UI لا تعرض تقريراً عن صور لم يتم تحليلها فعلياً.

---

## B-14 — CMake فيه تحسينات Release، لكن تأثير mimalloc والتبديلات الاختيارية يجب إثباته

**الخطورة: P2 للأداء وموثوقية البناء. الثقة: عالية في flags؛ أثر runtime غير محسوم.**

### الأدلة

- `backend/CMakeLists.txt:17–21` يضبط `-O3 -DNDEBUG`, `-flto`, و`CMAKE_INTERPROCEDURAL_OPTIMIZATION` عند `Release`. وفي `RelWithDebInfo` يستخدم `-O2 -g -fno-omit-frame-pointer` عند الأسطر 14–16، وهو مفيد لتشخيص الأداء.
- `CMakeLists.txt:33–38` يجعل `USE_MIMALLOC` خياراً يتطلب إيجاد مكتبة `mimalloc`، لكنه لا يثبت بمفرده أن كل `malloc/new` في التطبيق يمر فعلاً عبر mimalloc.
- `CMakeLists.txt:46–52` يطفئ Redis L2 إذا لم توجد `hiredis` و`redis++`; و`54–66` يستخدم fallback لـ `std::hash` وJsonCpp عند غياب xxhash/simdjson.
- Compose يضبط `USE_MIMALLOC` افتراضياً إلى ON في `docker-compose.yml:127–128`, ويضبط `MIMALLOC_ARENA_LIMIT` و`MIMALLOC_LARGE_OS_PAGES="1"` في `207–208`.

### التحليل

Flags Release جيدة كبداية، لكنها لا تعني أن كل الـ binary هو الأسرع؛ الأداء يتوقف على compiler/toolchain والمعماريات، المكتبات والـ workload. CMake يتيح تعطيل Redis L2 بصمت نسبياً مع تحذير، لذلك قد تختلف خصائص البناء بين جهاز وجهاز إذا لم يتم التأكد من build logs. كذلك، لا أعتبر mimalloc optimization مؤكدة حتى نتحقق من طريقة linking/interposition الفعلية وبناء المكتبة في الـ image runtime؛ لم يظهر في الكود استعمال مباشر من نوع `mi_malloc`، وهذا لا يثبت وحده فشل allocator override.

### الإصلاح المقترح

- في CI اطبع/احفظ نسخة compiler، `CMAKE_BUILD_TYPE`, جميع optional features الفعّالة، إصدار Drogon/libpq/hiredis/redis++/simdjson/mimalloc، والـ flags الفعلية.
- إن كان Redis L2 مطلوباً للإنتاج، لا تسمح أن يبنى binary يدّعي إعداد الإنتاج مع Redis L2 مطفأ من دون فشل CI/شرط واضح.
- تحقق على الـ binary الفعلي باستخدام `ldd`/`readelf`/build metadata وأدوات allocator المناسبة أن mimalloc override مفعّل، ثم benchmark RSS وCPU والـ allocation throughput مع workload واقعي. قارن system malloc/mimalloc على build نفسه.
- `MIMALLOC_LARGE_OS_PAGES=1` يجب أن يكون قراراً مبنياً على بيئة pages/kernel وقياس فعلي، لا متغيراً مفعلاً دائماً لمجرد السرعة؛ أعد الاختبار memory pressure/RSS وstart-up.
- لا تضف allocator أو JSON library جديدة لمجرد benchmark منشور؛ قس workload الحقيقي أولاً.

---

## B-15 — `docker-compose.yml` قد لا يفرض resource limits كما يتوقع المستخدم

**الخطورة: P1 على VM محدودة إذا لم تُفرض القيود فعلياً. الثقة: عالية في أن صيغة `deploy` وحدها لا تكفي لإثبات runtime.**

### الأدلة

الـ Backend يعلن 4G RAM و4 CPUs في `backend/docker-compose.yml:135–142`, PostgreSQL 1G/1 CPU عند `12–18`, Redis 600M/0.5 CPU عند `75–81`, Nginx 128M/0.5 CPU عند `232–238`, والخدمات النفقية لها حدودها في بقية الملف. القيم تحت `deploy.resources`.

### الأثر

دعم `deploy` اختياري في Docker Compose implementations. لذلك YAML نفسه لا يثبت أن Docker على الـ VM يطبق القيود. إذا لم تطبق، فقد تستهلك الحاويات RAM/CPU أكبر من المرصود. وإذا طُبقت، backend limit 4G لا يعني أن 4G متاحة دائماً؛ تبقى PostgreSQL/Redis/Nginx/tunnels والـ host/kernel/system processes خارج الميزانية المخصصة له وفق إعدادات البيئة.

### خطوات التحقق

- بعد deploy: `docker compose config` لمراجعة interpolation، ثم `docker inspect` لكل container، و`docker stats` خلال حمل حقيقي.
- اقرأ cgroup v2 (`memory.max`, `cpu.max`, `memory.events`, `cpu.stat`) داخل الحاوية/host حسب نظام التشغيل. افحص OOM kills وCPU throttling.
- احسب الميزانية من 12 GB للـ host كاملة، لا 12GB للـ Backend وحده. خصص مجالاً للـ OS والـ filesystem cache والشبكة والـ logs، ولا تملأ كل RAM بحدود containers الاسمية.
- ثبت نسخة Compose/Docker الفعلية في deployment docs، ولا تفترض أن `deploy.resources` سلوكها متماثل في كل بيئة.

---

## B-16 — Cloudflare Tunnel/ngrok مفعّلان في Compose حتى مع متغيرات فارغة، وhealthcheck ليس فحص اتصال

**الخطورة: P2. الثقة: عالية في Compose.**

### الأدلة

- `backend/docker-compose.yml:258–274`: خدمة `cloudflare` بلا profile، وtoken افتراضي `${TUNNEL_TOKEN:-}`؛ healthcheck يشغّل `cloudflared --version`.
- `docker-compose.yml:282–299`: `ngrok` أيضاً بلا profile، مع `${NGROK_DOMAIN:-}` و`${NGROK_AUTHTOKEN:-}`.

### الأثر

إذا شغلت Compose عادي بمتغيرات فارغة، فإن الخدمات قد تدخل دورة فشل/إعادة محاولة أو تسجل ضوضاء في logs، وتستهلك بعض الموارد. كما أن `cloudflared --version` قد يرجع نجاحاً حتى لو النفق غير متصل بالخدمة. هذا قد يعطي إشارة خضراء مضللة في لوحة المراقبة.

### الإصلاح المقترح

- ضع خدمات tunnel/dev exposure خلف profiles واضحة، أو تحقق من المتغيرات المطلوبة قبل التشغيل إذا كانت مطلوبة للإنتاج.
- لا تترك Cloudflare Tunnel وngrok يعملان بلا حاجة معاً على VM صغيرة. اختَر المسار العام الذي تستخدمه فعلياً.
- استخدم health signal يفحص حالة tunnel أو probe من الخارج/metrics حيث تدعم الخدمة ذلك؛ فحص نسخة البرنامج ليس اختبار availability.
- لا تطبع tokens أو URLs التي قد تحتوي credentials في logs أو التقرير.

---

## B-17 — Android/API integration: المسارات الأساسية التي قورنت متوافقة غالباً، لكن بعض الدلالات لا تطابق اسم الوظيفة

**الخطورة: P1 للـ semantic mismatches المذكورة؛ الثقة: عالية للمسارات والأمثلة التي فُحصت، وليست حكماً بأن كل API في المشروع اختُبر.**

### أمثلة على تطابق المسار

- `app/src/main/java/com/example/data/ai/remote/AiApiService.kt:45–48` يطلب `POST api/v1/ai/vision/analyze`; السيرفر يعرف المسار نفسه في `backend/src/controllers/AiController.h:14`.
- `AiApiService.kt:49–52` يطلب `GET api/v1/ai/analytics/report?type=...`; السيرفر يعرف المسار في `AiController.h:15`.
- `app/src/main/java/com/example/data/ai/remote/AiContentModerationService.kt:8–11` يطلب `api/v1/ai/moderate-content` و`api/v1/ai/analyze-images`; النظير موجود في `backend/src/controllers/ModerationController.h:10–11`.
- `app/src/main/java/com/example/core/di/NetworkModule.kt:149–154` يرسل refresh إلى `/api/v1/auth/refresh`; النظير موجود في `backend/src/controllers/AuthController.h`.
- `app/build.gradle.kts:95–104` يضع release base URL الافتراضي `https://api.ghassanstore.ma/` وdebug `http://10.0.2.2:8088/`. إعداد Nginx/Docker يعرّف منفذ host المحلي 8088 في `backend/docker-compose.yml:248–252`, وهو مسار منطقي لتجارب emulator عند تشغيل الخدمات على نفس جهاز التطوير.

### النتيجة

هذه الأمثلة تعني أنني لم أجد mismatch عاماً في مسارات API الأساسية التي قورنت. لكنها **لا تثبت** أن كل DTO keys/types، status codes، pagination، refresh behavior، أو error states تطابق العقد تماماً؛ ذلك يحتاج contract/integration tests فعلية.

### المشاكل الدلالية الأساسية

- مسار `vision/analyze` موجود لكنه stub (B-04).
- `analyze-images` موجود لكنه يستخدم وصفاً نصياً لا bytes/vision input (B-13).
- analytics endpoint يأخذ `type` من Android (`AiApiService.kt:50–52`) لكن query الأساسي لا يفلتر بحسب نطاق/نوع في الكود المرئي (B-08).
- فشل Groq يجعل المنتج pending، بينما public listing يفتقر لفلتر visibility/approved (B-01)؛ الواجهة قد ترى منتجاً يفترض أن يكون مخفياً أو ترى response pending دون وضوح workflow.

### ما ينبغي إضافته

- عقد مركزي لكل endpoint: HTTP method/path، auth requirement، body schema، response schema، status codes، pagination/filter semantics، rate limit، timeout، idempotency، وcache policy.
- contract tests أو test server يغطي Android Retrofit/DTO serialization مع responses حقيقية من Backend. حافظ على `FlexibleStringAdapter` أو أي adapters فقط حيث العقد فعلاً يسمح بأنواع متعددة؛ لا تجعل التوافق المرن يخفي تغيراً غير مقصود في JSON.
- اختبارات أخطاء: 401 ثم refresh، 403، 404، 413، 422 moderation رفض، 429 rate-limit، 503 queue saturation/provider down، server timeout، malformed JSON، شبكة disconnected، وإلغاء الطلب عند إغلاق الشاشة.
- اجعل رسائل السيرفر machine-readable (`error_code`) وثابتة قدر الإمكان، والنص المرئي يترجم في Android، لا تعتمد على نص عربي/إنجليزي غير ثابت كـ control logic.

---

## B-18 — إعداد upload: حدود الحجم مفيدة، لكن مسار التحويل إلى disk والاستعلامات المتزامنة قد يصبحان عنق زجاجة

**الخطورة: P2 حتى يُقاس، وقد تصبح P1 إذا كان upload كثيفاً على VM صغيرة. الثقة: متوسطة إلى عالية.**

### الأدلة

- `backend/src/main.cc:321–323` يضبط body max نحو 17 MiB، و`client_max_memory_body_size` نحو 1 MiB، وهو مؤشر إلى محاولة عدم الاحتفاظ بكل body في RAM.
- `backend/nginx.conf:200–209` يضع limit للملفات 17M، timeout أطول، `proxy_request_buffering on` و`proxy_max_temp_file_size 128M`.
- `MediaController.cc:130–160` يقبل ملفاً واحداً حتى 16 MiB ويفحص المساحة الحرة قبل الحفظ.
- `MediaController.cc:169–180` ينفذ عمليات quota DB sync ضمن مسار الملف، ثم `f.saveAs` وfile-size/signature checks.

### الأثر المحتمل

الـ buffering يقلل الحاجة إلى تجميع جسم الطلب كله في ذاكرة التطبيق، لكنه قد يزيد disk I/O والـ temporary file usage. عند رفع عدد كبير من الملفات الكبيرة، يتنافس upload على القرص والـ database مع طلبات API الأخرى. كما أن فحص quota عبر SQL لكل upload يزيد ضغط DB، والحجز/الإطلاق يجب أن يبقيا صحيحين عند الفشل أو انقطاع العميل. لا توجد هنا قياسات تثبت أن هذا هو bottleneck الحالي؛ هو workload يجب اختباره.

### الإصلاح المقترح

- اختبر concurrent upload بمزيج 100 KiB/2 MiB/16 MiB، مع قطع الاتصال أثناء الرفع، وفشل quota DB، وdisk near-full.
- تحقق من أن parser والمكتبة لا يحتفظان بنسخة إضافية غير ضرورية من payload؛ لا تفترض من `client_max_memory_body_size` أن إجمالي الذاكرة لكل طلب مضمون مباشرة.
- افصل upload عن API latency-critical، واستخدم object storage/direct upload إذا كان ذلك مناسباً كما في B-05.
- حوّل quota reservation إلى آلية ذرية في DB، وتأكد من إطلاق الحجز عند كل failure path، خصوصاً بين نجاح reservation وفشل الكتابة أو فشل registration.
- راقب `iostat`, disk queue, temporary space، وp95 لطلبات listing/login أثناء ضغط upload.

---

## B-19 — الاستعلامات والفهارس تحتاج تدقيقاً مبنياً على `EXPLAIN`, لا حذفاً جماعياً

**الخطورة: P2. الثقة: متوسطة.**

المشروع يحتوي بالفعل فهارس متعددة للمنتجات، البحث النصي، الفئات، أحدث العناصر، وإشارات analytics. وجود عدة فهارس متداخلة يمكن أن يرفع كلفة `INSERT/UPDATE/DELETE` وحجم القرص، لكنه لا يثبت أن فهرساً معيناً زائد أو غير مستخدم؛ ذلك يتطلب إحصاءات استعمال وخطط استعلام على حجم بيانات قريب من الإنتاج.

### العمل المطلوب

1. استخرج SQL الفعلي لكل hot endpoint: product feed، category/search، detail، auth sessions/refresh، chat latest messages، notifications، analytics، upload quota، order/payment.
2. شغّل `EXPLAIN (ANALYZE, BUFFERS, WAL, SETTINGS)` عند دعم إصدار Postgres والإعدادات، على staging dataset لا يكشف بيانات العملاء، وقارن plan وrows estimate الفعلية.
3. افحص `pg_stat_statements` إذا كان متاحاً: total time، mean/max، calls، shared block reads/hits، rows. فعّل الإضافة بمراجعة واعية للـ overhead.
4. افحص `pg_stat_user_indexes` بعد فترة استخدام ممثلة. لا تحذف index لمجرد `idx_scan=0` في قاعدة حديثة/اختبارات قصيرة.
5. اختبر تحديثات/كتابات مقابل استهلاك الفهارس، autovacuum, dead tuples, bloat، checkpoint/WAL؛ أي إعداد مثل `work_mem` يطبق لكل عملية/خطة، فلا تضرب الرقم في ذهنك كأنه ميزانية global صغيرة.
6. احذر فهارس trigram/FTS: فعّالة لبعض searches لكنها تزيد الصيانة/الكتابة والمساحة، ويجب أن يطابق operator/query تصميم الفهرس.

### معيار القبول

ملف benchmark يضم الخطة الأصلية وبعد التغيير، rows read، buffers، زمن التنفيذ، throughput للكتابة، وحجم الفهرس. أي حذف أو إضافة index له evidence من query patterns الفعلية.

---

## B-20 — المخاطر المحتملة في shutdown والمهام الدورية

**الخطورة: P2 للأعمال التي يجب أن تكون durable. الثقة: عالية في سلوك AsyncWorker، ومتوسطة في أثره على كل نوع task.**

`backend/src/utils/AsyncWorker.cc:41–86` يُفرغ queued tasks إلى queue مؤقتة عند الإيقاف، وينتظر active tasks حتى deadline، وقد detach workers إذا ظلت مهام فعالة بعد انتهاء الوقت، أو يسقط tasks المتبقية. هذا سلوك مفهوم لمحاولة تجنب تعليق SIGTERM إلى أجل غير مسمى، لكنه غير مناسب كضمان لعمل يجب ألا يفقد، مثل notification dispatch، external side effect، أو webhook/payment follow-up ما لم تكن المهمة قد حفظت في قاعدة البيانات بشكل durable وبطريقة idempotent.

المهمة الدورية في `backend/src/main.cc:327–384` تضع عمليات cleanup/rollup داخل worker pool وتُسجل warning عندما تكون queue ممتلئة؛ ذلك أفضل من عدم الملاحظة، لكنه يعني أن job يمكن أن تُفوت. مطلوب معرفة هل job التالية تعيد تغطية الفترة التي فاتت؛ خصوصاً rollup الذي يعتمد على `MAX(day)+1 day` ويفحص آخر 7 أيام. يجب اختبار late events وإعادة تشغيل التطبيق والـ gap في السجل اليومي.

**الإصلاح:** افصل بين best-effort tasks وdurable jobs. الـ best-effort مثل metrics snapshots يمكن إسقاطه بتسجيل. أما jobs المطلوبة فيجب أن تكون DB outbox/job table أو broker durable مع idempotency/retry bounded وdead-letter/alert. اختبر SIGTERM بينما كل pool مشبعة وprovider متوقف، وتأكد من عدم تكرار/فقدان عمليات الدفع/الرسائل المهمة.

---

---

## 3. أشياء تبدو جيدة أو معقولة حالياً ولا ينبغي كسرها بلا دليل

التدقيق لا يعني أن نبدل كل شيء. توجد اختيارات تستحق الحفاظ عليها ما دامت الاختبارات والقياسات تؤكدها:

### 3.1 Drogon وC++

المشروع يستخدم Drogon مع C++20 (`backend/CMakeLists.txt:3–5`) ويطبق async/offload في عدة handlers. لا يوجد سبب من هذا التدقيق وحده لاستبدال Drogon بـ framework آخر. الاستبدال واسع الكلفة والمخاطر، وسيؤجل إصلاحات correctness ويغير contract/runtime من دون دليل أن framework نفسه هو bottleneck. افحص blocking operations، DB plans، queues، buffers، serialization وشكل workload أولاً.

### 3.2 Release flags

`Release` uses `-O3`, `-DNDEBUG`, LTO/IPO في CMake؛ و`RelWithDebInfo` يستخدم `-O2` مع debug symbols وframe pointers. هذا تقسيم معقول: احتفظ بـ RelWithDebInfo للـ profiling إذا كان ينطبق على binary الحقيقي، وقارن Release المقاس بإعداد الإنتاج نفسه. لا تخلط نتائج Debug أو sanitizer بقياسات الإنتاج.

### 3.3 حدود request body

Drogon يحدد إجمالي body بحوالي 17 MiB، وmemory body بحوالي 1 MiB، مع Nginx max body 17M ورفع file 16 MiB. هذا اتجاه مفيد لمنع payload غير محدود، لكن يحتاج test للتأكد من parsing/temp-file behavior الفعلي. لا ترفع هذه الحدود لمجرد إزالة errors؛ ولا تنزلها قبل حسم متطلبات الصور/الفيديو بالواجهة.

### 3.4 استخدام Nginx caching

وجود proxy cache للـ GET غير الموثق، مع bypass/no-cache عند Authorization (`backend/nginx.conf:161–169`) قد يقلل DB pressure. لكنه يجب أن ينسجم مع public visibility والـ user-specific data والـ invalidation. لا تفعل caching على authenticated/user-specific endpoints بلا فهم cache key وheaders. بعد إصلاح B-01 اختبر أن المنتج pending لا يظل ظاهراً في cache وأن user-scoped responses لا تتسرب بين المستخدمين.

### 3.5 Parameterized SQL

الكود يستعمل كثيراً معاملات `$1`, `$2` في استعلامات PostgreSQL، وهذا يقلل مخاطر SQL injection مقارنة بدمج بيانات المستخدم داخل SQL. لا يكفي وحده لضمان سلامة كل query؛ يجب مراجعة المواضع التي تبني أسماء الأعمدة/الشروط ديناميكياً، لكنها ليست سبباً لتغيير كل الاستعلامات إلى string concatenation أو query builder مختلف.

---

## 4. ما الذي لا أوصي بتبديله الآن؟ — توصيات مكتبات مشروطة بالقياس

أنت طلبت العثور على مكتبات بديلة يمكن أن تقلل RAM/CPU وتزيد السرعة. هذه مرحلة اختيار مرشحين للتجربة، لا قرار تبديل تلقائي. الأداء يعتمد على مسار الكود والـ workload أكثر من اسم المكتبة وحده.

### 4.1 Backend framework

**التوصية الآن: أبقِ Drogon.** قياس hot endpoints أولاً. الانتقال إلى uWebSockets/SOCI/oat++/Boost.Beast أو أي framework سيكون rewrite معماري، وليس تحسيناً محدوداً. لا نملك benchmark متكافئاً لهذا المشروع ليثبت أن framework الحالي هو عنق الزجاجة.

### 4.2 JSON parser/serializer

CMake يتيح `simdjson` parsing كميزة اختيارية، وإلا يرجع إلى JsonCpp (`CMakeLists.txt:60–66`). المرشحون للنظر فيهم فقط بعد profiling:
- **simdjson:** مفيد عندما يكون parsing JSON كبيراً ومتكرراً؛ يتطلب شكل API يناسب payloads وlifetime، وليس تحسيناً مضموناً لكل JSON serialization.
- **yyjson:** بديل يستحق benchmark في عمليات DOM parsing/serialization إذا كانت المكتبة/الترخيص والتكامل C/C++ مناسبيْن للمشروع.
- **JsonCpp الحالي:** أبقه إذا لم يظهر JSON parsing/serialization كجزء مهم من CPU profiles، لتجنب تغيير DTO behavior أو number/null semantics.

الاختيار يحتاج benchmark على JSON samples الحقيقية (طلبات/ردود كبيرة وصغيرة)، مع correctness differential tests. لا تبدّل JSON بسبب رقم microbenchmark مستقل.

### 4.3 Memory allocator

مرشحا اختبار: allocator النظام الحالي مقابل mimalloc (أو jemalloc إذا توفرت بيئة مناسبة). لا نقرر أيهما أفضل من مجرد RSS لثوانٍ قليلة. اختبر startup، steady-state RSS، fragmentation، allocation rate، tail latency، unload/shutdown، وpressure. تأكد من أن allocator override فعلياً مفعّل في الـ binary production وليس المكتبة مثبتة فقط.

### 4.4 Redis client/cache

الـ Backend يشير إلى hiredis + redis++ اختيارياً. لا يوجد ما يثبت أن تبديل Redis client سيعطي قفزة كبيرة قبل فحص latency، pool waits، serialization وحجم keys. ركّز على أن Redis cache **لا يكون مصدر الحقيقة** للطلبات/الدفع، وأن fallback عند التعطل مضبوط، وأن الكاش لا يعيد pending products أو يسبب stale data.

### 4.5 PostgreSQL pooling

PgBouncer متاح في Compose داخل `local-db` profile، لكنه ليس مستخدماً بالـ default URL. إذا قاعدة الإنتاج خارجية مثل Neon، اتبع توصيات اتصال provider نفسه ولا تضف pooler آخر بلا اختبار. Transaction pooling يفرض قيوداً على session state/prepared statements وبعض الميزات؛ اختبر التوافق. لا ترفع `DB_CONNS` عشوائياً: الحد الأفضل يتحدد من connection count، DB plan/CPU، wait time، query duration، وعدد instances.

### 4.6 Media storage

البديل الأعلى أثراً غالباً ليس C++ library أصغر، بل تغيير مسار البيانات: **توجيه الرفع مباشرة إلى object storage/CDN مخصص للوسائط**، ثم حفظ metadata والحقوق والحالة في DB. Cloudflare R2 أو OCI Object Storage أو خدمة S3-compatible هي خيارات تصميم تُقارن من حيث egress، latency، reliability، تكلفة الطلبات، دعم signed URLs، حدود الحساب، وسهولة migration. هذه ليست توصية تعاقدية بمنتج بعينه قبل مراجعة الأسعار/الحساب الحالي.

### 4.7 HTTP provider clients

Groq/moderation calls تحتاج bounded timeouts، connection reuse إن supported، provider pool منفصلة، circuit breaker، ومعالجة 429/5xx. تبديل libcurl لن يحل المشكلة إذا الـ latency الأساسي يأتي من الخدمة الخارجية، لكن نقل طلبات provider من pool غير مناسبة وعزل retries قد يحسن tail latency بشكل أكبر.

### 4.8 Android media playback — خارج التدقيق الحالي

أشرت إلى أنك استبدلت FFmpeg بـ Media3. لم أراجع screens أو pipeline تشغيل الفيديو بشكل شامل ضمن هذه المرحلة، لذلك لا أؤكد أن المكتبة الحالية مثالية ولا أوصي باستبدالها الآن. سيتم تدقيق playback pipeline واستهلاك RAM والفك/الـ codec والـ caching في مرحلة Android منفصلة، مع الحفاظ على UX/API contract.

---

## 5. خطة قياس الأداء المطلوبة قبل الادعاء بـ 10K+ في الثانية

### 5.1 فرق أساسي: concurrency ليست RPS

- **10,000 connected WebSocket clients** = عشر آلاف اتصال موجودة في نفس الوقت.
- **10,000 requests per second (RPS)** = عشر آلاف طلب HTTP في الثانية، ولكل طلب وقت خدمة وتكلفة DB/cache/network.
- **10,000 active users** لا تعني تلقائياً أن كلهم يطلبون في الثانية نفسها؛ ويجب تعريف نمط استخدامهم (مثلاً طلب واحد في الدقيقة أو موجة refresh متزامنة).

لا يكفي حد WebSocket أو عدد worker threads لتقدير أي منها. قدرة backend تعتمد على نوع الطلب وحجم response، cache hit ratio، DB location/latency، query complexity، auth/serialization، uploads، provider calls، proxy/tunnel، CPU/RAM/network/disk، والمنافسة على الموارد.

### 5.2 بيئة الـ benchmark

التزم بنفس shape للـ VM التي ستستخدمها (عدد OCPU الفعلي، نوع الـ ARM/x86، RAM، OS/kernel، storage type، bandwidth، limits/cgroups). وثق:
- commit/hash للـ source، compiler وCMake build mode، مكتبات وإصداراتها، env values غير السرية، عدد instances.
- مكان PostgreSQL/Redis (نفس VM أم خارجي؟) وRTT من VM إلى كل خدمة.
- Nginx/tunnel/CDN path، إعدادات rate limits، warm/cold caches.
- payload size، users/concurrency، ramp-up، duration، test data cardinality، نسبة القراءة/الكتابة، توزيع endpoints.
- مصدر الحمل لا يكون bottleneck نفسه؛ شغل load generator منفصلاً عندما يلزم.

### 5.3 المراحل

**A — baseline (قبل التعديلات):** خذ نسخة من إعداداتك وصوّر metrics لمدة 5–10 دقائق warmup ثم اختبار قصير بمستويات منخفضة، ولا ترفع الحمل إلا بعد ثباتها.

**B — single route:** اختبر health، product listing cache hit، listing cache miss، product detail، search، authenticated route، DB-heavy analytics، upload صغير وكبير. قس كل مسار على حدة حتى نعرف أين يذهب CPU ووقت الانتظار.

**C — mixed workload:** مثلاً 60% public reads، 15% details/search، 10% authenticated writes، 5% notifications/chat، 5% analytics، 5% upload كنقطة بداية قابلة للتعديل بناءً على telemetry الفعلية. لا تعتمد النسب كمقياس عالمي؛ استخرجها من الاستخدام الحقيقي لاحقاً.

**D — burst/spike:** ارفع الحمل على دفعات قصيرة، قس طول الطوابير ووقت الانتظار، rejection/503، CPU throttling، وكم من الوقت يحتاج النظام للتعافي بعد انتهاء الذروة.

**E — soak:** حمل واقعي ثابت 30–60 دقيقة على الأقل مع مراقبة اتجاه RSS، disk free، DB pools، cache churn، thread/FD counts. تسربات الذاكرة قد لا تظهر في benchmark قصير.

**F — failure injection:** Redis down، PostgreSQL latency/connection pool saturated، provider timeout/429/5xx، tunnel disconnected، disk near-full، worker queue full، SIGTERM أثناء مهام نشطة. يجب أن تكون هذه التجارب على staging/isolated environment فقط وبإذن صريح، لا على الإنتاج.

**G — WebSocket:** اختبر connection count، reconnect storms، ping/pong، message fanout، مستخدمين خلف IP واحد، slow consumer، disconnect cleanup، وRSS per socket. هذا test مستقل عن HTTP.

### 5.4 Metrics الواجب جمعها

لكل endpoint/workload:
- Request throughput (RPS), p50/p95/p99/max latency، status/error/timeout rate.
- CPU percentage، cgroup throttling، runnable threads/context switches، flamegraph/CPU profile عند ظهور hotspot.
- RSS، peak RSS، allocation rate، heap/allocator profile، `memory.events` وOOM kills.
- FD/socket count، TCP retransmits، network throughput، disk IOPS/latency/temp space.
- queue depth + age per pool، queue rejects، active worker count، task duration، request cancellation/timeout.
- PostgreSQL active/idle connections، pool wait, query latencies, slow query logs, waits, cache-hit/buffer reads, locks/deadlocks, WAL/autovacuum.
- Redis latency, `used_memory` versus RSS, keys by TTL, evictions, hit/miss, client connection/pool waits.
- Media upload response time/bytes/temp disk/object-store latency، Nginx `$upstream_cache_status`، 429/413/502/503 rates.
- WebSocket live connections, new connections/sec, disconnects, message fanout, failed delivery/reconnect rate.

### 5.5 معايير النجاح

قبل التجربة اتفق على SLO حسب احتياج المنتج: p95/p99 لكل endpoint، error rate، أقصى RSS، ووقت التعافي. لا أختار لك رقماً واحداً غير مدروس لكل endpoints؛ توقعات product listing cached ليست توقعات AI/provider أو uploads. معياراً أولياً محافظاً يمكن أن يكون إبقاء RAM في safe margin وعدم الوصول إلى OOM/queue runaway، ثم تضع targets زمنية مناسبة لكل endpoint بعد baseline. لا تعتبر التجربة ناجحة إذا حققت RPS عالياً بينما معظم الاستجابات 429/503 أو أخطاء.

### 5.6 مثال أدوات التجربة (لا تُشغل على الإنتاج من دون إذن)

- `k6` لاختبار سيناريوهات المستخدمين ramp/thresholds وmix endpoints.
- `wrk` أو `vegeta` لاختبار microbench لقراءات HTTP محددة حيث يكون السيناريو بسيطاً.
- أدوات `perf`, flamegraphs, heap profiler, `pidstat`, `iostat`, `ss`, `vmstat`, `docker stats`/cgroup telemetry للتحليل على VM.
- `pg_stat_statements`/`EXPLAIN (ANALYZE, BUFFERS)` لتحديد query bottlenecks.

لا تستخدم `wrk` وحده لقياس تطبيق فيه auth state، JSON workflows، PostgreSQL writes، provider APIs أو WebSocket fanout؛ هذا قد يقيس handler بسيطاً لا النظام الحقيقي.

---

## 6. خطة إصلاح مرحلية مع ترتيب لتجنب كسر التكامل

### المرحلة 0 — حفظ baseline (لا تغييرات كود)

1. احفظ git commit/status الحالي وhash للأرشيف، ولا تختبر migrations على production database.
2. صدّر إعدادات Compose بدون secrets، صورة `docker inspect`/resource config، logs startup، نسخ DB backup، Redis config، وnginx config.
3. اجمع baseline workload metrics وحالات endpoints من Android/backend. استعمل staging أو نسخة بيانات منقحة.
4. وثّق أي provider keys/state اللازمة للاختبار من خلال secret manager، ولا تضفها للـ Git أو تقرير التدقيق.

### المرحلة 1 — صحة البيانات والسلوك (الأولوية القصوى)

1. صلح product visibility في public queries والبحث/التوصيات/details مع regression tests.
2. حسم توافق PostgreSQL والإصدارات واختبر migrations fresh-init + restore.
3. حدد سياسة moderation للمنتجات، route/worker لإعادة المحاولة أو مراجعة admin، وحالة fallback للواجهة.
4. أصلح contract الخاص بـ image endpoints: real analysis أو unavailable status، ولا تستخدم أرقام placeholder كناتج ناجح.
5. حسم object storage/local mode حتى لا تعيد URL كـ CDN بينما bytes محلية فقط.

لا تنشر أي من هذه التغييرات قبل اختبارات regression؛ الخصوصية وصحة المحتوى تسبق micro-optimization.

### المرحلة 2 — موارد/تهيئة

1. تحقق من resource limits الحقيقية على Docker runtime، ثم اضبط ميزانية 12GB بناءً على `docker stats` وcgroup.
2. اصلح Redis memory headroom والسياسة حسب أنواع keys/TTL.
3. حسّن health/readiness وعقد dependency status.
4. عالج تشغيل PgBouncer/DB profiles بشكل صريح، وتحقق من connection budget across all instances.
5. راجع خدمات tunnel: service/profile والـ healthcheck.

### المرحلة 3 — القياس ثم تحسين performance

1. أضف per-pool queue/latency metrics وrequest IDs/tracing المنضبط.
2. قس top endpoints وPostgreSQL query plans؛ عدّل فهارس/rollups بناء على الأدلة.
3. اختبر worker pool sizes، queue capacities، Redis pool size وDrogon threads بتغيير واحد في كل دورة. لا تغير 5 متغيرات معاً.
4. قارن allocator/JSON alternatives على build نفسه وعلى نفس workload.
5. انقل uploads إلى object storage إن كان هذا هو target architecture، ثم اختبر local vs remote latency والتكلفة/الاعتمادية.
6. اختبر 10K WebSockets وهدف RPS منفصلين، وارفع مستويات الحمل تدريجياً حتى تظهر أول حدود النظام، ثم قرر tradeoffs.

### المرحلة 4 — Release gate

- Fresh database migration test على Postgres exact version.
- Unit/integration/contract tests للـ changed endpoints.
- Security review للصلاحيات، uploads، caching، JWT refresh، payments/webhooks، CORS/proxy IP trust.
- Load + soak + failure-injection tests على staging.
- Android smoke/regression للـ flows المتأثرة بالـ API (أمثلة: نشر منتج، moderation، upload، detail/search، analytics report، auth refresh).
- مقارنة p95/p99/RSS/CPU/error/queue/DB metrics قبل وبعد، مع environment مطابق.
- خطة rollback/schema migration safe، وتوثيق أي تغيير API contract أو env variable.

---

## 7. أوامر تحقق على الـ VM (أمثلة مقترحة، ليست أوامر منفذة أثناء هذا التدقيق)

> شغل الأوامر على بيئة تملكها. لا تنفذ عمليات حذف volumes أو إعادة تهيئة DB الإنتاجية كجزء من التجربة.

### Docker/limits

```bash
docker compose config
docker compose ps
docker stats --no-stream
docker inspect ghassanstore_backend ghassanstore_redis ghassanstore_nginx
```

من داخل الحاوية/الـ host حسب cgroup v2:

```bash
cat /sys/fs/cgroup/memory.max
cat /sys/fs/cgroup/memory.current
cat /sys/fs/cgroup/memory.events
cat /sys/fs/cgroup/cpu.max
cat /sys/fs/cgroup/cpu.stat
```

المسارات قد تختلف حسب runtime/nesting. استعمل `findmnt`/`mountinfo` للتحقق من cgroup layout؛ لا تفترض أن المسار أعلاه هو نفسه دائماً.

### PostgreSQL

```sql
SELECT version();
SELECT count(*) FROM pg_stat_activity;
SELECT query, calls, mean_exec_time, max_exec_time, rows
FROM pg_stat_statements
ORDER BY total_exec_time DESC
LIMIT 20;
```

تفعيل `pg_stat_statements` يتطلب إعداداً مناسباً وربما restart، ويتوقف على نسخة/امتيازات DB؛ لا تنفذه على production دون خطة.

### Redis

```bash
redis-cli INFO memory
redis-cli INFO stats
redis-cli INFO clients
redis-cli CONFIG GET maxmemory
redis-cli CONFIG GET maxmemory-policy
```

مرر credentials بأمان من environment/secret manager، ولا تضع كلمة السر ضمن shell history أو التقرير.

---

## 8. معايير البحث عن كود ميت/غير مستخدم

لا تحذف ملف C++ أو Kotlin لمجرد أن `rg` لم يجد استعمالاً واضحاً؛ قد تستخدمه registration macros أو reflection/DI أو build glob، وقد يكون referenced by JSON/config. اتبع هذا الإجراء:

1. استخدم build graph، CMake glob (`src/*.cc`, `src/controllers/*.cc`, إلخ) وGradle source sets لتحديد الملفات التي تدخل فعلاً في الـ artifact.
2. افحص controllers registered via `HttpController`, Drogon auto-creation، callbacks، jobs، env/config key references، scripts، migrations، وexternal contract calls.
3. قارن code paths مع logs/coverage runtime إن أمكن. عدم وجود test لا يعني code dead.
4. صنّف الملفات إلى: compiled/live path، test/dev tooling، migration history، unused candidate (needs dynamic proof)، generated/build artifacts.
5. إذا قررنا الحذف لاحقاً، تكون العملية في branch منفصل مع diff صغير، build/test، API route snapshot comparison، APK/backend artifact comparison، ثم benchmark. لا تحذف migrations التاريخية لمجرد أنها لا تعمل في runtime الحالي.

أي سكريبت أو إعداد قد لا يستخدم في الإنتاج ليس بالضرورة عبئاً على RPS، إلا إذا دخل binary/boot path أو يستهلك موارد service runtime. حذف ملفات من build package وتأثيره على binary size يختلف عن تحسين runtime CPU/RAM.

---

## 9. جدول موجز للمشاكل ودرجة الثقة

| ID | المسألة | الأولوية | الثقة | ما يثبت الإغلاق |
|---|---|---|---|---|
| B-01 | Public product reads لا تفلتر visibility/moderation | P0 | عالية | regression tests لكل public route + cache |
| B-02 | migration 21 تستخدم `pg_input_is_valid` مع Postgres 15.7 محلياً | P0 | عالية في التعارض؛ لم تُعد الإنتاج | fresh init على exact Postgres version |
| B-03 | Redis maxmemory 768MB مقابل container limit 600M | P1 | عالية في التعارض؛ runtime conditional | inspect/cgroup + burst/soak بلا OOM |
| B-04 | Vision endpoint يرد placeholder ثابتاً | P1 | عالية جداً | endpoint real feature أو response unavailable صحيح |
| B-05 | media upload محلي؛ CDN URL ليس storage writer | P1 | عالية | إثبات object URL/public access بعد redeploy أو توثيق local mode |
| B-06 | WebSocket max 8000 per process | P1 | عالية | 10K connection test + FD/RAM/fanout |
| B-07 | 15 pools وqueue caps بالعناصر فقط | P1 | عالية للconfig؛ impact benchmark | pool/queue metrics + burst/soak |
| B-08 | analytics query all-history ولا يطبق type الظاهر | P1/P2 | عالية من code path | SQL contract + EXPLAIN + bounded query |
| B-09 | blocking calls كثيرة؛ تحتاج سياق كل call site | P1 risk | متوسطة | event-loop call-site audit + slow-provider tests |
| B-10 | Redis health لا يثبت PING، readiness لا يتأثر به | P2 | عالية | health probe dependency/failure tests |
| B-11 | local-db profile وDATABASE_URL default mismatch | P2 | عالية، local path conditional | clean documented dev/prod compose test |
| B-12 | لا يظهر HTTP admin review path لمنتجات pending | P2 | متوسطة/عالية | moderation workflow/endpoints/tests |
| B-13 | analyze-images يفحص الوصف لا bytes الصور | P1 if UI assumes vision | عالية | provider vision input test or corrected contract |
| B-14 | أثر mimalloc/optional optimized libs غير مثبت | P2 | عالية لعدم كفاية الإثبات | runtime binary inspection + comparative benchmark |
| B-15 | `deploy.resources` may not be enforced by runtime | P1 risk | عالية أن YAML وحده لا يكفي | inspect/cgroup limits under load |
| B-16 | tunnels default enabled; healthcheck فقط version | P2 | عالية | profile/env gating + external reachability probe |
| B-18 | upload/temp disk/quota pressure under concurrency | P2 risk | متوسطة/عالية | concurrent upload/failure tests |
| B-19 | index rationalization needs EXPLAIN/stats | P2 | متوسطة | query plans + usage stats |
| B-20 | AsyncWorker shutdown may drop tasks after timeout | P2 for durable jobs | عالية للسلوك | SIGTERM test + durable/idempotent jobs |
| B-21 | verify_backend.ps1 لا يتحقق صراحة من exit codes | P1 | عالية للكود؛ لم تُعد الإنتاج | build/deploy-failure tests |
| B-22 | لا يظهر Backend unit/integration test suite داخل ZIP | P1/P2 | عالية ضمن الأرشيف | regression + CI tests |
| B-23 | CMake GLOB patterns متداخلة | P3 | عالية للتداخل؛ لا أثر binary مثبت | inspect generated source/compile list |
| B-24 | Nginx rate/connection caps per IP تؤثر على test من IP واحد | P1 للتفسير | عالية للإعداد | mixed load عبر edge + 429 metrics |
| B-25 | analytics daily rollup قد لا يعيد تحديث bucket الحالي لليوم | P1 | عالية من SQL logic؛ لم تُعد على DB | same-day late-event integration test |
| B-26 | Docker build uses `make -j$(nproc)` for large stages | P2 أثناء البناء | عالية للإعداد | build memory/time on matching VM |
| B-27 | runtime image installs `libmimalloc-dev` | P3 | عالية في Dockerfile | minimal image + ldd/runtime test |
| B-28 | upload quota reservation fails open if quota DB/table fails | P1/P2 حسب contract | عالية في code path | fail-closed or explicit degraded mode + DB failure tests |

---

## 10. قائمة تحقق قبل أن نقول “Backend optimized”

- [ ] كل public product route/filter يستبعد hidden/pending/rejected ومجرب عبر cache.
- [ ] قاعدة البيانات تنشأ من الصفر على النسخة الموثقة وتستعيد backup بنجاح.
- [ ] تم التحقق من resource limits الحقيقية للـ containers، ليس YAML فقط.
- [ ] Redis memory policy/maxmemory/TTL والـ RSS مراقبة ومختبرة تحت الضغط.
- [ ] كل pool لديها queue age/depth/rejection/task-duration metrics وحدود مناسبة للـ payload/timeouts.
- [ ] أثبتنا أن event-loop لا ينفذ blocking DB/HTTP/file work في أي hot path.
- [ ] SQL hot queries لها plans مقاسة، والـ analytics لا تقرأ history بلا حدود حيث لا يلزم.
- [ ] التخزين يطابق الروابط المرسلة من API، والملفات الخاصة لا تتسرب static.
- [ ] API image endpoints لا تعيد fake success ولا تدعي تحليل الصور دون أن ترسلها للمزود.
- [ ] حددنا workflow نهائي لـ product moderation failure/review/retry.
- [ ] رفع الوسائط يرفض أو يتعامل وفق سياسة degradation موثقة عند تعطل quota reservation، ولا يسمح بتجاوز غير محدود للحصة بصمت.
- [ ] HTTP RPS وWebSocket concurrent connections تم اختبارهما كل على حدة.
- [ ] soak/failure tests تؤكد عدم نمو RAM بلا حد وعدم OOM أو فقدان أعمال durable.
- [ ] تم قياس وتحقيق SLO p95/p99 والأخطاء على نفس VM ونفس إعدادات production.
- [ ] Android contract/smoke tests تمر للـ flows المرتبطة بالتغييرات.
- [ ] Release gate يتأكد من build flags وversions وoptional features ومنع أسرار production داخل artifacts.

## 11. الحكم النهائي

**الوضع الحالي حسب التدقيق الساكن:** توجد مكونات صحيحة ومصممة بهدف الأداء، لكن ما زالت هناك نقاط يجب تصحيحها/تثبيتها قبل اعتبار الـ Backend مضبوطاً للإنتاج بكثافة عالية. أبرز التناقضات لا تحتاج استبدال framework: هي أخطاء شروط بيانات، عدم توافق migration/version، ضبط memory/runtime، features ترجع stubs، storage mode غير موصول، وحدود وسلوك async يحتاج قياساً. لذلك أفضل مسار هو الحفاظ على Drogon/C++ حالياً، إصلاح correctness أولاً، بناء telemetry، ثم إجراء benchmarks على Oracle VM وتغيير المكتبات فقط إذا أثبت الـ profile فائدتها.

لا أستطيع أن أضمن عدم سقوط السيرفر أبداً؛ حتى الأنظمة المصممة جيداً تحتاج resource budgets وtimeouts/backpressure/observability/failover. كما لا يمكن ضمان 10K RPS على 12GB VM قبل معرفة عدد OCPU، DB network latency، payload mix والقياسات الفعلية. يمكننا بدلاً من الادعاء تحديد أول عنق زجاجة في الاختبار، إصلاحه، ورفع الحمل تدريجياً حتى نصل إلى capacity مثبتة مع safety margin.

**ملاحظة على المرحلة التالية:** هذا التقرير لا يكمل تدقيق UI/UX. التحليل التالي للـ Android يجب أن يكون منفصلاً ومركزاً على شاشات Compose، state/navigation/lifecycle، performance/jank، الصور والفيديو/Media3، وإصدارات المكتبات، مع عدم إعادة فتح نطاق الـ Backend إلا إذا كشف contract test مشكلة مشتركة.

## B-21 — `verify_backend.ps1` قد يعطي نتيجة مضللة إذا لم يعتمد على exit code للبناء والنشر

**الخطورة: P1 لجودة release gate. الثقة: عالية في الشيفرة؛ لم تتم إعادة إنتاج حالة الفشل.**

### الأدلة

`backend/scripts/verify_backend.ps1:9–18` ينفذ `docker compose build backend` ثم يبحث في النص عن أنماط محددة مثل `: error:` و`error: `؛ لا يظهر في هذا الجزء تحقق صريح من `$LASTEXITCODE`. وبين `19–22` ينفذ `docker compose up -d backend` من دون فحص صريح لرمز خروج الأمر. بعد ذلك ينتظر readiness على `127.0.0.1:8088/api/v1/health/ready`، ثم يطبع `VERIFY: OK` في نهاية السكريبت (`44`).

### لماذا هذا مهم؟

Docker/BuildKit يمكن أن يطبع failure بصيغة لا تطابق regex المحدد. وإذا لم تتوقف العملية عند exit code غير صفري، فقد يكمل السكريبت إلى health probe. وفي سيناريو معين قد يستجيب backend القديم على المنفذ رغم أن build/deploy الجديد فشل؛ حينها قد تظهر نتيجة نجاح غير مرتبطة بالبناء الجديد. لا أقول إن هذا حدث فعلاً عندك؛ المشكلة هي أن السكريبت لا يثبت نجاح كل مرحلة من خلال exit status صريح.

### الإصلاح

- افحص `$LASTEXITCODE` مباشرة بعد كل أمر native أساسي (`docker compose build`, `up`, وأوامر مهمة أخرى)، وارمِ خطأ قبل الانتقال للمرحلة التالية إذا كان non-zero.
- اختبر أن الـ container image ID ووقت الإنشاء بعد deploy يطابقان البناء المقصود، وأن الـ container الجديد هو الذي يجتاز health/readiness.
- افصل حالة build، deploy، readiness وsmoke tests في النتيجة. لا تجعل ظهور readiness من instance موجودة يكفي لإثبات build الجديد.
- أضف اختباراً للسكريبت يفشل عمداً عند Docker build failure وعند تعذر deploy.

---

## B-22 — لا يظهر ضمن ملفات Backend إطار unit/integration tests آلي مستقل

**الخطورة: P1/P2 كخطر صيانة، وليس دليل أن اختباراتك اليدوية لم تنجح. الثقة: عالية ضمن الأرشيف الذي وصل.**

### ما وجدته

في الأرشيف، `backend/CMakeLists.txt` يبني executable الـ Backend ولم يظهر فيه `enable_testing()` أو `add_test()` أو test target واضح. كما لم أجد مجلد/ملفات Backend unit/integration test مخصصة ضمن الجرد. يوجد `backend/scripts/verify_backend.ps1` وهو smoke/build/readiness script، لكنه لا يثبت regression behavior لكل endpoint أو SQL migration أو saturation case. هذا لا ينفي أن عندك tests خارج ZIP أو أنك اختبرت المسارات يدوياً؛ التقرير يعكس المحتوى الذي وصل فقط.

### التأثير

عندما تصلح product visibility، memory configuration، PostgreSQL migration أو provider timeouts، قد يختفي خلل ويظهر آخر دون كشفه في build/readiness test. وفي مشروع يضم auth, payments, media, chat, moderation وexternal providers، النجاح في `/health/ready` لا يغطي هذه الوظائف.

### التوصية

ابدأ بطبقة صغيرة لكنها مهمة: tests لpublic visibility/moderation، migration fresh-init، auth/refresh، order/payment idempotency، media quota/file validation، queue saturation، health degradation وRedis/Postgres/provider outages. لا يلزم تحويل كل functions إلى unit tests فوراً؛ ابدأ بأعلى مخاطر business/security ثم زِد integration coverage حول hot endpoints. اربطها بـ CI إن كان متاحاً.

---

## B-23 — CMake مصدره يستخدم أنماط glob متداخلة؛ راجع قائمة مصادر البناء قبل اعتباره كوداً ميتاً

**الخطورة: P3. الثقة: عالية في تداخل النمط، منخفضة/غير مثبتة في أي أثر على binary.**

في `backend/CMakeLists.txt:68–73` يستعمل `file(GLOB_RECURSE SRC CONFIGURE_DEPENDS ...)` مع `src/*.cc` ثم أنماطاً إضافية `src/controllers/*.cc`, `src/services/*.cc`, `src/utils/*.cc`. لأن أول نمط recursive يغطي غالباً `.cc` داخل المجلدات الفرعية أيضاً، فقد تظهر source paths نفسها أكثر من مرة في القائمة الخام. لا أعتبر هذا دليلاً على تضخم binary أو duplicate runtime code؛ CMake/generator قد يتعامل مع مصادر متكررة. لكن النمط مربك ويصعب معه إثبات ما يدخل build فعلياً.

**الإصلاح المقترح:** استبدل التداخل لاحقاً بقائمة صريحة أو `GLOB_RECURSE` واحد معروف، ثم افحص `compile_commands.json`/verbose build لمعرفة ما يترجم فعلاً، وتأكد أن source inventory لا يترك controller جديداً خارج build. لا تحذف ملفات مشتبه بها لمجرد عدم وجود reference نصي، لأن Drogon controller registration/macros وCMake glob قد يجعلانها جزءاً من الـ executable.

---

## 12. جرد Backend الذي تمت مراجعته في هذا النطاق

هذا الجرد يسجل المجموعات التي عُدّت وفُحصت من حيث routes/high-risk symbols والإعدادات. لا يعني أن كل سطر في كل ملف ثبتت صحته ديناميكياً؛ لم يكن هناك build/runtime قادر على ذلك في بيئة التدقيق.

### Controllers (18 ملفات تنفيذ رئيسية تقريباً)

`AdminController`, `AiController`, `AnalyticsController`, `AuthController`, `CallController`, `ChatWsController`, `ConversationController`, `HealthController`, `MediaController`, `MetricsController`, `ModerationController`, `OrderController`, `PaymentController`, `ProductController`, `ReelController`, `SocialController` مع ملفات `.h` المقابلة. تم enumerating route declarations لكل ملفات controller headers عبر البحث، ثم اتُّبعت hot paths المتعلقة بالـ performance/correctness خصوصاً Product, Media, AI, Moderation, Health, Chat/WebSocket, Auth, Analytics, Compose/Nginx.

### Services

`AgoraService`, `AuthService`, `EmailService`, `FcmService`, `GroqService`, `PasswordService`. توجد استدعاءات auth/password/FCM/provider خارج الـ controller؛ يجب أن تراعي أي تغييرات latency/failure contract الخاصة بها، ولا ينبغي اعتبار provider integration متحققاً من مجرد وجود service class أو env key.

### Utils

`AsyncWorker`, `Cache`, `CircuitBreaker`, `ClientIp`, `FastJson`, `Globals`, `HttpClient`, `JsonWrite`, `JwtUtil`, `MediaCleanup`, `RequestOffload`, `TextUtil`, `WorkerPools`. تم فحص مسارات الأداء الأساسية في async queues، LRU/Redis، URL validation/storage path وworker configuration. باقي utilities تحتاج tests على حالاتها الحدية ضمن test phase.

### SQL / migrations / operations

- `database/schema.sql` وملفات `02_hardening.sql` حتى `23_p1_product_moderation.sql`.
- `database/backup-prod.sh`, `migrate-prod.sh`, و`rollback-05.sql` تحتاج تجربة تشغيل آمنة وrestore/recovery منفصلة؛ وجود script وحده لا يثبت أن النسخ الاحتياطي قابل للاستعادة.
- `Dockerfile`, `docker-compose.yml`, `.env.example`, `config.json.template`, `nginx.conf`, `docker-entrypoint.sh`, `.dockerignore`.
- `scripts/verify_backend.ps1`، مع ملاحظة exit-code gate في B-21.

### عدد `execSqlSync`

البحث النصي وجد **302 ظهوراً** لـ `execSqlSync` تحت `backend/src`. هذا count للنص وليس عدداً مؤكداً لطرق blocking على event loop؛ هناك وظائف كثيرة تسند العمل إلى `offloadResponse/offloadCallback` ثم تستخدم SQL synchronously في worker، وهذا قد يكون مقصوداً. لكن العدد يبرر مراجعة call-site-by-call-site، خصوصاً handlers التي تعمل مباشرة من WebSocket أو أي مسار لم يمر بوضوح عبر offload. أي تغيير يجب أن يحافظ على request/connection lifetime وerror callbacks.

---

## 13. توجيه خاص للموديل الذي سيطبق الإصلاحات

1. لا يبدأ بعملية “rewrite لزيادة السرعة”. يبدأ بتأكيد P0/P1 على branch الحالي، وبالتدقيق في الإعدادات الفعلية ونسخة PostgreSQL وruntime limits.
2. يصلح مشكلة واحدة/مجموعة مترابطة صغيرة، يشغّل tests، ثم يراجع diff. لا يجمع تغيير cache policy، worker pools، DB indexes وallocator في commit واحد.
3. لا يحوّل كل `execSqlSync` إلى API مختلف بشكل آلي؛ يثبت أولاً السياق (event-loop أم worker)، زمن الاستعلام، ونمط callback.
4. لا يرفع `kMaxConnections` أو `QUEUE_CAPACITY` كحل أول. أي رفع يزيد العمل المقبول والذاكرة ويجب أن يكون مدعوماً باختبار.
5. لا يجعل moderation permissive إذا فشل provider من أجل throughput. الأفضل استجابة واضحة + pending/retry durable + آلية admin.
6. لا يعلن أن `CDN_BASE_URL` تعني Cloudflare R2. يجب أن تكون هناك عملية upload/metadata/object access مثبتة.
7. يحافظ على API contract لAndroid؛ إذا تغير `visionAnalyze` من placeholder إلى 503 أو provider implementation، يحدّث DTO/UI error handling في نطاق التكامل فقط ويضيف test، ويترك إعادة تصميم UI/UX لمرحلة لاحقة.
8. عند نهاية كل batch يقدم finding IDs التي أغلقت، ما بقي، أوامر الاختبار الفعلية، وأي عدم يقين. لا يكتب “all fixed” إلا إذا عالج كل البنود واختبرها.

## B-24 — حدود Nginx per-IP قد تمنع اختبار 10K RPS من عنوان واحد قبل أن يصل الحمل إلى الـ Backend

**الخطورة: P1 لتفسير الحمل والـ rollout. الثقة: عالية في الإعداد؛ سعة المستخدمين الحقيقية تعتمد على مسار proxy/IP.**

### الأدلة

- `backend/nginx.conf:48–56`: rate zones تعرف `api` بـ `50r/s`, `login` بـ `5r/s`, `media` بـ `10r/s`, و`ai` بـ `2r/s` لكل عنوان `$binary_remote_addr`؛ حالات rate/connection الزائدة ترجع 429.
- `nginx.conf:133–137`: login/register and related authentication route uses `limit_req zone=login burst=10 nodelay` and 10 concurrent connections per source IP.
- `nginx.conf:149–160`: WebSocket zone `api burst=100` و`limit_conn addr_ws 10`; product/reel list uses `limit_req zone=api burst=200` and 30 API connections per IP.
- `nginx.conf:193–209`: AI zone has burst 30 and media upload has burst 10, max size 17M, plus 20 concurrent media connections per IP.

### الأثر

إذا أرسلت load test من جهاز واحد مع عنوان IP واحد، فالاختبار سيصطدم بالـ rate/connection limits قبل أن يعكس capacity الفعلية للـ Backend. هذا سلوك حماية مقصود، وليس بالضرورة bug. لكن الـ API قد لا يحقق 10K RPS من مصدر IP واحد بهذه الإعدادات؛ كما أن 429 من Nginx لا يعني أن Drogon وصل حد CPU.

وفي المقابل، لا ترفع الحدود إلى 10K عشوائياً: من المهم حماية auth/password-reset/provider routes، والـ rate limit per-IP قد يكون غير دقيق خلف tunnel إذا تم تفسير X-Forwarded-For بطريقة غير صحيحة. لدى Nginx إعدادات trust لـ RFC1918 ranges في `nginx.conf:25–30`، ولذلك يجب تدقيق طبقة trusted proxy boundaries على deployment الحقيقي، لا تغييرها بلا فهم لمسار Cloudflare Tunnel.

### الإصلاح/الاختبار

- اختر هل السعة المستهدفة هي لكل IP أو إجمالاً عبر مستخدمين كثيرين. إذا كان test لازم يتجاوز edge limits، نفّذه على staging بنمط موثق ومن عدة load generators/IPs أو بإعداد اختبار مخصص مؤقت، ولا يعكس ذلك تلقائياً سياسة الإنتاج.
- قس معدلات 429 في Nginx منفصلة عن 429 من التطبيق، واحفظ `$limit_req_status`, `$limit_conn_status`, `$upstream_status` وlatency.
- ثبت مصدر client IP الموثوق على كل hop؛ لا تقبل spoofing للـ `X-Forwarded-For` من عميل عام، ولا تجعل tunnel connector IP يشمل الجميع في rate limit.
- عرّف limits حسب فئات endpoints: auth/password reset stricter، AI/provider heavy stricter، read cache routes قابلة لحد مختلف. أضف quotas حسب user/account عند الحاجة مع إبقاء per-IP edge protection.
- لا تحكم على 10K RPS إلا بعد اختبار mixed load through the same intended edge/proxy path، مع تسجيل نسبة الطلبات التي تصل إلى Backend فعلياً.

---

## B-25 — rollup اليومي لـ analytics قد يفقد معظم أحداث اليوم بعد أول تشغيل

**الخطورة: P1 لصحة dashboard analytics. الثقة: عالية في منطق الاستعلام؛ لم تتم إعادة الإنتاج على DB فعلية.**

### الأدلة

- `backend/src/main.cc:368–378` يدرج الأحداث في `analytics_events_daily` عبر شرط:
  `e.event_at >= COALESCE((SELECT MAX(day) + INTERVAL '1 day' FROM analytics_events_daily), DATE '2000-01-01')`
  ثم يعالج النتائج بـ `ON CONFLICT (day, merchant_id, event_type) DO UPDATE SET n = EXCLUDED.n`.
- الاستدعاء الدوري في `main.cc:325–329` يبدأ `runEvery(300, ...)` في السياق الموجود، أي أن المهمة الدورية تُستدعى كل 300 ثانية في هذا الـ timer path؛ وهناك log عند `main.cc:384` يسمي فشل queue بأنه `6h retention job skipped`, وهو اسم لا يطابق الفترة 300 ثانية إن كان يشير للمؤقت نفسه.
- `backend/database/21_performance_and_correctness.sql:91–106` تستخدم نمط `MAX(day)+1 day` أثناء initial backfill أيضاً، مع نافذة 90 يوماً.

### لماذا منطق `MAX(day)+1 day` خطير هنا؟

بعد أن يضيف أول تشغيل أحداث اليوم `D` إلى الجدول، يصبح `MAX(day)=D`. تشغيل جديد في نفس اليوم يشترط `event_at >= D+1 day`؛ وبالتالي كل الأحداث الجديدة التي تقع لاحقاً في اليوم `D` لا يعاد تجميعها، رغم وجود `ON CONFLICT UPDATE`. فالـ UPSERT قادر على تحديث bucket لو وصلته row، لكن WHERE قد يستبعد أحداث اليوم بالكامل بعد إنشاء bucket أول مرة. النتيجة المحتملة أن rollup يلتقط فقط جزءاً من اليوم ويتجاهل الباقي حتى لو كان dashboard يقرأ الجدول اليومي.

### الإصلاح المقترح

- احسب نطاقاً زمنياً واضحاً يعيد معالجة الأيام القابلة لوصول late events (مثلاً آخر N أيام) ثم اجمع كامل الأحداث في النطاق لكل `(day, merchant_id, event_type)` مع UPSERT يكتب القيمة الإجمالية؛ لا تعتمد على `MAX(day)+1` كـ cursor عندما تحتاج تحديث bucket الحالي.
- حافظ على UTC/time-zone consistency، وقرّر حد التأخير/late events، واحذر من إعادة إدراج نفس events بطريقة تضيف counters مرتين. صيغة `COUNT(*)` من مصدر الحقيقة ثم overwrite إجمالي bucket أفضل من increment غير idempotent إذا صممت حدود القراءة/الإعادة بشكل صحيح.
- أنشئ integration test بأحداث في توقيتين من اليوم نفسه: شغّل rollup، أضف حدثاً جديداً في اليوم نفسه، شغّل rollup مرة ثانية، ثم تحقق أن العدد يزيد إلى الصحيح. أضف اختباراً لعبور UTC midnight ووجود أيام مفقودة/late data.
- راجع هل dashboard يستخدم `analytics_events_daily` أو query all-history في `AiController::analyticsReport`; صحة rollup وحدها لا تفيد إذا endpoint لا يستهلكه.
- عدّل log message ليعكس الفترة الفعلية للمهمة حتى لا يضلل التشخيص التشغيلي.

### معيار القبول

نتيجة الـ daily rollup تطابق `COUNT(*)` من `analytics_events` للأيام المختبرة، حتى بعد إدخال events متأخرة أو جديدة أثناء اليوم نفسه، وإعادة تشغيل المهمة أكثر من مرة لا تضاعف العدد ولا تفقد أحداثاً.

## B-26 — Docker build يستهلك كل الأنوية المعلنة بالتوازي، وقد يضغط RAM أثناء البناء على نفس الـ VM

**الخطورة: P2 أثناء build/deploy على VM صغيرة؛ لا ينطبق على runtime بعد انتهاء البناء. الثقة: عالية في الإعداد.**

### الدليل

- `backend/Dockerfile:19–22` يبني Drogon بـ `make -j$(nproc)`.
- `backend/Dockerfile:26–32` يبني redis-plus-plus أيضاً مع `make -j$(nproc)`.
- `backend/Dockerfile:35–38` يبني التطبيق نفسه مع `make -j$(nproc)` ثم `strip`.

### الأثر

إذا كنت تبني صورة الإنتاج على نفس Oracle VM ذات RAM محدودة، فإن `nproc` يحدد عدد jobs اعتماداً على الأنوية التي يراها build container، وليس ميزانية RAM المتاحة. عدة compilations متوازية قد ترفع peak RSS وتسبب OOM أو تجعل الخدمة الحالية تتباطأ/تنقطع أثناء نشر نسخة جديدة. هذا لا يعني أن البرنامج المبني سيستهلك نفس الموارد في التشغيل؛ build-time وruntime ميزانيتان منفصلتان.

### التوصية

- الأفضل بناء image في CI/build machine ثم سحبها إلى VM الصغيرة، إذا كان ذلك متاحاً وآمناً.
- إذا اضطررت للبناء على VM، حدد parallel jobs بشكل محافظ وقابل للتعديل، وراقب `memory.current`, `memory.events`, CPU throttling وbuild duration. لا تثبت رقم jobs قبل معرفة OCPU وRAM الفعلية.
- نفذ deploy بطريقة لا توقف الإصدار العامل أثناء تجهيز image إن أمكن، مع rollback إلى image tag سابقة.
- قارن حجم/مدة build خارج VM مقابل داخلها؛ لا تجعل ضغط compile يؤثر على الـ runtime traffic بلا سبب.

---

## B-27 — صورة runtime تحتوي على `libmimalloc-dev`، وهي حزمة تطوير لا تثبت فائدة runtime

**الخطورة: P3 لحجم الصورة/سطح الحزم، وليست دليلاً على RAM أعلى أثناء التشغيل. الثقة: عالية في Dockerfile.**

`backend/Dockerfile:41–53` ينصب حزم runtime، ضمنها `libmimalloc-dev`، في المرحلة النهائية (runtime image) بالإضافة إلى `libmimalloc.so.2` verification. حزمة التطوير غالباً تتضمن ملفات تطوير لا يحتاجها الـ executable في runtime. لا أستنتج مقدار زيادة image size من دون `docker image inspect`/package listing، ولا أدعي أن هذا يزيد RAM/CPU للـ process.

**التوصية:** بعد إثبات allocator linkage، احتفظ فقط بحزم التشغيل اللازمة للـ shared libraries التي يحتاجها binary. تحقق عبر `ldd` داخل final image، وtest boot/runtime على صورة minimal، ثم قارن image size وSBOM وسطح الحزم. لا تحذف package قبل التأكد أن الـ executable ما زال يبدأ وأن mimalloc فعلاً مطلوب/فعال. هذا تنظيف image/attack surface، وليس تحسين throughput مضموناً.



## B-28 — رفع الوسائط يتجاوز quota عندما يفشل حجز الحصة في قاعدة البيانات (fail-open)

**الخطورة: P1 إذا كانت حصة المستخدم ضماناً وظيفياً/تجارياً؛ وإلا P2 لمخاطر استهلاك التخزين. الثقة: عالية في مسار الكود، ولم تتم إعادة إنتاج عطل قاعدة البيانات أثناء تشغيل الخدمة.**

### الأدلة المباشرة

- `backend/src/controllers/MediaController.cc:172–184` يحدد `quotaDb`، ثم يحاول `SELECT reserve_upload_bytes(...)` ويحسب إجمالي الحصة. عند تجاوز الحصة يرفض الرفع ويرجع `429 quota_exceeded`.
- في `catch (...)` يسجل الكود تحذيراً واحداً فقط (`quotaWarned`) بأن جدول quota غير متوفر، ثم يكمل المسار: `continuing with file/disk caps only`. لذلك لا يوقف الرفع عند فشل query بسبب migration غير مطبقة، أو جدول/دالة مفقودة، أو عطل اتصال/DB.
- الحماية المتبقية الظاهرة في نفس المسار تشمل الحد الأقصى لحجم الطلب، وفحص مساحة القرص مع threshold تقريبي 512 MiB قبل الحفظ؛ هذه الحماية على مستوى الطلب/المساحة ولا تعادل حدّاً تراكمياً لكل مستخدم.

### الأثر

إذا كانت quota per-user مقصودة كحد فعلي، فيمكن للمستخدم الاستمرار برفع ملفات بعد فشل الحجز، حتى لو كان قد استنفد حصته مسبقاً. والاعتماد على فحص مساحة القرص لا يمنع مستخدماً واحداً من استهلاك معظم التخزين المتاح، كما أن الفحص ثم الكتابة ليس ضماناً ذرياً إذا رفعت عدة طلبات بالتوازي. لا أستنتج أن هذا استغلال حدث فعلاً؛ هو سلوك fail-open واضح من الكود عند خطأ الحجز.

### الإصلاح المقترح

1. حدد السلوك التجاري أولاً: إذا كانت الحصة مطلوبة لمنع إساءة الاستخدام، فالأصل أن يفشل الرفع بأمان عند عدم القدرة على التحقق/حجز الحصة (`503 storage/quota unavailable`) بدلاً من السماح الصامت.
2. إذا كان التطبيق يحتاج وضع degraded يسمح مؤقتاً بالرفع عند تعطل قاعدة البيانات، اجعله سياسة صريحة وقابلة للتهيئة، بحد إجمالي للطوابير/التخزين، ومراقبة/تنبيه، وحدود مؤقتة محافظة؛ لا تخفِ هذا السلوك داخل `catch (...)`.
3. تأكد من أن حجز الحصة ذري في SQL، ومعرّف لكل محاولة، ويمكن تحريره مرة واحدة عند فشل الحفظ/التحقق. تجنب خصماً مزدوجاً أو تسريب رصيد quota عند timeout أو retry.
4. سجّل metric لعدد `quota_reservation_failures` وحالة الرفض، لكن لا تكتب بيانات شخصية أو رموزاً سرية في السجل. تجنب تحذير مرة واحدة فقط باعتباره المراقبة الوحيدة؛ اجعل هناك counter/alert لتكرار الفشل.
5. اختبر DB متاحة / function مفقودة / connection refused / timeout / quota exceeded / uploads متزامنة / فشل حفظ الملف بعد الحجز / فشل validation بعد الحجز، وتحقق من أن العدد النهائي للحصة والملفات على القرص متطابقان.

### معيار القبول

عند عطل quota store، يظهر السلوك الموثق (رفض آمن أو degraded mode محدود ومراقب) ولا يمكن تجاوز الحصة بصمت. عند نجاح الرفع أو فشله أو تكرار الطلب، تبقى quota المحجوزة والملفات المخزنة متسقة، وتنجح اختبارات concurrency/failure injection.
