# تقرير تدقيق طبقة قاعدة البيانات — GhassanStore

**نطاق التدقيق:** `backend/database/` (schema.sql + الترحيلات 02..23 + السكربتات)، `backend/docker-compose.yml`، `backend/.env.example`،|st quaery`backend/src` لاستخراج أنماط الاستعلامات ومفاتيح Redis.
**حالة الشجرة:** تحليل ملفات شجرة العمل الحالية مع وجود تغييرات غير ملتزم بها (23 ملفاً).
**إصدار PostgreSQL المُعلن:** `postgres:15.7-alpine` (`backend/docker-compose.yml:4`). لا يوجد أي تثبيت لإصدار PostgreSQL في `backend/.env.example` ولا في `migrate-prod.sh`.

---

## 1. الأخطاء والمشاكل الحرجة

### 1.1 [حرج] هجرة02 تعيد ترقيم `messages.conversation_seq` دون مزامنة `conversations.last_seq`

`backend/database/02_hardening.sql:22-30` تُسند `conversation_seq = ROW_NUMBER() OVER (PARTITION BY conversation_id ORDER BY timestamp, id)` لكل الرسائل، ثم `02_hardening.sql:31` تنشئ الفهرس الفريد `ux_messages_conv_seq_unique`. لكن **لا توجد أي هجرة تُحدِّث `conversations.last_seq`** (المعرَّف في `schema.sql:184`، والمضاف في `schema.sql:226-229`).mtx Confirmation:写字者 الوحيد لـ `last_seq` هو `UPDATE ... last_seq=last_seq+1` في `backend/src/controllers/ConversationController.cc:480-481` و`backend/src/controllers/ChatWsController.cc:609-611`.

**النتيجة:** على أي قاعدة بيانات تحتوي رسائل سابقة للترحيل، تصبح `messages.conversation_seq` = 1..N بينما `conversations.last_seq` = 0. أول رسالة جديدة تحصل على `seq = 1` → مخالفة `ux_messages_conv_seq_unique` → فشل دائم (HTTP 409/500) في إرسال الرسائل لكل المحادثات الموجودة مسبقاً.

### 1.2 [حرج] `notifications.metadata_json` — الفحص المسبق في هجرة 21 يفحص صفاً واحداً فقط

`backend/database/21_performance_and_correctness.sql:34-40` يستخدم `SELECT ... FROM notifications WHERE metadata_json IS NOT NULL AND metadata_json <> '' LIMIT 1`. الاكتشاف السليم كان `pg_input_is_valid()` (وهي دالة **PostgreSQL 16+** فقط، ومتعارضة مع `postgres:15.7-alpine` في `docker-compose.yml:4`). الاستبدال الحالي `PERFORM bad_row.metadata_json::jsonb` داخل `EXCEPTION` (السطر 42) **صحيح من ناحية توافق الإصدار**، لكنه يفحص صفاً واحداً عشوائياً فقط؛ فوجود صفوف تالفة أخرى لا يُكتشف في مرحلة الفحص. التخفيف هنا هو أن `ALTER TABLE ... TYPE jsonb` في `21_performance_and_correctness.sql:56-61` سيفشل بدوره تحت `ON_ERROR_STOP=1`، لكن الفشل سيحدث **بعد**Already إنشاء 13 فهرس `CONCURRENTLY` في السطور 1-29 و63-68، أي أن الترحيل يترك القاعدة في حالة جزئية.

### 1.3 [حرج] عدم وجود مسار تنظيف لـ `refresh_tokens` / `refresh_token_reuse`

الدالة `cleanup_expired_refresh_tokens()` معرَّفة في `backend/database/13_refresh_family.sql:19-30`. جدولتها في `backend/database/16_denormalized_counters.sql:139-146` مشروطة بوجود `pg_cron` في `pg_available_extensions`. صورة `postgres:15.7-alpine` **لا تحتوي `pg_cron`** ولم يُثبَّت في `docker-compose.yml`، فسقط الكتلة بالكامل إلى `EXCEPTION` في السطر 148-150. ولا يوجد أي.job بديل في `backend/src/main.cc` (المهام الدورية في `main.cc:337-394` تغطي `push_tokens` و`analytics_events` و`calls` فقط).

**النتيجة:** نمو غير محدود لجدولي التوكن و`refresh_token_reuse`، وتضخّم `idx_refresh_hash_expires` (`schema.sql:387`) و`idx_reuse_user_time` (`13_refresh_family.sql:12`).

### 1.4 [حرج] فهرس `messages.idempotency_key` عالمي بينما منطق التطبيق محلي`schema.sql:211` ينشئ `ux_messages_idempotency ON messages(idempotency_key) WHERE idempotency_key <> ''` — **فهرس فريد عالمي بلا `user_id` أو `conversation_id`**. لكن الكود في `backend/src/controllers/ConversationController.cc:466-469` و`499-502` يبحث بـ `WHERE idempotency_key=$1 AND sender_id=$2 AND conversation_id=$3`، والـ`ON CONFLICT` في السطر 494 يستنتج الفهرس العام نفسه. أي مفتاح idempotency مُعاد استخدامه في محادثة ثانية أو من مستخدم آخر يُنتج `DO NOTHING` ثم فشل بحث `winner` → `409 message_send_failed`. كما يصبح مفتاح idempotency عالقاً يشغّل منع الإدراج的用户ين.

### 1.5 [عالي] فقدان ذاكرة العدادات الدائمة (`merchants.has_subscription`)

`merchants.has_subscription` يُضبط `true` في `backend/src/controllers/PaymentController.cc:444` و`675`، ويُعاد `false` فقط في `505` و`617` (عند استرداد/إلغاء PayPal الصريح). لا توجد أي مهمة دورية تنفّذ `UPDATE merchants SET has_subscription=false` حيث `subscriptions.expires_at < NOW()`. بينما `PaymentController.cc:473-474` يستعلم `status='active' AND expires_at > NOW()` فيعرض "غير نشط". النتيجة: التطبيق يعرض التاجر كمشترك إلى الأبد (`SocialController.cc:719`, `AuthController.cc:420`) رغم انتهاء الاشتراك.

### 1.6 [عالي] تراجع المدفوعات يُحتسب مزدوجاً في إيرادات الإدارة

`backend/src/controllers/PaymentController.cc:615-621` عند refund يُدرج **صفاً جديداً** في `payments` بـ `amount='0.00'` و`status='refunded'`، ولا يُحدَّث الصف الأصلي `status='completed'` إطلاقاً. استعلامات الإيراد تعتمد `WHERE status='completed'` في `backend/src/controllers/AdminController.cc:62` و`124`، فتبقى قيمة المسترَد محتسبة. كذلك `idx_payments_status` (`21_performance_and_correctness.sql:16`) لا يميّز بين صفين بنفس `paypal_order_id`.

### 1.7 [عالي] هجرات قاتلة تُعيد كتابة جداول كاملة في كل نشر

- `backend/database/10_architecture_fixes.sql:16-20`: `UPDATE products ... WHERE p.merchant_name <> m.name` — مسح + تحديث كامل لـ `products`.
- `backend/database/16_denormalized_counters.sql:112-136`: ثلاثة `UPDATE ... WHERE counter IS DISTINCT FROM (subquery)` على `reels`/`merchants`.
- `backend/database/21_performance_and_correctness.sql:114-125`: إعادة احتساب `comments_count` و`followers_count` لكل الجداول.
- `backend/database/21_performance_and_correctness.sql:98-110`: تجميع `analytics_events` لآخر 90 يوماً مع `JOIN products`.

`migrate-prod.sh` لا يستخدم `schema_migrations` للتخطي، فكل تشغيل يعيد تنفيذ هذه التحديثات كاملة. تحت `statement_timeout=30000` (`docker-compose.yml:51`) ستفشل التحديثات الكبيرة على جداول كبيرة، وتترك الترحيل في حالة جزئية.

### 1.8 [عالي] جدول `analytics_events_daily` يُكتب ولا يُقرأ أبداً

- يُنشأ في `backend/database/21_performance_and_correctness.sql:89-95`.
- يُملأ في `21_performance_and_correctness.sql:98-110` ثم في `backend/src/main.cc:378-388`.
- **لا استعلام واحد يقرأه**: `backend/src/controllers/AnalyticsController.cc:89-141` و`backend/src/controllers/AiController.cc:232,235` يستعلامان `analytics_events` الخام مع `JOIN products`.

هذا جدول ميت: تكلفة كتابة + فهرس `idx_analytics_daily_merchant` (`21_performance_and_correctness.sql:96`) دون أي عائد.

### 1.9 [عالي] فرق-area زمني بين التجميع اليومي ولوحة التحليلات

`21_performance_and_correctness.sql:100` و`backend/src/main.cc:380` تستخدمان `(event_at AT TIME ZONE 'UTC')::date` (UTC صراحة)، بينما `backend/src/controllers/AnalyticsController.cc:91,97,109-121` تستخدم `date_trunc(...)` على `TIMESTAMPTZ` دون `AT TIME ZONE`، أي حسب `TimeZone` لجلسة الاتصال. عند تغيّر `TimeZone` (Neon/Oracle defaults مختلفة عن حاوية postgres التي تكون UTC) تتقدّم/تتراجع الإحصاءات اليومية عن السلسلة الزمنية، و`NOW()` في `07_media_quota.sql:3,13,15,18` يحدّد يوم الحصة حسب المنطقة الزمنية للجلسة → حدّ يومي غير مستقر.

### 1.10 [عالي] جداول وعُقد ميتة في المخطط

مُنشأة وفهرسة لكن بلا أي مرجع في `backend/src`:

| العنصر | إنشاء | فهرسة | الاستخدام |
|---|---|---|---|
| `ai_cache` | `schema.sql:338-346` | `schema.sql:346` | **لا يوجد** |
| `chat_history` | `schema.sql:347-354` | `schema.sql:354` | **لا يوجد** |
| `v_products_full` | `schema.sql:407-410`، `04_repair.sql:28-31`، `08_money_type.sql:52-55` | — | **لا يوجد** |
| `subscriptions.price` | مستهدَف في `08_money_type.sql:42-51` | — | العمود **غير موجود** في `schema.sql:292-303` (شروط `IF EXISTS` لا تتحقق) |

### 1.11 [متوسط] `03_audit_hardening.sql:3-17` كتلة تحويل `push_tokens` خطرة على قواعد قديمة

الكتلة تنفذ `RENAME COLUMN id TO user_id` ثم `DROP CONSTRAINT IF EXISTS push_tokens_pkey` ثم `ADD PRIMARY KEY (device_id)`. إذا كان الجدول القديم يحمل مفتاحاً أساسياً باسم مختلف (مثلاً قيد مضاف يدوياً) فإن `ADD PRIMARY KEY` يفشل بـ "multiple primary keys". كذلك `03_audit_hardening.sql:32-33` (`UPDATE push_tokens SET user_id = id`) يصبح **ميتاً** بعد التحويل المباشر. وفي `schema.sql:356` المعرّف `id UUID` مع `user_id TEXT NOT NULL REFERENCES merchants(id)`، أي أن التحويل ينتج `user_id` من نوع `TEXT` **بلا أي FK** إلى `merchants`.

### 1.12 [متوسط] لا تحقق من إصدار PostgreSQL في `migrate-prod.sh`

`backend/database/migrate-prod.sh:49-71` لا يستعلم `SELECT version()` ولا `current_setting('server_version_num')`. سكربت الترحيل مصمَّم لـ Neon/Oracle المُدار، وقد يكون إصداره16/17 بينما الحاوية 15.7 — أي انحراف غير مرئي.

### 1.13 [متوسط] `migrate-prod.sh` غير ذرّي على مستوى الملف

`backend/database/migrate-prod.sh:39` يستدعي `psql -f` لكل ملف على حدة، و`21_performance_and_correctness.sql` يخلط `CREATE INDEX CONCURRENTLY` (السطر 1-29، 63-68، 112-113) مع `DO` blocks وتغييرات نوع وجدول. أي فشل بعد السطر 29 يترك 13 فهرسًا جديدًا بلا إشعار بالمحاولات المتبقية، ويخرج السكربت بـ `exit 1` دون تدحرج.

### 1.14 [متوسط] جدول `schema_migrations` غير مُستخدم كسجل فعلي

يُنشأ في `08_money_type.sql:56-59` ويُكتب له فقط: `8` (`08:60`)، `17` (`17_chat_order_payment_hardening.sql:26`)، `18` (`18_media_assets.sql:150`)، `19` (`19_refresh_reuse_family.sql:15`)، `20` (`20_merchants_phone_unique.sql:17`). **لا يُقرأ في أي مكان** — لا في `migrate-prod.sh` ولا في `backend/src`. الترحيلات 2-7 و9-16 و21-23 لا تسجّل نفسها.

### 1.15 [متوسط] ترحيلان متناقضان مع `schema.sql` (تكلفة مهدورة + مصدر حقيقة غير موحّد)

- `02_hardening.sql:46-47` يُسقط `idx_calls_caller`/`idx_calls_callee` اللذين ينشئهما `schema.sql:285-286` → يُنشَآن ثم يُدمَّران في كل تهيئة جديدة.
- `04_repair.sql:1-2` يُسقط القيد `subscriptions_user_id_plan_id_status_key` الذي يعلنه `schema.sql:302`.
- `06_cleanup.sql:1-2` يُسقط `idx_products_title_trgm2`/`idx_products_desc_trgm2` اللذين ينشئهما `02_hardening.sql:20-21`.
- `22_p1_fixes.sql:6` يُسقط `idx_products_title_desc_trgm` الذي ينشئه `10_architecture_fixes.sql:33` و`schema.sql:394`.

`schema.sql` ليس الحالة النهائية للمخطط؛ على أي مخطط مُدار يُطبَّق فقط `schema.sql` (بلا ترحيلات) تختلف بنية الفهارس عن الإنتاج.

### 1.16 [متوسط] `ALTER COLUMN ... TYPE` حجب حصري طويل أثناء الترحيل

`08_money_type.sql:8-9, 18-19, 28-29, 38-39` تنفّذ `ALTER TABLE products/payments/orders ALTER COLUMN ... TYPE NUMERIC(12,2)`، وهي عملية **إعادة كتابة كاملة للجدول** تحت قفل `ACCESS EXCLUSIVE` — تُغلق القراءة والكتابة طيلة المدة. لا يوجد `lock_timeout` ولا `statement_timeout` مطبَّق داخل السكربت.

### 1.17 [متوسط] أنواع المال غير متسقة في `schema.sql`

`schema.sql:38` (`price DOUBLE PRECISION`)، `schema.sql:310` (`amount DOUBLE PRECISION`)، `05_orders.sql:7-8` (`unit_price`, `total_price DOUBLE PRECISION`). تُحوَّل إلى `NUMERIC(12,2)` في `08`، لكن `schema.sql` لا يعكس الحالة النهائية → كود جديد يكتب بـ `schema.sql` كمرجع سيكتب أخطاء عائمة في أعمدة النقود.

### 1.18 [منخفض] بطء ORDER BY في `07_media_quota.sql:12-20`

`reserve_upload_bytes` يعتمد `ON CONFLICT (user_id) DO UPDATE ... RETURNING bytes` — النمط صحيح وقابل للتسلسل. لكن `day DATE NOT NULL DEFAULT CURRENT_DATE` يُقيَّم بمنطقة الجلسة، و`release_upload_bytes` (`07:27-29`) يفلتر `WHERE user_id=$1 AND day=CURRENT_DATE`، فإن انزاح المنطقة الزمنية بين الاستدعاءين يفقد الرصيد المُحرَّر.

---

## 2. تصميم المخطط

### 2.1 الجداول الرئيسية ومفاتيحها

| الجدول | المفتاح | ملاحظات |
|---|---|---|
| `merchants` | `id TEXT` (`schema.sql:4`) | معرّف نصي وليس UUID؛ `created_at`/`updated_at` من نوع `BIGINT` ميلي (`schema.sql:21-22`) |
| `products` | `id TEXT` (`schema.sql:33`) | `FK merchant_id → merchants(id) ON DELETE CASCADE` (`schema.sql:44`) |
| `reels` | `id TEXT` (`schema.sql:122`) | `product_id ... ON DELETE SET NULL` (`schema.sql:123`) |
| `messages` | `id TEXT` (`schema.sql:192`) | `conversation_seq`BIGINT (`schema.sql:203`) |
| `conversations` | `id TEXT` (`schema.sql:174`) | `last_seq BIGINT` (`schema.sql:184`) |
| `calls` | `id BIGSERIAL` (`schema.sql:273`) | **النوع الوحيد التسلسلي** في المشروع — شذوذ |
| `media_assets` | `id UUID` (`schema.sql:444`) | |
| `push_tokens` / `auth_identities` / `chat_history` | `id UUID` / `id SERIAL` (`schema.sql:356,368,348`) | ثلاثة أنواع مفاتيح مختلفة في نفس المخطط |

### 2.2 [عالي] تمثيل مزدوج لصور المنتج: `images_uris` مقابل `images_uris_json`

`schema.sql:41` (`images_uris TEXT NOT NULL DEFAULT ''`، قائمة مفصولة بفواصل) و`schema.sql:42` (`images_uris_json JSONB NOT NULL DEFAULT '[]'`). الاثنان يُكتبان معاً في `backend/src/controllers/ProductController.cc:424`، ويقرأهما معاً `ProductController.cc:509`. الترحيل `18_media_assets.sql:95-103` ينسخ من النص إلى JSONB مرة واحدة فقط `WHERE images_uris_json = '[]'::jsonb` — أي أن **أي تصحيح لاحق على `images_uris` لا ينعكس على `images_uris_json` أبداً**. فهرس GIN على `search_vector` لا يشمل الصور، لكن تضخيم الصف (tokenization + overhead JSONB) يبقى. لا يوجد `CHECK` يضمن تطابق المصدرين.

### 2.3 [عالي] ازدواج الطوابع الزمنية داخل الصف الواحد

| الجدول | العمود 1 | العمود 2 | المصدر |
|---|---|---|---|
| `products` | `date_added BIGINT` (ms) | `created_at TIMESTAMPTZ` | `schema.sql:49,62` |
| `reels` | `date_added BIGINT` | `created_at TIMESTAMPTZ` | `schema.sql:145,146` |
| `messages` | `timestamp BIGINT` | `created_at TIMESTAMPTZ` | `schema.sql:199,200` |
| `conversations` | `last_message_at BIGINT` | `updated_at TIMESTAMPTZ` | `schema.sql:180,183` |
| `followers` | `created_at BIGINT` | — | `schema.sql:169` |
| `notifications` | `created_at BIGINT` | — | `schema.sql:269` |
| `ai_cache` | `created_at/expires_at BIGINT` | — | `schema.sql:342-343` |

الترشيح (`ORDER BY`) يعمل على `date_added`/`timestamp` (BIGINT) بينما الإحصاءات تعمل على `created_at`/`event_at` (TIMESTAMPTZ) → **لا يمكن استخدام فهرس واحد لapolِيمي**، ويصبح التقاطيع الزمنية في `AnalyticsController` و`AdminController` على أعمدة مختلفة عن مفاتيح الفرز.

### 2.4 [عالي] عدادات مقلّمة (Denormalized) غير متجانسة التنفيذ

| العدّاد | الدالة | النوع |
|---|---|---|
| `merchants.products_count` | `16_denormalized_counters.sql:30-57` | **إعادة احتساب كاملة** عند كل كتابة |
| `merchants.reels_count` | `16_denormalized_counters.sql:58-85` | **إعادة احتساب كاملة** |
| `reels.comments_count` | `21_performance_and_correctness.sql:69-78` | **زيادة/نقصان** |
| `merchants.followers_count` | `21_performance_and_correctness.sql:79-88` | **زيادة/نقصان** |

`16_denormalized_counters.sql:33-36, 44-47, 51-54, 61-64, 72-75, 79-82` تنفّذ `SELECT count(*)` داخل مشغّل `AFTER` على كل إدراج/تحديث → **تكبير في تكلفة الكتابة** بمقدار O(عدد منتجات التاجر) لكل عملية. العدّادات ذات الزيادة (`21:72, 74, 82, 84`) بلا آلية تسوية دورية → أي فقدان تحديث يعني انحرافاً دائماً (آخر تسوية في `21:114-125` وقت الترحيل فقط).

### 2.5 [عالي] `schema_migrations` + تعارض قيود الاشتراك

`schema.sql:302` يعلن `UNIQUE(user_id, plan_id, status)` ثم `04_repair.sql:1-2` يحذفه. النتيجة النهائية: `ux_one_active_subscription_per_user ON subscriptions(user_id) WHERE status='active'` (`schema.sql:305`). لكن الكود في `PaymentController.cc:438` و`669` يحذف كل الاشتراكات النشطة أولاً ثم يُدرج — أي أن **الفهرس الفريد لا يمنع أي شيء عملياً** ويكلّف تحديثات فهرس مجانية.

### 2.6 [عالي] نقص التطبيع: عدّاد `followers` مقابل `merchants.followers_count` + `notifications.metadata_json` مكرَّر

`followers` هو مصدر الحقيقة (`schema.sql:165-171`)، و`merchants.followers_count` نسخة مخزّنة (`schema.sql:10`)، وبيانات الممّر في `notifications.metadata_json` (`schema.sql:268`، يكتبها `backend/src/controllers/SocialController.cc:181-183`). حذف المتابعة (`SocialController.cc:219-222`) يحذف الإشعار عبر `metadata_json @> ...` في语句 واحد منفصل عن `DELETE FROM followers` (`SocialController.cc:215-217`) — **بلا معاملة**: إذا فشل الثاني يبقى-follow ويزول الإشعار (أو العكس).

### 2.7 [متوسط] `metadata_json` تحوّل من `TEXT` إلى `JSONB` في هجرة 21

`schema.sql:268` يعلن `metadata_json TEXT NOT NULL DEFAULT '{}'`، و`21_performance_and_correctness.sql:49-62` يحوّله إلى `jsonb`. الكتابة في `backend/src/controllers/ConversationController.cc:127` و`OrderController.cc:123` تمرّر JSON كنص. الفهرس `idx_notifications_actor` (`21:66-68`) على `jsonb_ops` يُستخدم فعلاً في `SocialController.cc:220-221` ✓.

### 2.8 [متوسط] قيود `CHECK` ناقصة على الحقول المحكومة

- `products.moderation_status` (`schema.sql:65`, `23_p1_product_moderation.sql:2`) و`reels.moderation_status` (`schema.sql:162`, `22_p1_fixes.sql:8`) — **بلا `CHECK IN (...)`**، بينما الكود يكتب حرفياً `'approved'`/`'rejected'` (`AdminController.cc:198, 217`).
- `products.currency` (`schema.sql:39`)، `payments.currency` (`schema.sql:311`)، `orders.status` في `05_orders.sql:10` له `CHECK` ✓ لكن `products.moderation_status` لا.
- `merchants.fcm_platform` (`schema.sql:20`) بلا `CHECK`.

### 2.9 [متوسط] `idx_products_location` غير صالحة لغرضها ولا تُستخدم

`schema.sql:71`: `CREATE INDEX ... ON products(latitude, longitude) WHERE latitude != 0`. بحث جغرافي بالأ半径 يحتاج `geography` + GiST أو `earthdistance`؛ فهرس B‑tree على عمودين عشريين لا يصلح له. والأهم: `backend/src/controllers/ProductController.cc:362-363, 424, 509, 576-577` يكتب ويقرأ الإحداثيات **حسب `id` فقط** — لا يوجد أي استعلام مكاني في المشروع → الفهرس كتابة بلا قراءة.

### 2.10 [متوسط] `refresh_token_reuse` بلا FK في لحظة الإنشاء

`13_refresh_family.sql:7-11` ينشئ الجدول بـ `user_id TEXT NOT NULL` **بلا مرجع**؛ يُضاف FK فقط في `16_denormalized_counters.sql:5-13` بعد حذف اليتامي في `16:1-2`. الترتيب صحيح في السكربت (`13` قبل `16`) ✓ لكنه هش: تشغيل `13` منفرداً يترك جدولاً بلا Referential Integrity.

### 2.11 [متوسط] `products.price` والتقييم: `REAL` للتقييم، `NUMERIC` للسعر

`schema.sql:48` `rating REAL` و`schema.sql:38` `price DOUBLE PRECISION`. التقييم `REAL` غير مناسب للتجميع (`AiController.cc:106` `AVG(price)`، `AiController.cc:261` `MIN/MAX/AVG(price)`).

### 2.12 [منخفض] `payments.subscription_id` و`paypal_event_id` غير مملوءين في مسار الالتقاط

`schema.sql:309, 315`، و`PaymentController.cc:433-436` يُدرج الدفعة **دون** `subscription_id`. العمود يبقى `NULL` دائمًا → FK غير مستغل.

---

## 3. الفهارس

### 3.1 [عالي] فهارس مكرّرة أو ميتة (قائمة كاملة)

| # | الفهرس | الموقع | السبب |
|---|---|---|---|
| 1 | `idx_merchants_email` | `schema.sql:24` | نسخة طبق الأصل من `merchants_email_key` الفريد المولَّد من `schema.sql:7` |
| 2 | `idx_products_merchant` | `schema.sql:67` | بادئة `idx_products_merchant_active_date` (`schema.sql:72`) و`idx_products_merchant_price` (`02_hardening.sql:15`) |
| 3 | `idx_products_category` | `schema.sql:68` | بادئة `idx_products_category_active_date` (`schema.sql:73`) |
| 4 | `idx_reels_merchant` | `schema.sql:148` | بادئة `idx_reels_merchant_cursor` (`21_performance_and_correctness.sql:4`) و`idx_reels_merchant_visible` (`schema.sql:390`) |
| 5 | `idx_reels_active_cursor` | `schema.sql:151` | مفتاحه **مطابق تماماً** لـ `idx_reels_feed_cover` (`15_reels_feed.sql:1-4`)，后者 يضيف `INCLUDE` → مُستهلَك كلياً |
| 6 | `idx_followers_follower` | `schema.sql:172` | بادئة القيد الفريد `UNIQUE(follower_id, following_id)` (`schema.sql:170`) |
| 7 | `idx_followers_pair_cover` | `02_hardening.sql:4` | نسخة طبق الأصل من القيد الفريد نفسه |
| 8 | `idx_conversations_user1` | `schema.sql:187` + `02_hardening.sql:9` | بادئة `idx_conversations_user1_recent` (`17_chat_order_payment_hardening.sql:7`) |
| 9 | `idx_conversations_user2` | `schema.sql:188` + `02_hardening.sql:8` | بادئة `idx_conversations_user2_recent` (`17:9`) |
| 10 | `idx_messages_idempotency_lookup` | `17:4-6` | **مطابق تماماً** لـ `ux_messages_idempotency` (`schema.sql:211`) — نفس العمود ونفس `WHERE` |
| 11 | `idx_messages_conversation_unread` | `21:63-65` | `(conversation_id, conversation_seq)` مع `WHERE sender_id IS NOT NULL` — و`sender_id` **NOT NULL** أصلاً (`schema.sql:194`) → المسند تحقّق-tautological والفهرس نسخة طبق الأصل من `idx_messages_conv_seq` (`schema.sql:212`) |
| 12 | `idx_comments_reel` | `schema.sql:251` | **مطابق تماماً** لـ `idx_comments_reel_ts` (`09_comment_images.sql:2`) |
| 13 | `idx_reel_likes_reel` | `schema.sql:259` | بادئة `UNIQUE(reel_id, user_id)` (`schema.sql:257`) |
| 14 | `idx_reel_likes_user` | `schema.sql:260` | نفس القيد |
| 15 | `idx_push_tokens_user_id` | `03_audit_hardening.sql:40` | **مطابق تماماً** لـ `idx_push_tokens_user` (`schema.sql:365`) |
| 16 | `idx_push_tokens_token` | `schema.sql:366` + `02:18` + `03:41` | نسخة طبق الأصل من القيد الفريد `token TEXT NOT NULL UNIQUE` (`schema.sql:358`) |
| 17 | `idx_auth_identities_provider` | `schema.sql:377` + `02:42` + `03:52` | نسخة طبق الأصل من `UNIQUE(provider, provider_subject)` (`schema.sql:374`) |
| 18 | `idx_refresh_token_hash` | `schema.sql:386` | بادئة `idx_refresh_hash_expires` (`schema.sql:387`) |
| 19 | `idx_calls_channel` | `schema.sql:287` | نسخة طبق الأصل من `channel TEXT NOT NULL UNIQUE` (`schema.sql:274`) |
| 20 | `idx_calls_caller_created` | `schema.sql:290` | **مطابق تماماً** لـ `idx_calls_participant_created` (`17:22`) |
| 21 | `idx_calls_callee_created` | `schema.sql:291` | **مطابق تماماً** لـ `idx_calls_callee_only_created` (`17:24`) |
| 22 | `idx_calls_ring_expires` | `schema.sql:288` | **مطابق تماماً** لـ `idx_calls_ring_expires_at` (`22_p1_fixes.sql:3-5`) |
| 23 | `ux_payments_paypal_event` | `schema.sql:319` | زائد: `paypal_event_id TEXT UNIQUE` في `schema.sql:315` — وPostgreSQL يعامل `NULL` ك(distinct) فلا حاجة لجزئية |
| 24 | `ux_payments_order` | `schema.sql:320` | زائد: `paypal_order_id TEXT UNIQUE` في `schema.sql:316` |
| 25 | `idx_subs_user` | `schema.sql:304` | بادئة `idx_subscriptions_user_status` (`17:20-21`) |
| 26 | `idx_subscriptions_pending` | `21:20-21` | `(user_id) WHERE status='pending'` — مجموعة جزئية من `idx_subscriptions_user_status(user_id, status)` → مُستهلَكة |
| 27 | `idx_orders_buyer` | `05_orders.sql:16` | بادئة `idx_orders_buyer_cursor` (`17:15-16`) |
| 28 | `idx_orders_merchant` | `05_orders.sql:17` | **مطابق تماماً** لـ `idx_orders_merchant_time` (`11_analytics_dashboard.sql:2`) وكلاهما بادئة `idx_orders_merchant_cursor` (`17:13-14`) |
| 29 | `idx_orders_status` | `05_orders.sql:19` | `WHERE status IN (...)` بدون أعمدة — `idx_orders_status_active` (`08_money_type.sql:62-64`) بنفس المسند ومفتاح `(status, created_at DESC)` يُغنيه |
| 30 | `idx_analytics_events_user_time` | `schema.sql:474` + `02:85` | **لا استعلام** يفلتر `analytics_events` بـ `user_id` |
| 31 | `idx_analytics_events_time_type` | `21:13-15` | مسند `WHERE user_id IS NOT NULL` لا يستبعد شيئاً، ومفتاحه بادئة `idx_analytics_events_time` (`11_analytics_dashboard.sql:1`) |
| 32 | `idx_media_assets_alive` | `schema.sql:458` + `18:16-17` | `ON media_assets(deleted_at) WHERE deleted_at IS NULL` — عمود واحد بمسند يجعله ثابتاً؛ الغرض الفعلي يغطيه `idx_media_assets_sweep` (`schema.sql:461`) |
| 33 | `idx_media_assets_sweep` | `schema.sql:461` | مفتاحه `(deleted_at)` ومسنده متطابقان مع `idx_media_assets_sweep_attempts` (`21:112-113`)，后者 أعمدة → مُستهلَك |
| 34 | `idx_conversation_reads_conv_user` | `17:11-12` | **مطابق تماماً** مع المفتاح الأساسي `PRIMARY KEY (conversation_id, user_id)` (`schema.sql:440`) |
| 35 | `idx_password_reset_lookup` | `schema.sql:433` + `02:65` | **لا استعلام** يستعمل `lower(email)` على `password_reset_tokens` — كلها بـ `user_id` (`AuthController.cc:620, 680, 705`) |
| 36 | `idx_products_title_desc_trgm` | `schema.sql:394` + `10:33` | أُسقط لاحقاً في `22_p1_fixes.sql:6` — إعلان ميت في `schema.sql` |

**الأثر:** ~36 فهرساً زائداً = عبء WAL وكتابة ووقت vacuum وcache pressure دون أي فائدة، مقابل 1GB حدّ ذاكرة و`maintenance_work_mem=128MB` (`docker-compose.yml:51`).

### 3.2 [عالي] فهارس ناقصة مبنية على استعلامات حقيقية موجودة

| الفهرس المطلوب | الاستعلام الح evidencing | الموقع |
|---|---|---|
| `reels (created_at) WHERE is_deleted=false` | `SELECT COUNT(*) FROM reels WHERE is_deleted=false AND created_at > NOW()-$1::interval` — لا يوجد **أي** فهرس على `reels.created_at` | `backend/src/controllers/AdminController.cc:59` |
| `analytics_events (product_id, lower(event_type), event_at DESC)` | تجميع `JOIN products p ON p.id=e.product_id WHERE p.merchant_id=$1 AND e.event_at >= ... AND lower(e.event_type)='view'` | `AnalyticsController.cc:95-96, 109-117, 125-129` |
| `refresh_tokens (family_id)` | `SELECT family_id FROM refresh_tokens WHERE user_id=$1 LIMIT 1` ثم `DELETE FROM refresh_tokens WHERE user_id=$1 AND family_id=$2` — **مسح كامل للجدول خارج المعاملة** في مسار كشف إعادة الاستخدام | `backend/src/services/AuthService.cc:921, 928` |
| `password_reset_tokens (user_id, created_at DESC) WHERE used_at IS NULL` | كل الاستعلامات تضيف `used_at IS NULL`، والفهرس الحالي `schema.sql:434` غير جزئي | `AuthController.cc:620, 680, 705` |
| `email_verification_tokens (user_id, created_at DESC) WHERE used_at IS NULL` | `DELETE ... WHERE user_id=$1 AND used_at IS NULL` | `AuthController.cc:195` |
| `notifications (user_id) WHERE is_read=false` فرعي أو `idx_notifications_unread` مُوسَّع | `idx_notifications_unread` (`21:11-12`) جزئي على `is_read=false` لكنه **لا يغطي** استعلام `SocialController.cc:290` (بدون `is_read`) | — |
| `products (category, likes DESC)` جزئي للاجTrending | `ORDER BY likes DESC,date_added DESC` مع `category = ANY(...)` — `idx_products_likes_rank` (`21:1-3`) على `likes DESC, rating DESC, ...` يكسر الترتيب عند `rating` | `backend/src/controllers/AiController.cc:211, 227` |

### 3.3 [عالي] عدم اتساق مسند الفهارس الجزئية بين `products` و`reels`

`15_reels_feed.sql:4` → `WHERE is_deleted = false AND is_visible = true` ✓ يطابق استعلام الخلاصة `backend/src/controllers/ReelController.cc:230`.
`15_reels_feed.sql:8` و`schema.sql:74` → `WHERE is_deleted = false` فقط ✗ **لا يطابق** استعلام المنتجات `backend/src/controllers/ProductController.cc:121, 223` الذي يفرض `AND is_visible=true AND moderation_status='approved'`.

**النتيجة:** خلاصة المنتجات العامة تمر على `idx_products_visible(is_deleted, is_visible, date_added DESC)` (`schema.sql:99`) ثم **تُعاد قراءة صف الوبر (heap) لكل صف** للتحقق من `moderation_status='approved'`، ولا يمكن استخدام `(date_added, id)` لشرط `id< $3` Stop-Key → ترقيم أعمق مما صُمم له.

### 3.4 [عالي] `idx_products_feed_cover` لا يغطي الاستعلام الفعلي

`15_reels_feed.sql:5-8`: `INCLUDE (title, price, currency, logo_uri, merchant_id, merchant_name, likes, rating)`. لكن `backend/src/controllers/ProductController.cc:246` يختار `id,title,category,quantity,price,currency,logo_uri,merchant_id,merchant_name,likes,rating,date_added` — **`category` و`quantity` غير مضمَّنين** → لا يمكن تنفيذ Index-Only Scan → قراءة heap لكل صف رغم أن الهدف كان التغطية الكاملة.

### 3.5 [متوسط] ترتيب `idx_reels_feed_cover` لا يطابق `ORDER BY`

`backend/src/utils/MediaCleanup.cc:445`: `ORDER BY (storage_kind = 'cloudinary') ASC, deleted_at ASC`. لا يوجد فهرس يغطي التعبير `storage_kind='cloudinary'` (كلا `idx_media_assets_sweep` و`idx_media_assets_sweep_attempts` يبدأ بـ `deleted_at`) → Sort لكل دورة تنظيف.

### 3.6 [متوسط] فهرس `idx_products_likes_rank` يستخدم `rating` القابل لـ NULL افتراضياً

`21_performance_and_correctness.sql:1-3`: `ON products(likes DESC, rating DESC, date_added DESC, id)`. `rating REAL NOT NULL DEFAULT 4.8` (`schema.sql:48`) ✓ غير قابل لـ NULL. لكن الترتيب `likes DESC, rating DESC, date_added DESC` لا يطابق `ORDER BY likes DESC, date_added DESC` في `backend/src/controllers/AiController.cc:152, 211, 227` → sort إجباري.

---

## 4. المعاملات والتسلسل (Locks)

### 4.1 [حرج] انظر1.1 — فجوة `last_seq`

### 4.2 [عالي] لا يوجد `lock_timeout` في أي معاملة

كل المعاملات في `backend/src` تضبط `statement_timeout` فقط: `OrderController.cc:180, 387`، `PaymentController.cc:326, 429, 594`، `ConversationController.cc:441, 618`، `ChatWsController.cc:571`، `AuthService.cc:873`. لا يوجد `SET LOCAL lock_timeout`. مع `SELECT ... FOR UPDATE` على `products` (`OrderController.cc:183`، `409`) و`conversations` (`ConversationController.cc:446`) و`refresh_tokens` (`AuthService.cc:879, 886`)، يمكن أن ينتظر الطلب 30 ثانية كاملة قبل الفشل → تراكم طلبات و tying-up لت-steal صفحات الاتصال.

### 4.3 [عالي] مسار `SELECT ... FOR UPDATE` على المنتجات يحمي المخزون بشكل صحيح`backend/src/controllers/OrderController.cc:181-211`: قفل صف على `products` ثم تحقق من `stock < qty` (السطر 191) ثم `UPDATE products SET quantity = quantity - $1` (السطر 211). هذا تسلسل سليم.-rollback يعمل عبر `trx->rollback()` في كل مسار خطأ (184, 186, 191, 202, 204, 227, 246) ✓. وإلغاء الطلب يعكس المخزون في معاملة مع `FOR UPDATE` على المنتج (`OrderController.cc:409-410`) ✓.

### 4.4 [عالي] مسار التفعيل المالي: `INSERT ... ON CONFLICT DO NOTHING` يُبتلع بصمت

`backend/src/controllers/PaymentController.cc:430-436` يتحقق من `payments WHERE paypal_order_id=$1 AND status='completed'`، ثم يُدرج بـ `ON CONFLICT DO NOTHING` — **دون فحص الصف المُعاد فعلاً**. إذا أُسقط الإدراج لتعارض، يتابع الكود إلى `PaymentController.cc:437-444` فيحذف الاشتراكات ويُدرج اشتراكاً نشطاً ويحدّث `has_subscription=true` — **تفعيل اشتراك دون صف دفع**. المسار نفسه في `PaymentController.cc:665-675`.

### 4.5 [عالي] عدّاد `followers_count` عبر مشغّل زيادة + تراجع الاشتراك

`21_performance_and_correctness.sql:82, 84`: `UPDATE merchants SET followers_count = followers_count + 1/-1`. مع `ON CONFLICT (follower_id, following_id) DO NOTHING RETURNING id` في `backend/src/controllers/SocialController.cc:168-174`، لا يُطلق المشغّل عند التعارض ✓. لكن `followers.id = me + "_" + target` (`SocialController.cc:167`) يُدرج كـ`TEXT PRIMARY KEY`؛ إذا تجاوزLength حداً فلا قيد. الأهم: `DELETE FROM followers` في `SocialController.cc:215-217` **ليس داخل معاملة** مع `DELETE FROM notifications` في `219-222` → إمكانية انحراف عابرة.

### 4.6 [عالي] مشغّل `sync_product_merchant_name` يكتب جدول `products` كاملاً

`schema.sql:110-120` و`10_architecture_fixes.sql:21-31`: `AFTER UPDATE OF name ON merchants FOR EACH ROW → UPDATE products SET merchant_name = NEW.name WHERE merchant_id = NEW.id`. أي تعديل اسم تاجر يُعيد كتابة كل منتجاته ويُطلق `trg_products_search` (`schema.sql:107-109`) لإعادة حساب `to_tsvector` لكل صف، و`trg_products_updated` (`schema.sql:402-403`). تكلفة كتابة O(منتجات التاجر).

### 4.7 [عالي] مشغّل `trg_products_search` يُطلق على كل تحديث

`schema.sql:108-109`: `BEFORE INSERT OR UPDATE ON products FOR EACH ROW` → يعيد حساب `to_tsvector('simple', title||description||category)` على **أي** تحديث، بما فيه `UPDATE products SET quantity = quantity - $1` في كل طلب طلب (`backend/src/controllers/OrderController.cc:211`). هذا يحافظ على سلامة الفهرس لكنه يهدر CPU لكل عملية بيع.

### 4.8 [متوسط] الحجز الذري للحصة ناقص

`reserve_upload_bytes` (`backend/database/07_media_quota.sql:7-23`) يضيف البايتات بشكل ذرّي ✓، لكن الاستدعاء في `backend/src/controllers/MediaController.cc:179-182` ثم فحص `total` مقابل الحصة **خارج معاملة** — النافذة بين الزيادة والفحص تسمح بتجاوز الحصة تحت التزامن. كذلك `MediaController.cc:214-225` يستدعي `reserve_upload_bytes($1, -delta)` لـ«تحرير» بايتات سالبة (المعامل `p_bytes` سالب → `CHECK (bytes >= 0)` على الجدول يحمي، لكن المنطق هش).

### 4.9 [متوسط] مستوى العزل الافتراضي (READ COMMITTED) غير كافٍ لمنطق التفعيل

`docker-compose.yml:51` لا يحدد `default_transaction_isolation`. تحت READ COMMITTED، نافذة `PaymentController.cc:430-444` (قراءة → إدراج) تسمح بتفعيلين متزامنين؛ الفهرس الفريد `ux_one_active_subscription_per_user` سيمنع الثاني بـ23505 → يُلتقط في `PaymentController.cc:450-458` ويُعاد `activation_failed` **رغم نجاح الدفع**. الحل: `SELECT ... FOR UPDATE` على صف `merchants` أو `INSERT ... ON CONFLICT` على الفهرس الفريد.

### 4.10 [متوسط] `pgbouncer` في وضع `transaction` غير متوافق مع الترحيل

`backend/docker-compose.yml:96` `POOL_MODE: "transaction"`. `CREATE INDEX CONCURRENTLY` / `DROP INDEX CONCURRENTLY` / `pg_sleep` / session-level advisory locks **غير مدعومة** في هذا الوضع. `migrate-prod.sh:39` يتصل بـ `DATABASE_URL` مباشرة (ليس عبر pgbouncer) ✓، لكن لا يوجد حارس يمنع التشغيل عبر المنفذ `6432`.

### 4.11 [متوسط] ميزانية الاتصالات

`docker-compose.yml:51`: `max_connections=60`. `pgbouncer` `MAX_CLIENT_CONN=200`, `DEFAULT_POOL_SIZE=20`, `MIN_POOL_SIZE=5`, `RESERVE_POOL_SIZE=5` (`docker-compose.yml:97-100`). `DB_CONNS` افتراضي 10 (`docker-compose.yml:190`, `.env.example:15`) ومقيَّد بـ `kMaxDbConns` في `backend/src/main.cc:298-312` ✓. حد_connections = 60 يظل متسعاً.

### 4.12 [منخفض] لا توجد `DEFAULT` للمعاملة في السكربتات

`migrate-prod.sh:39` يستدعي `psql -v ON_ERROR_STOP=1 -q -f` — كل جملة في معاملة ضمنية (autocommit). هذا **شرط لازم** لعمل `CREATE INDEX CONCURRENTLY` ✓ لكنه يعني أن فشل الجملة 30 في `21_performance_and_correctness.sql` لا يُلغي أثر السطور 1-29.

---

## 5. Redis

### 5.1 [عالي] لا يوجد أي طابور Redis

فحص `backend/src` لـ `LPUSH/RPUSH/BLPOP/BRPOP/XADD/XREADGROUP` يعطي **صفر نتائج**. الاستخدام الوحيد هو: cache-aside + عدّادات معدّلات + Pub/Sub. لذلك **قواعد موثوقية الطوابير (durable queue, at-least-once, DLQ) لا تنطبق**، وكل عمل غير متزامن يعتمد على `WorkerPools` داخل العملية (`backend/src/utils/WorkerPools.cc`) — أي أن أي إعادة نشر للـ`backend` تُسقط الأعمال المعلّقة.

### 5.2 [عالي] `volatile-lru` + `--save ""`: عدّادات الأممان قابلة للإسقاط تحت الضغط

`backend/docker-compose.yml:60`: `--maxmemory 448mb --maxmemory-policy volatile-lru --save ""`.

- `volatile-lru` يُسقط **المفاتيح التي لها TTL فقط**. كل كتابة `RedisCache::set` تمرّ بـ TTL موجب (5/10/60/300/86400 في `ProductController.cc:306, 512, 603`، `ReelController.cc:267, 510, 524`، `AnalyticsController.cc:224`، `ModerationController.cc:67`، `ReelController.cc:728`، `MediaController.cc:49`، `AuthController.cc:33, 796`، `EmailService.cc:14`) ✓ → لا يوجد تسريب مفاتيح دائمة.
- لكن عند امتلاء الذاكرة يُسقط Redis **عدّادات المعدّل** `rl:*` (`AuthController.cc:72-84`، `MediaController.cc:48`) → **fail-open أمني**: تجاوز `rl:login = 10/300s` يصبح ممكنًا أثناء ضغط الذاكرة. لا يوجد `volatile-ttl` ولا `allkeys-policy` مخصص، ولا `maxmemory-policy noeviction` للعدادات.
- mitigation موجود جزئيًا: المعدّل يعود للمفتاح المحلي `allowUploadBurst` (`MediaController.cc:33-45, 52`) عند فشل Redis، لكن ذاكرة العدّادات المحلية محدودة بـ 20000 مدخل (`MediaController.cc:34`) ومحدودة بالعملية الواحدة.

### 5.3 [عالي] انعدام الاستمرارية: عدّادات إعادة التعيين عند كل إعادة تشغيل

`--save ""` تعطّل RDB، ولا يوجد `appendonly`. `restart: unless-stopped` (`docker-compose.yml:70`) → أي إعادة تشغيل حاوية تفقد كل `rl:*` و`agora:tok:*` (`AuthController.cc:796`) ومفاتيح الكاش. لا عبء على الدقة (fail-open) لكنه **يُلغي أي ضمان عدّ，多次爆破 عبر إعادة التشغيل**.

### 5.4 [متوسط] هوامش الذاكرة

`maxmemory 448mb` مقابل `mem_limit: 600M` (`docker-compose.yml:71`) → هامش 152MB لـ AOF/RDB/fragmentation/allocator. `memswap_limit: 700M` يسمح بـ 100MB swap. `maxmemory-samples 8` أعلى من الافتراضي 5 → دقة إخراج أفضل ✓. المساحة المستخدمة فعلياً صغيرة (كاش بمفاتيح قصيرة + عدّادات).

### 5.5 [متوسط] إبطال الكاش عبر الإصدار يعمل داخل العملية فقط

`backend/src/utils/Cache.cc:59-73`: `versionedKey("products"|"reels", key)` يبني `ns:v<N>:key`، و`incrementProductVersion()`/`incrementReelVersion()` (`Cache.cc:65, 67`) **atomic في العملية فقط**. تُستدعى من `ProductController.cc:439, 793, 831`، `ReelController.cc:417, 450, 566, 686`، `AdminController.cc:204, 223`، `AuthController.cc:466-467` ✓. لكن المفاتيح المخزّنة في **Redis** (بادئة الإصدار القديمة) **لا تُحذف أبداً** → نسخ متعددة أو إعادة تشغيل تقرأ بيانات قديمة حتى انتهاء TTL (10 ثوانٍ). لا يوجد Pub/Sub لإJoy invalida.

### 5.6 [متوسط] تأخير TTL في `analytics:overview` غير متناسق مع بقية الكاش

`AnalyticsController.cc:75` يضع L1 بـ 60 ثانية، و`AnalyticsController.cc:224` يضع Redis بـ 300 ثانية. أي أن Redis يمكن أن يخدم نتيجة أقدم 5 دقائق مما يخدمه L1 → عدم اتساق بين burger الطلبات.

### 5.7 [متوسط] `REDIS_URL` لا يحمل كلمة المرور

`backend/.env.example:4`: `REDIS_URL=redis://redis:6379` و`.env.example:5`: `REDIS_PASSWORD=replace_me` منفصلة. `backend/src/utils/Cache.cc:143-162` (`resolveRedisPassword`) و`Cache.cc:29-56` (`redisAuthIfNeeded`) يتعاملان مع هذا ✓. لكن `docker-compose.yml:66` في healthcheck يستخدم `-a "$REDIS_PASSWORD"` ويُخرج تحذير إلى stderr → لا يكسر الفحص لكن pollutes السجل.

### 5.8 [منخفض] لا يوجد `CLIENT SETNAME` ولا مراقبة `evicted_keys`

`docker-compose.yml:60` لا يفعّل `notify-keyspace-events` ولا `maxmemory-eviction-tenacity`. `MetricsController.cc:101` يصدّر `ghassanstore_redis_available` فقط — لا مؤشر على `evicted_keys`/`expired_keys`، أي أن إبطال العدّادات لن يُكتشف.

---

## 6. الأداء

### 6.1 [حرج] N+1 داخل قاعدة البيانات في قائمة المحادثات

`backend/src/controllers/ConversationController.cc:184-188` و`204-208`:
```sql
LEFT JOIN LATERAL (
  SELECT COUNT(*) AS total FROM messages m
  WHERE m.conversation_id=c.id AND m.sender_id<>$1
    AND m.conversation_seq > COALESCE(cr.last_read_seq,0)
) u ON TRUE
```
عدّاد منفصل على `messages` لكل محادثة في النتيجة (حتى101 محادثة). الفهرس `idx_messages_conv_seq` (`schema.sql:212`) يخدم المسح لكنه **عدّ صفوف لكل صف** → O(conversations × messages_per_conversation) في مكالمة واحدة.

### 6.2 [عالي] شرط `OR` يمنع استخدام فهارس `(user1_id, last_message_at)` و`(user2_id, last_message_at)`

`backend/src/controllers/ConversationController.cc:189, 209`: `WHERE (c.user1_id=$1 OR c.user2_id=$1) ... ORDER BY c.last_message_at DESC, c.id DESC`. الفهارس `idx_conversations_user1_recent` / `idx_conversations_user2_recent` (`17:7-10`) لا يمكن لأي منهما إرضاء الترتيب منفرداً → BitmapOr + Sort. الحل: `UNION ALL` لفرعين مفهرسين.

### 6.3 [عالي] تقرير «كل المدة» بلا قيد زمني على جدول `payments`

`backend/src/controllers/AdminController.cc:62` و`124`:
```sql
SELECT COALESCE(SUM(amount),0) AS s, COUNT(*) AS n FROM payments WHERE status='completed'
```
بلا `created_at` حدّ، على جدول ينمو بلا حدّ. `idx_payments_status` (`21:16`) يحوله إلى Index-Only Scan كامل لعدد صحيح من الصفوف في كل نداء للوحة الإدارة.

### 6.4 [عالي] `OFFSET` عميق في ثلاث مسارات

| الاستعلام | أقصى OFFSET | الموقع |
|---|---|---|
| `SELECT ... FROM merchants ORDER BY created_at DESC LIMIT $1 OFFSET $2` | `(10000-1)*50 = 499,950` | `backend/src/controllers/AdminController.cc:103` (السقف في `AdminController.cc:101`) |
| `SELECT following_id FROM followers WHERE follower_id=$1 ORDER BY created_at DESC LIMIT $2 OFFSET $3` | غير محدود السقف (يقرأ من `limit`/`offset` مباشرة) | `backend/src/controllers/SocialController.cc:254` |
| `SELECT id,title,body,... FROM notifications WHERE user_id=$1 ORDER BY created_at DESC LIMIT $2 OFFSET $3` | غير محدود | `backend/src/controllers/SocialController.cc:290` |
| `... ORDER BY likes DESC,rating DESC,date_added DESC LIMIT $1 OFFSET $2` | | `backend/src/controllers/AiController.cc:152, 159` |
| `... ORDER BY m.conversation_seq DESC, m.id DESC LIMIT $2 OFFSET $3` | سقف 1000 | `backend/src/controllers/ConversationController.cc:311` (السقف `278`) |
| `... ORDER BY o.created_at DESC, o.id DESC LIMIT $2 OFFSET $3` | سقف 10000 | `backend/src/controllers/OrderController.cc:323` (السقف `289`) |

مسارات المنتجات/الريلز/الطلبات/الرسائل تستخدم keyset pagination ✓ (هذا جيد). مسارات **الإدارة والمتابعة والإشعارات** لا تزال OFFSET.

### 6.5 [عالي] `products` لا يمكنه تغطية استعلامات الـAI بسبب حرّاس `OR`

`backend/src/controllers/AiController.cc:196`:
```sql
WHERE is_deleted=false AND is_visible=true AND moderation_status='approved'
  AND ($1='' OR search_vector @@ plainto_tsquery($1))
  AND ($2='' OR category=$2)
  AND ($3<0 OR price>=$3) AND ($4<0 OR price<=$4)
  AND ($5::boolean=false OR date_added < $6 OR (date_added=$6 AND id < $7))
ORDER BY date_added DESC,id DESC LIMIT n
```
أربعة حرّاس `OR` تمنع استخدام `idx_products_feed_cover` / `idx_products_active_cursor` للترتيب المباشر. القاعدة نفسها في `backend/src/controllers/ProductController.cc:221` (`$1::boolean = false OR ...`) لمقدار المعامل العلوي فقط.

### 6.6 [متوسط] لا مهمة تقليم (prune) للجداول غير المحدودة

مهام `main.cc:337-394` تغطي: `push_tokens` (>90 يوم، `main.cc:349`)، `analytics_events` (>18 شهر، `main.cc:368`)، `calls` (>180 يوم، `main.cc:373`). **غير مغطاة:**
- `notifications` — لا تقليم أبداً، مع فهرس GIN `idx_notifications_actor` (`21:66-68`) وصيانة باهظة.
- `products` / `reels` المحذوفة منطقياً (`is_deleted=true`) — لا تقليم، والفهارس الجزئية كلها تتجاهلها لكن الجداول تنمو.
- `media_assets` مع `purged_at IS NULL` الو unsuccessful — يُدار بـ`purge_attempts` في `MediaCleanup.cc:464-492` ✓ لكن النطاق `WHERE purged_at IS NULL AND deleted_at IS NOT NULL AND (...)` (`MediaCleanup.cc:439-447`) يحتاج `idx_media_assets_sweep_attempts` ✓.

### 6.7 [متوسط] تقليم `analytics_events` ينفَّذ كحذف ضخم غير مجزّأ

`backend/src/main.cc:368`: `DELETE FROM analytics_events WHERE event_at < NOW() - INTERVAL '18 months'` — معاملة واحدة تحذف كل ما تجاوز 18 شهراً دفعة واحدة → bloat هائل وجدولMuable لا يُخلى (dead tuples لا تُجمع إلا بـ vacuum). يُنصح بـ `DELETE ... WHERE id IN (SELECT id ... LIMIT 10000)` متكرر.

### 6.8 [متوسط] `work_mem=4MB` مع تجميعات ثقيلة

`backend/docker-compose.yml:51`: `work_mem=4MB`, `maintenance_work_mem=128MB`, `shared_buffers=256MB`, `effective_cache_size=1GB`, `random_page_cost=1.1`.
- استعلامات `AnalyticsController.cc:90-104` و`109-121` (6 تجميعات فرعية) و`135-140` و`backend/src/controllers/AiController.cc:232, 235` تتجاوز4MB بسهولة عند أحجام حقيقية → External Merge Sort على قرص داخل حاوية بـ`mem_limit: 1G` (سطر 12).
- بناء فهارس GIN trgm على `products` (فهارس ضخمة تاريخياً) مع `maintenance_work_mem=128MB` قد يلتف إلى磁盘.
- **مفقود:** `jit=off` (JIT يضرّ الاستعلامات الصغيرة المتكررة)، `max_wal_size`، `checkpoint_timeout`، `timezone='UTC'` صراحة.

### 6.9 [متوسط] `idle_in_transaction_session_timeout=30000` + `pgbouncer` `SERVER_IDLE_TIMEOUT=30`

`docker-compose.yml:51` و`102` كلاهما 30 ثانية. أي معاملة تبدأ ولا تنتهي خلال 30 ثانية تُقتل من الخادم، ومعاملات `PaymentController`/`OrderController` تغلقBundle عبر HTTP خارجي (PayPal) في **نفس** المسار (`PaymentController.cc:380-424` قبل فتح المعاملة ✓ لكن `PaymentController.cc:430-449` تليها `capture` HTTP). في `PaymentController.cc:592-676` تفتح المعاملة قبل قراءة الطلب خارجي؟ لا، الطلب خارجي أولاً ✓. الخطر متبقٍّ في زمن المعاملة نفسه.

### 6.10 [منخفض] `idx_products_location` لا يدعم أي استعلام (انظر 2.9)

---

## 7. النسخ الاحتياطي والاستعادة

### 7.1 [عالي] لا يوجد أي جدولة للنسخ الاحتياطي

`backend/database/backup-prod.sh` موجود لكنه **لا يُستدعى من أي مكان آلي**: لا cron، لا systemd timer، لا خدمة docker، لا CI (فحص المستودع بالكامل يعطي فقط `backup-prod.sh` و`migrate-prod.sh`). النسخ الاحتياطي يدوي 100% → RPO غير محدد فعلياً. الرسالة `RPO 24h` في `backup-prod.sh:43` **ادّعاء بلا آلية داعمة**.

### 7.2 [عالي] لا يوجد تمرين استعادة (restore drill)

`backup-prod.sh:32-34` يتحقق بـ`pg_restore --list` — وهذا **يقرأ فهرس TOC فقط** ولا يتحقق من سلامة البيانات. `backup-prod.sh:36-38` يتحقق من `tar -tzf` (فهرس الأرشيف فقط). لا يوجد في المستودع أي سكربت يستعيد إلى قاعدة بيانات فعلية ويتحقق من `SELECT count(*)` على جداول المفتاح.

### 7.3 [عالي] النسخ الاحتياطي قبل الترحيل يُكتب داخل شجرة المستودع ولا يُنظَّف

`backend/database/migrate-prod.sh:29`: `BACKUP_FILE="$SCRIPT_DIR/backup-pre-migrate-$STAMP.sql"` — يُكتب في `backend/database/` **وليس** في `$BACKUP_DIR/backups`، فلا يشمله منطق الاحتفاظ في `backup-prod.sh:41-42`، ولا يُنقل خارج المضيف. 있고 `.sql` ضخم في مجلد الترحيلات لتخلطه مع الكود. كما لا يُتحقق من صلاحيته (لا `psql --dry-run` ولا فحص).

### 7.4 [متوسط] `pg_dump` بنسق `-F p` قبل الترحيل

`backend/database/migrate-prod.sh:31`: `pg_dump "$DATABASE_URL" -F p -f ...` — النسخة النصية أبطأ وأكبر بكثير من `-F c` المخصص في `backup-prod.sh:22`. مقبول لأمان الاستعادة الفوري، لكنه لا ينسخ الأدوار/الامتيازات.

### 7.5 [متوسط] تغطية التراجع (Rollback) شبه معدومة

يوجد ملف تراجع واحد فقط: `backend/database/rollback-05.sql` (3 أسطر، يحذف `orders`). **الترحيلات 02, 03, 04, 06..24 بلا أي سكربت تراجع.** العملي القسري:
- `08_money_type.sql:8-39` تحويل `DOUBLE PRECISION → NUMERIC(12,2)` **غير قابل للعكس** بخسارة (قيم بأكثر من منزلتين عشرية).
- `21_performance_and_correctness.sql:49-62` تحويل `metadata_json TEXT → jsonb`.
- `20_merchants_phone_unique.sql:10-13` يمسح أرقام هواتف مكرّرة نهائياً.
- `02_hardening.sql:24-30` + `02:31` يعيد ترقيم `conversation_seq` بشكل دائم.
- `03_audit_hardening.sql:12-16` يعيد تسمية أعمدة.

### 7.6 [متوسط] `backup-prod.sh` لا يغطي حالة الـ`pgdata` المحلية

`backend/database/backup-prod.sh:7-11` يرفض صراحةً النسخ من `db:5432`/`localhost`/`127.0.0.1`. لذا إذا كان التطوير/الاختبار يعتمد على حاوية `postgres:15.7-alpine` مع `pgdata` (مجلد named volume، `docker-compose.yml:22, 310`)، فلا يوجد أي نسخ احتياطي له.

### 7.7 [متوسط] نسخة الوسائط تُحزم كاملة بلا تمييز

`backend/database/backup-prod.sh:24-27`: `tar -czf ... -C "$(dirname "$MEDIA_DIR")" "$(basename "$MEDIA_DIR")"` — بلا تصفية، ومع `REtention=14` نسخة. مع نمو `uploads` يصبح الأرشيف ضخمًا وكل نسخة تكرّر كل الملفات. لا تمييز بين `media_assets.deleted_at IS NULL` و`purged_at IS NOT NULL` (المتاح في `schema.sql:455-456`).

### 7.8 [متوسط] لا يوجد `wal-g`/`barman`/PITR

لا WAL archiving ولا `archive_mode` — RPO يفقد أي معاملة بين النسخ (24 ساعة إن كان يدوياً). لـ Neon هذا مُدار، لكن لـ Oracle VM المُشار إليه في `migrate-prod.sh:21` لا يوجد دليل على WAL archiving.

### 7.9 [منخفض] `scripts/bssh_table.sh` أداة تنفيذ DDL سريعة لكنها لا تُراجع

`backend/database/scripts/bssh_table.sh:14` ينفّذ SQL arbitra مع `statement_timeout=5000` على `DATABASE_URL` **دون أي حارس علىateness الإنتاج** (بخلاف `migrate-prod.sh:17-23` و`backup-prod.sh:7-11`). `statement_timeout=5s` في `:14` لا يحمي من DDL مدمّر (DDL سريع لكن `DROP TABLE` لا رجعة فيه).

### 7.10 [منخفض] حارس القاعدة المحلية في السكربتات غير محكم

`migrate-prod.sh:18` و`backup-prod.sh:8` يستخدمان نمط `*@localhost*` / `*@127.0.0.1*` — لا يغطي `postgresql:///ghassanstore` (مقبس محلي)، ولا `postgres://user@192.168.x.x:5432/...` (شبكة محلية).

---

## 8. أهم ١٠ إصلاحات مرتبة حسب الأولوية

| # | الإصلاح | الموقع | الشدة |
|---|---|---|---|
| 1 | **إصلاح فجوة `last_seq`:** أضف هجرة `UPDATE conversations c SET last_seq = COALESCE(MAX(m.conversation_seq),0) FROM messages m WHERE m.conversation_id = c.id GROUP BY c.id` قبل إنشاء `ux_messages_conv_seq_unique` (أو اجعل `last_seq` يُشتق بـ`max(conversation_seq)+1` عند القراءة). بدونه، كل محادثة سابقة للترحيل **معطّلة عن الإرسال نهائياً** | `backend/database/02_hardening.sql:22-31` | حرج |
| 2 | **جدولة تنظيف التوكنات:** استبدل الاعتماد على `pg_cron` بمهمة دورية في `main.cc` (نفس نمط `push_tokens` في `main.cc:348-349`) تستدعي `SELECT cleanup_expired_refresh_tokens()` كل 15 دقيقة، أو ثبّت `pg_cron` في الصورة | `backend/database/16_denormalized_counters.sql:139-150` | حرج |
| 3 | **نطاق `messages.idempotency_key`:** استبدل الفهرس الفريد العام بـ`UNIQUE (conversation_id, sender_id, idempotency_key) WHERE idempotency_key <> ''` (مع هجرة `DROP` + `CREATE CONCURRENTLY`)، وصحّح استعلام `ON CONFLICT` و`winner` ليتطابقا | `backend/database/schema.sql:211` + `backend/src/controllers/ConversationController.cc:466-502` | حرج |
| 4 | **مهمة انتهاء الاشتراك:** أضف مهمة كل 6 ساعات تنفّذ `UPDATE merchants m SET has_subscription=false WHERE has_subscription AND NOT EXISTS (SELECT 1 FROM subscriptions s WHERE s.user_id=m.id AND s.status='active' AND (s.expires_at IS NULL OR s.expires_at>NOW()))` | `backend/src/main.cc:364-394` + `backend/src/controllers/PaymentController.cc:444` | عالٍ |
| 5 | **تصحيح منطق الاسترداد:** بدل إدراج صف `amount='0.00'` جديد، نفّذ `UPDATE payments SET status='refunded' WHERE paypal_order_id=$1`، أو استثنِ المدفوعات المستردة من `SUM` في التقارير | `backend/src/controllers/PaymentController.cc:615-621` + `backend/src/controllers/AdminController.cc:62,124` | عالٍ |
| 6 | **إصلاح فهارس خلاصة المنتجات:** أنشئ `idx_products_feed_cover_public ON products(date_added DESC, id DESC) INCLUDE (title, price, currency, logo_uri, merchant_id, merchant_name, likes, rating, category, quantity) WHERE is_deleted=false AND is_visible=true AND moderation_status='approved'`، واحذف `idx_products_active_cursor` و`idx_products_feed_cover` (المسند ناقص) | `backend/database/15_reels_feed.sql:5-8` + `backend/database/schema.sql:74` | عالٍ |
| 7 | **الفهرس الناقص لـ `reels.created_at`:** `CREATE INDEX CONCURRENTLY idx_reels_created ON reels(created_at) WHERE is_deleted=false` — يغذّي عدّاد لوحة الإدارة | `backend/src/controllers/AdminController.cc:59` | عالٍ |
| 8 | **قاعدة استعادة مُفعّلة:** أضف خدمة/مهمة مجدولة تستدعي `backend/database/backup-prod.sh` يومياً، وانقل نسخة ما قبل الترحيل إلى `$BACKUP_DIR` بدل شجرة المستودع، وأضف تمرين استعادة دوري إلى قاعدة مؤقتة مع تحقق `count(*)` | `backend/database/backup-prod.sh:1-44` + `backend/database/migrate-prod.sh:29` | عالٍ |
| 9 | **فهرس `refresh_tokens(family_id)`:** `CREATE INDEX CONCURRENTLY idx_refresh_family ON refresh_tokens(family_id) WHERE family_id IS NOT NULL` — يزيل المسح الكامل لجدول التوكنات من مسار كشف إعادة الاستخدام | `backend/src/services/AuthService.cc:921, 928` | عالٍ |
| 10 | **تقليص٣٦ فهرساً مكرراً** — ابدأ بالأكثر تكراراً: `idx_push_tokens_user_id` (`03_audit_hardening.sql:40`)، `idx_messages_idempotency_lookup` (`17:4-6`)، `idx_messages_conversation_unread` (مسند تحقّق-tautological، `21:63-65`)، `idx_calls_ring_expires_at` (`22_p1_fixes.sql:3-5`)، `idx_calls_participant_created`/`idx_calls_callee_only_created` (`17:22-25`)، `idx_comments_reel_ts` (`09_comment_images.sql:2`)، `ux_payments_paypal_event`/`ux_payments_order` (`schema.sql:319-320`)، `idx_conversation_reads_conv_user` (`17:11-12`)، `idx_media_assets_alive` (`schema.sql:458`) | انظر الجدول 3.1 | عالٍ |

**إضافاتworth تذكر بنفس الرتبة (حرج/عالٍ):**
- استبدال فحص `LIMIT 1` في `21_performance_and_correctness.sql:34-40` بفحص كامل أو Simply let `ALTER TYPE` يفشل (مع `DROP` للفهارس المُنشأة جزئياً). — حرج
- قرار مصيري حول `analytics_events_daily`: إمّا تقرأه `AnalyticsController` (فهو الحل المُعدّ أصلاً) أو احذفه مع `idx_analytics_daily_merchant`. — عالٍ
- إصلاح N+1 في `ConversationController.cc:184-188` عبر `conversation_reads`-denormalized `unread_count` مُحدَّث بالمشغّلات. — عالٍ
- تحويل عدّادات `products_count`/`reels_count` من إعادة احتساب إلى زيادة/نقصان مثل `21_performance_and_correctness.sql:69-88`، مع مهمة تسوية دورية. — عالٍ