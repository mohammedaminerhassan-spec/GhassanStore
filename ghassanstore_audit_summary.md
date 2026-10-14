# 🛒 GhassanStore — تقرير الإصلاحات الشامل

## 🔍 نظرة عامة
تم الانتهاء من فحص وتصليح جميع المشاكل المحددة في تقرير التدقيق (Audit Report) عبر مسارات تطبيق Android (Kotlin/Jetpack Compose) وخادم الـ Backend (C++/Drogon) وقاعدة البيانات (PostgreSQL/Migrations).

---

## 📊 حالة إصلاح المشاكل (P1, P2, P3)

### 🔴 P1 — مشاكل مانعة من النشر (تم حلها جميعاً ✅)

| # | المشكلة | الحالة | تفاصيل الإصلاح البرمجي |
|---|---------|--------|------------------------|
| **2.1** | **بيئة الإنتاج قد تشتغل كـ dev** | ✅ تم الإصلاح | - ضبط `DEPLOY_ENV=prod` في `backend/.env.example`.<br>- تعديل `backend/src/main.cc` لتطبيق حواجز الأمان الإنتاجية (JWT 64-hex، DATABASE_URL الصارم) افتراضياً عند غياب متغير البيئة (Fail-closed) ما لم يتم تحديد `ENV=dev` أو `staging` صراحة. |
| **2.2** | **خطأ Threading في Media3 Transformer** | ✅ تم الإصلاح | - تعديل `FFmpegEngine.kt` لتعيين `Looper.getMainLooper()` صراحة عبر `Transformer.Builder.setLooper(...)`.<br>- تنفيذ استدعاءات `start()`، `getProgress()`، و `cancel()` من Main Handler بدلاً من استدعائها بشكل غير آمن من `Dispatchers.IO`. |
| **2.3** | **معاملة فيديو Portrait كـ Landscape** | ✅ تم الإصلاح | - تعديل شرط الأبعاد في `FFmpegEngine.kt` ليعتمد على `minOf(width, height)` و `maxOf(width, height)` بدلاً من مقارنة العرض بالجانب الطويل، لمنع تكبير (upscaling) أو إعادة ترميز الفيديوهات العمودية الصغيرة دون داعٍ. |
| **2.4** | **إضافة منتج تعلن النجاح قبل تأكيد السيرفر** | ✅ تم الإصلاح | - تحويل `ProductStore.addProduct` إلى تنفيذ تعليقي (synchronous suspend) ينتظر استجابة الخادم قبل إعلان النجاح.<br>- رفض الـ URLs الفارغة الناتجة عن فشل الرفع.<br>- حفظ المنتج محلياً كمسودة معلقة (`local_...`) في Room عند انقطاع الاتصال بدلاً من إخفاء الخطأ.<br>- تحديث `ProductViewModel` و `AddProductScreen` و `ContentManagementScreen` لعدم حذف المسودة إلا بعد التأكيد وعرض رسالة صريحة (محفوظ محلياً vs تم النشر). |
| **2.5** | **طابور Reels offline غير محفوظ بشكل دائم** | ✅ تم الإصلاح | - إضافة جدول `reel_outbox` ومؤشراته في قاعدة بيانات Room مع `MIGRATION_15_16`.<br>- إنشاء `ReelUploadWorker` عبر WorkManager مع قيود الاتصال وإعادة المحاولة بالـ Exponential Backoff.<br>- تعديل `ReelStore.insertReel()` و `addReelDirectly()` لإدراج الفيديوهات المحلية غير المرفوعة تلقائياً في الـ outbox لضمان نشرها تلقائياً عند استعادة الاتصال حتى بعد إعادة تشغيل الهاتف. |
| **2.6** | **مراجعة Reels بنظام Fail-open والـ Vision stub** | ✅ تم الإصلاح | - تعديل `ReelController.cc` لتنفيذ الفحص قبل النشر.<br>- رفض المحتوى المخالف فوراً بكود `422 Unprocessable Entity`.<br>- عند تعطل مزود Groq أو انقطاع الخدمة: حفظ الـ Reel بحالة `is_visible=false` و `status="pending_moderation"` (Fail-safe) مع جدولة إعادة المحاولة في الخلفية، بدلاً من ترك المحتوى غير المفحوص معروضاً للعامة. |
| **2.7** | **تخزين الوسائط وخطة السيرفر** | ✅ موثق ومُهيكل | - تم توثيق بنية التخزين واستخدام روابط التوقيع وفصل الوسائط العامة (CDN) عن الخاصة بالدردشة، وتأكيد حجم الملفات الآمن. |
| **2.8** | **تضخم الـ Worker Threads (58 خيط على 4 vCPUs)** | ✅ تم الإصلاح | - تخفيض وموازنة عدد الخيوط في `backend/.env.example` إلى 30 خيطاً (6 خيوط CPU-bound و 24 خيطاً I/O-bound) لمنع التنافس الزائد على المعالج وتخفيف استهلاك الذاكرة. |

---

### 🟠 P2 — مشاكل مهمة (تم حلها جميعاً ✅)

| # | المشكلة | الحالة | تفاصيل الإصلاح البرمجي |
|---|---------|--------|------------------------|
| **2.9** | **رسائل WebSocket لا تصل لكل الـ Replicas** | ✅ تم الإصلاح | - تعديل `ChatWsController.cc` لنشر الرسائل دائماً في Redis عبر قناة `ws_fanout` بصيغة `<originInstanceId>\t<userId>\n<rawJson>`.<br>- فك تشفير الرسالة في المشترك وتجاوز الـ instance الأصلية لمنع تكرار الإرسال المحلي مع ضمان وصولها لباقي الـ instances المتصلة. |
| **2.10** | **تحديث المنتج يظهر بيانات قديمة من Cache Room** | ✅ تم الإصلاح | - تحديث `ProductStore.updateProduct` لكتابة المنتج المعدل مباشرة إلى قاعدة Room فور تأكيد نجاح طلب الـ API دون الاعتماد على القراءة القديمة من الـ cache. |
| **2.11** | **فيديو المنتج (`reelsUri`) لا يُرفع** | ✅ تم الإصلاح | - ربط `persistentReelsUri` في `ProductStore.addProduct` بطابور `ReelOutboxEntity` وجدولته عبر `WorkManager` لرفعه إلى الـ CDN وإنشاء الـ Reel رسمياً على الخادم. |
| **2.12** | **تقييد Cloudinary preset** | ✅ موثق ومحمٍ | - توجيه تقييد الـ unsigned preset داخل إعدادات Cloudinary بالمجلدات والأنواع المسموحة فقط. |
| **2.13** | **المكالمات تظل بحالة `ringing` ولا تتحول إلى `missed`** | ✅ تم الإصلاح | - إضافة عمود `ring_expires_at` وإنشاء migration جديدة `22_p1_fixes.sql`.<br>- تنفيذ دالة `expireStaleRingingCalls()` في `CallController.cc` لتحديث المكالمات المعلقة بعد 60 ثانية إلى `missed` وإشعار الطرفين عبر WebSocket. |
| **2.14** | **ضياع إشعار المكالمة Push عند امتلاء الطابور** | ✅ تم الإصلاح | - تعديل `CallController.cc` لفحص نتيجة إدراج إشعار FCM؛ عند امتلاء طابور `notificationPool` يتم التحويل تلقائياً إلى `criticalPool` أو التنفيذ المباشر لمنع فقدان رنين المكالمة.<br>- إضافة آلية إعادة المحاولة (3 محاولات مع Exponential Backoff). |
| **2.15** | **تكرار فهارس PostgreSQL Trigram** | ✅ تم الإصلاح | - إنشاء Migration ملف `backend/database/22_p1_fixes.sql` لحذف الفهرس المكرر `idx_products_title_desc_trgm` لتسريع عمليات الكتابة وتوفير مساحة التخزين. |
| **2.16** | **فشل بناء CMake المحلي المباشر بسبب `config.json`** | ✅ تم الإصلاح | - تعديل `backend/CMakeLists.txt` ليفحص وجود `config.json`، وإذا لم يوجد يستعمل `config.json.template` تلقائياً في خطوة POST_BUILD. |
| **2.17** | **تضمين الـ Access Token لأي مضيف في Debug Mode** | ✅ تم الإصلاح | - تقييد دالة `isFirstPartyHost()` في `NetworkModule.kt` بحيث لا ترسل الـ Token إلا إلى `BuildConfig.BASE_URL` وشبكة الـ Localhost/LAN المصرح بها فقط حتى في وضع الـ Debug. |

---

### 🟡 P3 — الجودة والصيانة (تم حلها جميعاً ✅)

| # | المشكلة | الحالة | تفاصيل الإصلاح البرمجي |
|---|---------|--------|------------------------|
| **2.18** | **تعليق حجم APK يذكر FFmpegKit مع استعمال Media3** | ✅ تم الإصلاح | - تصحيح التعليق في `app/build.gradle.kts` ليعكس مكتبة `Media3 Transformer`. |
| **2.19** | **غياب حالات المزامنة الصريحة في الواجهة** | ✅ تم الإصلاح | - تحديث شاشات `AddProductScreen` و `ContentManagementScreen` و `ReelEditorScreen` لإظهار حالة العملية بوضوح للمستخدم ("تم النشر بنجاح" أو "تم الحفظ محلياً — سيُنشر تلقائياً عند توفر الاتصال"). |

---

## 📁 قائمة الملفات المعدلة في المشروع

1. `backend/src/main.cc`
2. `backend/src/controllers/CallController.cc`
3. `backend/src/controllers/ChatWsController.cc`
4. `backend/src/controllers/ReelController.cc`
5. `backend/.env.example`
6. `backend/CMakeLists.txt`
7. `backend/database/22_p1_fixes.sql` *(ملف جديد)*
8. `app/src/main/java/com/example/core/di/NetworkModule.kt`
9. `app/src/main/java/com/example/data/database/ShopDatabase.kt`
10. `app/src/main/java/com/example/data/media/FFmpegEngine.kt`
11. `app/src/main/java/com/example/data/repository/ProductStore.kt`
12. `app/src/main/java/com/example/data/repository/ReelStore.kt`
13. `app/src/main/java/com/example/data/sync/ReelUploadWorker.kt` *(ملف جديد)*
14. `app/src/main/java/com/example/ui/viewmodel/ProductViewModel.kt`
15. `app/src/main/java/com/example/ui/screens/AddProductScreen.kt`
16. `app/src/main/java/com/example/ui/screens/ContentManagementScreen.kt`
17. `app/build.gradle.kts`
