# تقرير تدقيق واجهة المستخدم وتجربة الاستخدام — GhassanStore (Android / Jetpack Compose)

**نطاق الفحص:** `app/src/main/java/com/example/ui/` (كل الشاشات والمكوّنات والسمة والتنقّل والحالة والـ ViewModels والذكاء الاصطناعي) + `app/src/main/res/` + `app/src/main/AndroidManifest.xml` + `app/src/test/screenshots/`.
**حالة الشجرة:** تقييم على الملفات الحالية في شجرة العمل مع تغييرات غير مُودَعة (`ChatScreen`، `ExploreScreen`، `HomeScreen`، `MessagesScreen`، `ReelViewScreen`، `VideoCallScreen`، `VoiceCallScreen`، `DeliveryCompaniesScreen`، `AndroidManifest.xml`).
**المنهجية:** فحص ساكن لكود Compose + تتبّع كل مسار تنقّل وكل استدعاء لكل دالة واجهة مستخدم (dead-code detection). لم يُنفَّذ أي بناء أو اختبار (المشروع غير مُعدّ للبناء في هذا السياق)، وكل الاستنتاجات مبنية على أسطر الشيفرة المُشار إليها.
**إجمالي الحجوم:** 36 ملف شاشة (≈ 13,100 سطر)، 17 ملف مكوّن (≈ 1,750 سطر)، 7 ملفات سمة، 6 ملفات ViewModel في `ui/viewmodel/`، 3 ملفات حالة/سلاسل.

---

## 1. جرد الشاشات الكامل

| # | الشاشة / المكوّن | file:line | الوظيفة | الحالة | بيانات حقيقية |
|---|---|---|---|---|---|
| 1 | `SplashScreen` | `screens/SplashScreen.kt:26` | تشغيل `VideoView` لفيديو `splash_market` ثم التحويل | تجريبية | لا (فيديو محلي ثابت) |
| 2 | `LoginScreen` (دخول + تسجيل) | `screens/LoginScreen.kt:77` | دخول بالبريد/الهاتف، Google، Facebook | مكتملة وظيفياً / **معطوبة في الوضع الفاتح** | نعم (Firebase + backend) |
| 3 | `ForgotPasswordScreen` / `ForgotPasswordFlow` | `screens/ForgotPasswordFlow.kt:55` / `:89` | استعادة كلمة المرور (بريد أو هاتف Firebase SMS) بثلاث خطوات | مكتملة | نعم |
| 4 | `EmailVerificationScreen` | `screens/EmailVerificationScreen.kt:39` | إدخال رمز التحقق (6 خانات) | مكتملة | نعم |
| 5 | `HomeScreen` | `screens/HomeScreen.kt:54` | بحث + بانرات + فئات + شبكة منتجات | مكتملة | نعم (Room + Paging) |
| 6 | `HeroBannerCarousel` | `screens/HomeScreen.kt:219` | 4 بانرات تسويقية ثابتة | تجريبية (بيانات ثابتة) | **لا** |
| 7 | `CategoryRow` | `screens/HomeScreen.kt:572` | 5 فئات ثابتة + "المزيد" | جزئية (المزيد لا يفتح شيئًا) | **لا** |
| 8 | `ExploreScreen` (ريلز) | `screens/ExploreScreen.kt:70` | مشغّل ريلز عمودي + لايك + تعليق + مشاركة | مكتملة | نعم |
| 9 | `InstagramCommentsSheet` | `screens/ExploreScreen.kt:937` | تعليقات الريل + إرفاق صورة | مكتملة | نعم |
| 10 | `ReelViewScreen` | `screens/ReelViewScreen.kt:31` | عرض ريل واحد | مكتملة | نعم |
| 11 | `ProductDetailsScreen` | `screens/ProductDetailsScreen.kt:54` | تفاصيل منتج + طلب + تواصل + خريطة + QR | مكتملة | نعم |
| 12 | `ProfileScreen` (حسابي) | `screens/ProfileScreen.kt:51` | منتجاتي/ريلاتي/المتجر + تعديل الملف | مكتملة | جزئي (البيو من SharedPreferences) |
| 13 | `MerchantProfileScreen` | `screens/MerchantProfileScreen.kt:52` | ملف تاجر آخر | مكتملة | جزئي (البيو ثابت) |
| 14 | `MerchantsScreen` | `screens/MerchantsScreen.kt:47` | قائمة المتاجر + بحث + فرز | مكتملة | نعم |
| 15 | `DashboardScreen` | `screens/DashboardScreen.kt:74` | إحصائيات + WebSocket حيّ + رسوم بيانية | جزئية | نعم |
| 16 | `SettingsScreen` | `screens/SettingsScreen.kt:63` | المظهر، اللغة، الأمان، الدعم، الاشتراك | مكتملة | جزئي |
| 17 | `AccountSettingsScreen` | `screens/AccountSettingsScreen.kt:33` | طريقة الدخول + حذف الحساب | مكتملة | نعم |
| 18 | `SubscriptionScreen` | `screens/SubscriptionScreen.kt:46` | خطط الدفع عبر PayPal | مكتملة | نعم |
| 19 | `AiChatScreen` | `screens/AiChatScreen.kt:63` | مساعد AI (Sales Coach) | مكتملة | نعم |
| 20 | `MessagesScreen` | `screens/MessagesScreen.kt:41` | قائمة المحادثات + بحث | مكتملة | نعم |
| 21 | `ChatScreen` | `screens/ChatScreen.kt:81` | محادثة: نص/صورة/ملف/صوت/منتج/موقع | مكتملة (١٥٤٨ سطر) | نعم |
| 22 | `VoiceCallScreen` | `screens/VoiceCallScreen.kt:52` | مكالمة صوتية WebRTC | مكتملة | نعم |
| 23 | `VideoCallScreen` | `screens/VideoCallScreen.kt:54` | مكالمة فيديو WebRTC | مكتملة | نعم |
| 24 | `CallIncomingOverlay` | `screens/CallIncomingOverlay.kt:59` | تراكب المكالمة الواردة | مكتملة | نعم |
| 25 | `NotificationsScreen` | `screens/NotificationsScreen.kt:41` | إشعارات + فلاتر + حذف بالسحب | مكتملة (بلا تفاعل) | نعم |
| 26 | `FavoritesScreen` | `screens/FavoritesScreen.kt:35` | المفضلة (منتجات + ريلز) | مكتملة | نعم |
| 27 | `OrdersScreen` | `screens/OrdersScreen.kt:32` | طلباتي + حذف | جزئية (بلا تحميل/بلا خطأ) | نعم |
| 28 | `ContentManagementScreen` | `screens/ContentManagementScreen.kt:51` | إدارة منتجات/ريلز + تحرير | مكتملة | نعم |
| 29 | `AddProductScreen` | `screens/AddProductScreen.kt:50` | نشر منتج مع GPS وصور | مكتملة | نعم |
| 30 | `ReelEditorScreen` | `screens/ReelEditorScreen.kt:57` | استوديو الريلز | مكتملة (١٢٥٧ سطر) | نعم |
| 31 | `ReelTrackingScreen` | `screens/ReelTrackingScreen.kt:39` | متابعة نشر الريلز | مكتملة | نعم |
| 32 | `QrScannerScreen` | `screens/QrScannerScreen.kt:65` | مسح QR/باركود بالكاميرا + معرض | مكتملة **لكن غير قابلة للوصول** | نعم |
| 33 | `BarcodeDetailScreen` | `screens/BarcodeDetailScreen.kt:36` | عرض باركود المنتج + بياناته | جزئية | نعم |
| 34 | `PrivacyPolicyScreen` | `screens/PrivacyPolicyScreen.kt:32` | WebView لثلاث صفحات قانونية | **معطوبة (روابط تجريبية)** | **لا** |
| 35 | `DeliveryCompaniesScreen` | `screens/DeliveryCompaniesScreen.kt:35` | شركات التوصيل | **فارغة دائمًا** | **لا** |
| 36 | `CategoriesBrowserScreen` | `screens/CategoriesBrowserScreen.kt:47` | تصفح الفئات | **غير قابلة للوصول** | نعم |
| 37 | `EditProfileScreen` | `screens/EditProfileScreen.kt:40` | تعديل الملف | **غير قابلة للوصول** | نعم |
| 38 | `OtpBoxes` / `OtpResendRow` | `screens/OtpBoxes.kt:55` / `:171` | إدخال OTP + إعادة إرسال | مكتملة | — |
| 39 | `DrawerContent` | `navigation/components/DrawerContent.kt:36` | القائمة الجانبية (١٢ بند) | مكتملة | — |
| 40 | `AddProductBottomSheet` | `navigation/components/AddProductBottomSheet.kt:28` | ورقة «إضافة» (منتج/ريلز) | مكتملة | — |
| 41 | `AppNavigation` + `AppBottomNavigation` | `navigation/AppNavigation.kt:53` / `:748` | الرسم البياني للتنقّل + الشريط السفلي | مكتملة | — |

**مكوّنات نظام التصميم الميتة (لا استدعاء خارج التعريف — تم التحقق بعدّ المطابقات):**
`ErrorState` (`components/States.kt:224`)، `SecondaryButton` (`Buttons.kt:68`)، `GsPrimaryButton` (`Buttons.kt:57`)، `PremiumLockedCard` (`States.kt:185`)، `LoadingState` (`States.kt:57`)، `LoadingOverlay` (`States.kt:80`)، `ShimmerBox` (`States.kt:49`)، `AnimatedIconContainer` (`States.kt:148`)، `GsTopBar` (`Layouts.kt:69`)، `GsSearchBar` (`Inputs.kt:17`)، `GradientCard` (`Cards.kt:24`)، `StatCard` (`Cards.kt:38`)، `GsProfileCard` (`Cards.kt:85`)، `LiquidButton` (`LiquidButton.kt:34`)، `GlassmorphismContainer`+`FullScreenGlassOverlay` (`Glassmorphism.kt:21`/`:53`)، `AnimatedTicker` (`AnimatedTicker.kt:13`)، `PriceText`/`RatingRow`/`QuantityStepper`/`DiscountBadge` (`Commerce.kt:31/61/95/131`)، `SelectableChip`/`GradientActionButton`/`ProfileActionButton` (`Buttons.kt:90/128/155`)، `GsButton`/`GsOutlinedButton`/`GsChip`/`GsFab`/`GsBottomSheet` (`MaterialComponents.kt:41/67/140/208/229`)، `GradientBackground` (`Layouts.kt:21`)، و整个 `AppStrings.kt` (268 سطرًا) مع `LocalAppStrings` غير مستهلك في أي شاشة.
**الخطورة: متوسط** — نحو 1,150 سطرًا من كود واجهة ميت + ازدواجية مع بدائل حيّة (GsSearchBar/GsTopBar مقابل OutlinedTextField/TopAppBar المضمّنة).

---

## 2. خريطة التنقل

### 2.1 التعريفات والمسارات — `navigation/Screen.kt:2-63`

| المسار | screen:line | الوسائط (arguments) |的点 Reachability |
|---|---|---|---|
| `login` | `Screen.kt:4` | — | ✅ من `AppNavigation.kt:253` + `AppNavigation.kt:154` |
| `forgot_password?email={email}` | `Screen.kt:5` | `email` (String, default "") | ✅ `AppNavigation.kt:262` |
| `home` | `Screen.kt:9` | — | ✅ `AppNavigation.kt:220` |
| `explore` | `Screen.kt:10` | — | ✅ `AppNavigation.kt:299` |
| `dashboard` | `Screen.kt:11` | — | ✅ `AppNavigation.kt:319` |
| `profile` | `Screen.kt:13` | — | ✅ `AppNavigation.kt:429` |
| `product/{productId}` | `Screen.kt:38` | `productId` | ✅ `AppNavigation.kt:607` |
| `barcode_detail/{productId}` | `Screen.kt:54` | `productId` | ✅ `AppNavigation.kt:636` |
| `qr_scanner` | `Screen.kt:41` | — | ❌ **مست registrations فقط** |
| `merchant_profile/{merchantId}` | `Screen.kt:48` | `merchantId` | ✅ |
| `reel_view/{reelId}` | `Screen.kt:14` | `reelId` | ✅ |
| `reel_editor` | `Screen.kt:17` | — | ✅ `AddProductBottomSheet.kt:104` |
| `reel_tracking/{reelId}` | `Screen.kt:60` | `reelId` | ✅ `AppNavigation.kt:468` |
| `content_management` | `Screen.kt:51` | — | ✅ من القائمة الجانبية فقط |
| `add_product` | `Screen.kt:52` | — | ✅ `AddProductBottomSheet.kt:74` |
| `dashboard`→`settings` | `Screen.kt:12` | — | ✅ `AppNavigation.kt:360` |
| `account_settings` | `Screen.kt:43` | — | ✅ `AppNavigation.kt:370` |
| `favorites` | `Screen.kt:46` | — | ✅ القائمة الجانبية فقط |
| `merchants` | `Screen.kt:47` | — | ✅ |
| `orders` | `Screen.kt:57` | — | ✅ |
| `messages` | `Screen.kt:19` | — | ✅ |
| `chat/{conversationId}?otherUserId&otherUserName&otherUserAvatar` | `Screen.kt:20` | 4 وسائط | ✅ |
| `voice_call/{callerName}/{callerInitial}?userId` | `Screen.kt:27` | 3 | ✅ |
| `video_call/{callerName}/{callerInitial}?userId` | `Screen.kt:31` | 3 | ✅ |
| `notifications` | `Screen.kt:18` | — | ✅ القائمة الجانبية فقط |
| `subscription` | `Screen.kt:44` | — | ✅ |
| `ai_chat` | `Screen.kt:45` | — | ✅ القائمة الجانبية فقط |
| `delivery_companies` | `Screen.kt:53` | — | ✅ |
| `email_verification/{email}` | `Screen.kt:35` | `email` | ⚠️ **لا يوجد أي `navigate(Screen.EmailVerification…)` في المشروع** |
| `privacy_policy` | `Screen.kt:42` | — | ✅ |
| `categories_browser` | `Screen.kt:58` | — | ❌ **غير قابلة للوصول** |
| `edit_profile` | `Screen.kt:59` | — | ❌ **غير قابلة للوصول** |
| `splash` | `Screen.kt:3` | — | ⚠️ معرَّف في `Screen` لكنه غير مستخدم؛ الـSplash يُدار بحالة محلية في `AppNavigation.kt:66,75` |

### 2.2 القائمة السفلية — `AppNavigation.kt:757-861`
خمسة بنود: `Home` (`:763`)، `Reels/Explore` (`:781`)، زر `+` (`:800`)، `Stats/Dashboard` (`:825`)، `Profile` (`:843`).
- تظهر فقط عندما `user != null && currentRoute in bottomBarRoutes` (`AppNavigation.kt:116-124`). `bottomBarRoutes` = {home, explore, dashboard, profile} فقط — أي أن `Settings` و`Favorites` و`Messages` بلا شريط سفلي. **سلوك صحيح لكنه غير موحّد عبر الشاشات الكبرى (Subscriptions/Notifications/Orders بلا شريط سفلي بينما Home/Explore/Dashboard/Profile-score-bar؛ هذا قرار مقصود لكنه ينتج شاشات أطول بلا نمط موحّد).** **الخطورة: منخفض.**
- بند `+`中央 (`AppNavigation.kt:800-824`) يحمل `selected = false` دائمًا ولا يحتوي على `label`؛ مقاسه `44.dp` داخل `NavigationBar` (الافتراضي 80dp) — **`contentDescription = "إضافة"` موجود** (`:812`) وهو المعيار الجيد الوحيد في الشريط.
- كل بنود القائمة تستخدم `popUpTo(findStartDestination()){saveState=true} + restoreState=true` — سلوك قياسي وسليم.

### 2.3 القائمة الجانبية (Drawer) — `navigation/components/DrawerContent.kt:36-188`
12 بندًا: Notifications (`:56`)، Messages (`:66`)، المتاجر (`:75`)، AI (`:84`)، المفضلة (`:93`)، الطلبات (`:102`)، شركات التوصيل (`:111`)، إدارة المحتوى (`:120`)، الاشتراك (`:129`)، الإعدادات (`:139`)، الخصوصية (`:148`)، الدعم (`:154`)، خروج (`:171`).
- **حرج:** `gesturesEnabled` مقيّد بـ `drawerRoute == Screen.Home.route` فقط (`AppNavigation.kt:88,91`). من أي شاشة أخرى لا يمكن سحب القائمة ولا فتحها — لا يوجد زر قائمة بديل في تلك الشاشات. المستخدم عالق ما لم يكن في `Home`.
- `localWidth(300.dp)` (`AppNavigation.kt:96`) ثابت — لا يتكيّف مع الأجهزة القابلة للطي.
- كل عناصر القائمة تستخدم `indication = null` (`DrawerContent.kt:174, 203`) → **لا يوجد أي ripple/اهتزاز بصري عند الضغط** على أي بند. **الخطورة: متوسط** —-lqjik عنصر تفاعلي بلا تأكيد بصري.

### 2.4 الروابط العميقة (Deep Links) — `AndroidManifest.xml:77-117`
- فلتر `autoVerify="true"` للنطاق `ghassanstore.ma` بمسارات `/payment`، `/product`، `/reel`، و`api.ghassanstore.ma/payment` (`:77-97`).
- فلتر مخصّص للمخطط `ghassanstore://payment/success` و`/cancel` (`:99-117`).
- **الخلل (حرج):** لا يوجد أي `<nav-graph android:value="@navigation/...">` ولا أي معالجة داخل `MainActivity` لـ `android.intent.action.VIEW` لهذه الروابط —.handler الفعلي الوحيد موجود في `MainActivity.kt:83-89` لكنه مقيّد بـ `callIntentState` (intent المُرسَل عبر `onNewIntent`/onCreate) ويدعم PayPal فقط عبر `handlePayPalDeepLink`. أي أن فتح `https://ghassanstore.ma/product/<id>` من المتصفح/الواتساب **لا يقود إلى داخل التطبيق**؛ إضافةً لذلك الروابط لا تُطابق نمط الـroutes (`product/{productId}` ≠ `/product/...`).
- التنقّل الداخلي بالـpush يعمل عبر `DeepLinkManager.pending` في `AppNavigation.kt:169-189` (Follow/Reel/Product/Chat) وهو سليم.

### 2.5 معالجة زر الرجوع (Back)
- لا يوجد `BackHandler` في أي شاشة (تحققت من الملفينingle). الاعتماد كلي على `navController.popBackStack()` المضمّن في `IconButton` في `TopAppBar`.
- **الخطر (متوسط):** شاشات `VoiceCallScreen`/`VideoCallScreen` تُنهى بـ `popBackStack()` فقط (`AppNavigation.kt:556-557, 580-581`) دون `endCallLocally` — الرجوع بالمفتاح قد يترك مكالمة نشطة في الخلفية. (سلوك `endCallLocally` موجود داخل الشاشة نفسها عند الضغط على زر الإنهاء — لكن زر النظام غير مربوط.)
- لا يوجد معالجة `SystemBackPressed` لإغلاق الأوراق المنبثقة (ModalBottomSheet) — يعتمد السلوك الافتراضي لـMaterial3.
- `BackHandler` مفقود أيضًا في `LoginScreen` — لا يمكن الرجوع من شاشة التسجيل جزئيًا (مقصود).

### 2.6 Guard الجلسة — `AppNavigation.kt:142-165`
- `startDestination` يُحسب بـ `remember(user)` (`:142`) — تغيير المصادقة يُعيد بناء الـgraph.
- `isPublicRoute()` (`:143-150`) — قائمة بيضاء صحيحة.
- ⚠️ **خطأ منطقي (متوسط):** الشرط في `:153` هو `currentRoute != null && !isPublicRoute(currentRoute) && currentRoute != Screen.Login.route` — الشرط الأخير **زائد** لأن `isPublicRoute` أصلًا تعيد `true` لـ Login؛ لا أثر عملي لكنه يكشف عدم مراجعة المنطق.

---

## 3. نظام التصميم

### 3.1 الألوان

**مصدران متناقضان存在于 المشروع:**

| اللون | `res/values/colors.xml` | `ui/theme/Color.kt` | التباين |
|---|---|---|---|
| اللون الثانوي | `#06B6D4` (سماوي) `colors.xml:6` | `Accent = #6366F1` (نيلي) `Color.kt:8` | **حرج — تعارض كامل** |
| سطح داكن | `#0B0F1A` `colors.xml:14` | `DarkSurface = #14141C` `Color.kt:27` | مختلف |
| خلفية داكنة | `#000000` `colors.xml:22` | `DarkBackground = #0A0A0F` `Color.kt:26` | مختلف |
| ذهبي | `#C5A862` `colors.xml:32` | `Gold = #D97706` / `GoldLight = #FBBF24` `Color.kt:23-24` | مختلف |
| نجاح | `#10B981` `colors.xml:35` | `Success = #10B981` `Color.kt:11` | متطابق |
| الخطأ | `#EF4444` `colors.xml:9` | `Error = #EF4444` `Color.kt:15` | متطابق |

- `colors.xml` يُستخدم فعليًا فقط في `themes.xml` (`windowBackground = @color/dark_background`) و`mipmap/ic_launcher.xml` (`ic_launcher_background`). **أي أن ثلثي `colors.xml` (52 سطرًا) غير مستخدم، ونظام ألوان XML لا يقابل نظام Compose Colors.** **الخطورة: متوسط** — فخّ صيانة: أي تعديل على `colors.xml` لن ينعكس على التطبيق، والعكس صحيح.
- **بنية غير موحّدة:** ثلاثة مصادر لونية متداخلة في وقت واحد — `MaterialTheme.colorScheme` (`Theme.kt:14-88`)، و`LocalAppColors`/`AppColors` (`AppColors.kt:4-52`)، وثوابت `Color(0xFF…)` مباشرة في الشاشات (`SettingsScreen.kt:45-60`، `DashboardScreen.kt:59-66`، `MerchantsScreen.kt:41-45`، `MessagesScreen` عبر `LocalAppColors`).
- **النتيجة العملية (حرج):** النظامان يتعارضان في الوضع الفاتح. `MaterialTheme.colorScheme.surfaceVariant` = `#F0F0F5` (`Theme.kt:73`)، بينما `AppColors.surfaceVariant` = `#F0F0F5` (متطابق)، لكن `AppColors.border` في الفاتح = `#6E6E82` (`AppColors.kt:29`) بينما `DarkAppColors.border` = `#8E8EA3` (`AppColors.kt:45`) — أي أن لون الحدود في الوضع الفاتح داكن جدًا ويصنع حدودًا قاسية، وفي الداكن فاتح — **مقلوب**.
- تكرار الدوال: `Theme.kt:117-122` يمرّر `MaterialTheme`، و`AppNavigation.kt:94-95` يمرّر `drawerContainerColor` صراحةً — ثلاث طبقات.

**ألوان hardcoded تُكسر الوضع الفاتح (حرج):**

| الملف:السطر | العنصر | الخلل |
|---|---|---|
| `screens/LoginScreen.kt:265` + `:787,820-821,824-826` | بطاقة الدخول وحقول `AuthTextField` | البطاقة تستخدم `LocalAppColors.surface.copy(alpha=0.95f)` أي **أبيض** في الوضع الفاتح، بينما النصوص والإطارات `Color.White` → **نص أبيض على أبيض** |
| `screens/CategoriesBrowserScreen.kt:74,89,175,276` | عنوان `TopAppBar` + أسماء الفئات/المنتجات | `Color.White` على `containerColor = LocalAppColors.background` (`:94,:98`) → **غير مرئي في الفاتح** |
| `screens/EditProfileScreen.kt:68,76` | عنوان وشريط رجوع `TopAppBar` | `Color.White` على `containerColor = LocalAppColors.background` (`:101`) → **غير مرئي في الفاتح** |
| `screens/EditProfileScreen.kt:285-286` | `focusedTextColor/unfocusedTextColor` | `Color.White` على `surface` أبيض → **غير مرئي في الفاتح** |
| `screens/PrivacyPolicyScreen.kt:48,51` | عنوان وشريط رجوع `TopAppBar` | `Color.White` على `LocalAppColors.background` (`:54,:45`) → **غير مرئي في الفاتح** |
| `screens/HomeScreen.kt:441` | أيقونة «طلباتي» في `HomeAppBar` | `tint = Color.White` على خلفية شفافة → **غير مرئي في الفاتح** (بقية الأيقونات في نفس الصف تستخدم `LocalAppColors.onBackground`) |
| `screens/FavoritesScreen.kt:70` + `:84-89` | ترويسة المفضلة | تدرّج داكن `#1A0A3D` ثابت بينما العنوان `LocalAppColors.onBackground` (أسود في الفاتح) → **أسود على أسود** |
| `screens/BarcodeDetailScreen.kt:80-81,95` | صندوق الباركود | `Color.White` ثابت — مقبول وظيفيًا لكن غير متسق |

### 3.2 الطباعة (Typography) — `theme/Type.kt:9-123`
- **حرج (تصنيف منخفض فعليًا لكن أثره بصري واسع):** `AppFontFamily` (`:9-16`) يربط **أوزانًا الستة كلها (Normal→Black) بالملف نفسه** `R.font.cairo` (ملف `.ttf` واحد في `res/font/cairo.ttf`). النتيجة:Compose يولّد Synthetic Bold لكل نص «عريض» في التطبيق كله — عوارض نصوص غير متناسقة عبر الشاشات.
- `Type.kt:124` يعرّف `val Typography = AppTypography` — **تسمية ش-ion `Typography` تصادم مع `androidx.compose.material3.Typography` المستورَد في نفس الملف (`:2`)**؛ يعمل لأن الأول يحجب الثاني محليًا، لكنه فخ صيانة.
- `displayLarge` بـ `57.sp` (`:18-24`) لا يُستخدم في أي شاشة (كل الشاشات تبدأ من `headlineSmall` وتصفّح لأسفل) — تعريفات ميتة.
- **لا يوجد `dimens.xml`** في `res/values/` — المسافات مُعرَّفة فقط في `components/DesignSystem.kt:3-12` (`AppSpacing`) و`AppRadius` (`:13-20`)، بينما 60% من الشاشات تستخدم أرقامًا حرفية (`16.dp`, `14.dp` …) في مخالفة للنظام. **الخطورة: متوسط.**

### 3.3 الأشكال والمسافات
- `theme/Shape.kt:5-11`: `6/12/16/20/28 dp` — متسقة، ومطابقة لـ`AppRadius` (`DesignSystem.kt:13-19`).
- **ازدواجية:** `MaterialTheme.shapes` (عبر `Theme.kt:120`) لا يُستخدم فعليًا؛ كل مكوّن يمرّر `RoundedCornerShape(...)` صراحةً (`MaterialComponents.kt:30,48,75,136`, `Buttons.kt:36,76,111,138,166`, `Layouts.kt:121`). **الخطورة: منخفض.**
- أرقام حرفية شائعة خارج نظام التصميم: `60.dp` (`ProductDetailsScreen.kt:582`)، `560.dp` (`ProductDetailsScreen.kt:672`)، `290.dp` (`ChatScreen.kt:747`)، `280.dp` (`ChatScreen.kt:959,1043,1108`)، `250.dp` (`ChatScreen.kt:1445`)، `360.dp` (`EmailVerificationScreen.kt:82`)، `420.dp` (`ChatScreen.kt:1531`) — **قِياسات ثابتة لا تتكيّف مع مقاسات الشاشات** (نفسها في `ChatBubble` على هاتف وشاشة عريضة).

### 3.4 Material 3
- `theme/Theme.kt:14-88` يستخدم `darkColorScheme`/`lightColorScheme` بشكل صحيح ويملأ كل الحقول الإضافية (`:37-43` سطحيات، `:44-45` حدود، `:46-50` inverse/surfaceTint).
- `themes.xml:3,17` الوالد هو **`Theme.MaterialComponents.DayNight.NoActionBar` (M2) وليس M3** — لا يوفّر `android:windowLightStatusBar`/تحديثات M3. **متوسط.**
- `themes.xml:4,18`: `windowBackground = @color/dark_background` = `#000000` دائمًا → **وميض أسود عند الإقلاع حتى في الوضع الفاتح**. **متوسط.**
- `dynamicColor` معرَّف كمعامل لكنه غير مُفعَّل أبدًا (`Theme.kt:93`؛ الاستدعاء في `MainActivity.kt:93` لا يمرّره) → لا توحيد مع لون النظام. **منخفض.**

---

## 4. العربية و RTL

### 4.1 البنية
- `AndroidManifest.xml:50` — `android:supportsRtl="true"` ✅.
- `MainActivity.kt:94-95` — `LocalLayoutDirection provides (if (lang.isRtl) Rtl else Ltr)` في **خارج** `MyApplicationTheme`.
- `theme/Theme.kt:107-111` — يفرض RTL لـ`ARABIC` **و**`AMAZIGH`.
- **تعارض (متوسط):** `Localization.kt:4` يعرّف `AMAZIGH("am", …, isRtl = false)` بينما `Theme.kt:107` يفرض عليه RTL. بما أن مزوّد `MainActivity` **داخل** الثيم، فإن قيمة `MainActivity` (LTR) تتغلّب على `Theme.kt` للأمازيغية → تخطيطان مختلفان لنفس اللغة اعتمادًا على موضع القراءة. الدليل: `MainActivity.kt:95` داخل النطاق.
- **لا يوجد `android:localeConfig`** في `AndroidManifest.xml` ولا `values-en/` ولا `values-fr/` ولا `AppCompatDelegate.setApplicationLocales` → **إعدادات لغة التطبيق في نظام Android 13+ لن تعرض اللغات أبدًا**، واللغة تُدار عبر مفتاح داخلي في `AuthViewModel` فقط. **الخطورة: متوسط** — نحتاج `res/xml/locales_config.xml` + `android:localeConfig`.

### 4.2 نظام الترجمة — نصف مُطبَّق فقط

| الشاشة | `Localization.getString` | ملاحظة |
|---|---|---|
| `SettingsScreen.kt` | 46 | ✅ |
| `LoginScreen.kt` | 35 | ✅ |
| `AccountSettingsScreen.kt` | 16 | ✅ |
| `DrawerContent.kt` | 13 | ✅ |
| `PrivacyPolicyScreen.kt` | 8 | ✅ |
| `EmailVerificationScreen.kt` | 7 | ✅ |
| `MessagesScreen.kt` | 7 | ✅ |
| `FavoritesScreen.kt` | 5 | ✅ |
| `AppNavigation.kt` | 4 | ✅ (الشريط السفلي) |
| **21 شاشة أخرى** | **0** | ❌ عربية حرفية |

**الشاشات بلا أي ترجمة (نص عربي مكتوب داخل `Text(...)`):** `HomeScreen`، `ExploreScreen`، `ProfileScreen`، `MerchantProfileScreen`، `MerchantsScreen`، `DashboardScreen`، `ProductDetailsScreen`، `OrdersScreen`، `NotificationsScreen`، `ContentManagementScreen`، `AddProductScreen`، `ReelEditorScreen`، `ReelTrackingScreen`، `ReelViewScreen`، `ChatScreen`، `VoiceCallScreen`، `VideoCallScreen`، `CallIncomingOverlay`، `SubscriptionScreen`، `AiChatScreen`، `QrScannerScreen`، `BarcodeDetailScreen`، `CategoriesBrowserScreen`، `EditProfileScreen`، `DeliveryCompaniesScreen`، `ForgotPasswordFlow`، `OtpBoxes`، `SplashScreen`.
**النتيجة (حرج):** اختيار `English`/`Français`/`ⵜⴰⵎⴰⵣⵉⵖⵜ` يغيّر **القائمة السفلية والقائمة الجانبية والإعدادات وتسجيل الدخول فقط**، بينما 80% من التطبيق يبقى بالعربية. الاختيار بين `AR/AMAZIGH` (عبر `Theme.kt:107`) و`EN/FR` (عبر `MainActivity.kt:94`) يخلق **اختلافًا بصريًا في اتجاه الشاشة نفسها** (تفاصيل أعلاه).
- `app/src/main/res/values/strings.xml` (30 سطرًا) **عربي فقط** بلا توازي مع `values-en`/`values-fr`، بينما `Localization.kt` (882 سطرًا) يملك 4 مجموعات ترجمة كاملة (`:10`, `:227`, `:444`, `:661`) → **نظام ترجمتان متنافسان**. **الخطورة: عالٍ.**
- رسائل خطأ أساسية عربية فقط في `strings.xml:25-29` ومفاتيح ضعيفة فيها: `LoginScreen.kt:424` يستخدم `"login_hint"` (تلميح حقل) كرسالة خطأ، و`:356` يستخدم `"confirm_password"` (عنوان حقل) كرسالة «كلمتا المرور غير متطابقتين» → **رسائل مضلّلة**. **الخطورة: متوسط.**

### 4.3 نصوص إنجليزية داخل واجهة عربية
- `screens/ProfileScreen.kt:637` — `contentDescription = "Like"`.
- `screens/MerchantProfileScreen.kt:576` — `contentDescription = "Like"`.
- `screens/VoiceCallScreen.kt:317` — `contentDescription = "Back"`.
- `screens/AiChatScreen.kt:117` — `"● نشط — Sales Coach"` / `"● وضع التجربة — Sales Coach"`.
- `screens/AiChatScreen.kt:303` — `"مدعوم بـ Groq — أسرع AI في العالم."`.
- `screens/ChatScreen.kt:1210-1215` — `"B" / "KB" / "MB"` (مقبولة، لكن بلا `NumberFormat`).
- **حرج (تسويق غير قابل للتحقق):** `AiChatScreen.kt:303` يدّعي «أسرع AI في العالم»؛ و`SubscriptionScreen.kt:312` يدّعي «تشفير TLS 1.3» و`:265` «فاتورة PayPal رسمية». ادعاءات غير مُثبتة.
- أخطاء إملائية بالعربية: `ChatScreen.kt:1412` «الغاء» (الصحيح: إلغاء)، `:1424` «ارسال» (الصحيح: إرسال).
- أرقام لاتينية داخل نص عربي: `ChatScreen.kt:581` `"تسجيل... ${recorderDuration}s"`، `:1001` `"${msg.durationSeconds}s"`، `EmailVerificationScreen.kt:198` `"${resendTimer}s"` — بينما `OtpBoxes.kt:195` تستخدم «ث». **تعارض في تنسيق الوحدات. متوسط.**

### 4.4 الأيقونات واتجاه RTL
- `Icons.AutoMirrored` مستخدم بشكل صحيح في: `Layouts.kt:9,87`، `Cards.kt:9,142`، `MessagesScreen.kt:14,113`، `ProductDetailsScreen.kt:19-22,125,210,251,266`، `DrawerContent.kt:10-12`，`SettingsScreen.kt:17-18`，`HomeScreen.kt:20,506`，`ExploreScreen.kt:22-24,658,848`، `AiChatScreen.kt:21-24`，`ChatScreen.kt:23-25,328,613,701`。
- **BUT غير مُعكوسة (عالي — كلها مؤشرات اتجاه خاطئة في RTL):**
  - `SettingsScreen.kt:205` (سهم بطاقة التاجر)
  - `SettingsScreen.kt:874` (سهم `SettingsRow`)
  - `SettingsScreen.kt:929` (سهم `SecurityCard`)
  - `CategoriesBrowserScreen.kt:153` (`ChevronRight` للطي)
  - `CategoriesBrowserScreen.kt:288` (سهم `ProductTreeItem`)
  - `DrawerContent.kt:104` (`ReceiptLong` للطلبات)
- **سلوك مكسور عالي:** `HomeScreen.kt:607` يضيف `clickable` على عمود الفئة bernama `"المزيد"` (`:584`) ما يمرّر `onCategoryClick("المزيد")` فقط — **لا يفتح شاشة `CategoriesBrowserScreen` ولا أي شيء آخر**. زر «المزيد» موجود بصريًا لكنه يطابق الفئة المسماة "المزيد" ولا يُنتج أي منتج. (`ProductViewModel.products` لن يحتوي "المزيد".) **دليل absence:** `CategoriesBrowserScreen` غير مرئي في أي `navigate(...)`.

### 4.5 تنسيق الأرقام والتواريخ
- `OrdersScreen.kt:84` — `SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())`. على جهاز بمحلّية عربية قد تُنتج `SimpleDateFormat` أرقامًا هندية-عربية (٠١٢٣) عبر ICU على إصدارات Android الحديثة، فينتج تاريخ غير متسق مع باقي التطبيق.
- `NotificationsScreen.kt:438` — نفس المشكلة مع `"dd/MM"`.
- `AiChatScreen.kt:134` — `SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault())` لاسم ملف.
- `DashboardScreen.kt:200,280,493,514,515` — `String.format("%.1f%%", …)` و`"%.0f %s"` **بلا `Locale`** → Affected by default locale (فاصلة عشرية/أرقام).
- `ExploreScreen.kt:63-67` `formatCount` ينتج «١,٢م» بصيغة عربية، بينما `DashboardScreen.kt:575-579` `formatCount` ينتج «1.2M» لاتينية **في نفس التطبيق** لِـ نفس المفهوم (عدد المشاهدات). **عالي — تضارب تنسيق.**
- `formatNotifTime` (`NotificationsScreen.kt:431-440`) يعيد دائمًا نصًا عربيًا («الآن»، «5 دقيقة»، «2 ساعة») **بغضّ النظر عن `lang`** → الإشعارات لا تُترجم إطلاقًا. **متوسط.**

---

## 5. حالات الاستخدام (Loading / Error / Empty / Offline) لكل شاشة

| الشاشة | تحميل | خطأ | فارغ | Offline | ملاحظات / file:line |
|---|:---:|:---:|:---:|:---:|---|
| `SplashScreen` | ❌ | ✅ `setOnErrorListener` `:45-48` | ❌ | ❌ | لا يوجد زر تخطي؛ الحجبuntil `onCompletion` |
| `LoginScreen` | ✅ `PrimaryButton(isLoading)` `:343,414` | ✅ `LoginErrorText` `:747` | ❌ | ✅ `ConnectivityUtil.isOnline` `:359,431` | أزرار Google/Facebook بلا مؤشر تحميل (`:100,160`) |
| `ForgotPasswordScreen` | ✅ `isLoading/firebaseLoading` `:115` | ✅ toasts `:140,148,163` | ❌ | ✅ `requireOnline` `:166` | — |
| `EmailVerificationScreen` | ✅ `verifying` `:50,167` | ✅ `error` `:183` | ❌ | ❌ | **لا حالة offline**؛ لا زر «تحقق» صريح (إرسال تلقائي `:165`) |
| `HomeScreen` | ✅ `ProductSkeletonList` `:677,703` + skeleton timeout `:652-657` | ❌ | ✅ `EmptyProductsState` `:763` | ✅ `OfflineBanner` `:129-132` | فرع `showOnlyFavorites=true` (`:679-680`) **ميت** — `setShowOnlyFavorites(true)` لا يُستدعى أبدًا |
| `ExploreScreen` | ✅ `ReelSkeletonLoader` `:128,1377` | ❌ | ✅ `ReelsEmptyState` `:132,318` | ✅ `:89-106` | **عند offline تعرض شاشة كاملة بلا زر إعادة تحميل فعّال** (`:99` يضبط `produceState` يدويًا فقط) |
| `ProfileScreen` | ✅ `SkeletonProfileScreen` `:97,649` | ❌ | ✅ `EmptyTabPlaceholder` `:398` | ❌ | لا offline |
| `MerchantProfileScreen` | ✅ `:105-108` | ❌ | ✅ `:374` | ❌ | **`merchant == null` → مؤشّر تحميل لا نهائي بلا مهلة (`:75-80`)** |
| `MerchantsScreen` | ❌ | ❌ | ✅ `:181-205` | ❌ | **وميض** من حالة فارغة إلى قائمة عند التحميل |
| `DashboardScreen` | ✅ `LinearProgressIndicator` `:118-120` | ❌ | ❌ | ✅ `:117` | عند الفشل تظهر «—» بلا أي رسالة (`:198-200`) |
| `SettingsScreen` | ❌ | ❌ | ❌ | ❌ | مسح الكاش يدير `cacheScope.launch` بدون `isClearing` (`:662-681`) → نقرات متكررة |
| `AccountSettingsScreen` | ❌ (نقاط شرطات `:96,104,110`) | ❌ | ❌ | ❌ | بلا skeleton؛ نقرات متكررة على «حذف» بلا `isDeleting` spinner (`:166-180`) |
| `SubscriptionScreen` | ❌ (لا `isLoading` للزر `:363-370`) | ⚠️ snackbar فقط `:182-185` | ❌ | ❌ | ضغط متكرر = دفع متكرر |
| `AiChatScreen` | ✅ `TypingIndicator` `:201-205` | ❌ | ✅ `WelcomeCard` `:193-197` | ❌ | **لا تعرض خطأ الـAI إطلاقًا** |
| `MessagesScreen` | ✅ `MessagesLoadingState` `:216,254` | ❌ | ✅ `:271` | ✅ `:83-86` | فشل الجلب → حالة فارغة كاذبة |
| `ChatScreen` | ✅ `:489` | ✅ snackbar `:103-108` | ✅ `:489-519` | ✅ `:464-467` | أفضل تغطية في المشروع |
| `VoiceCallScreen` / `VideoCallScreen` | ✅ | ✅ `endCallLocally(msg)` | ❌ | ❌ | — |
| `NotificationsScreen` | ❌ (`initialValue = emptyList()` `:45`) | ❌ | ✅ `:148-229` | ❌ | — |
| `FavoritesScreen` | ✅ `FavoritesSkeleton` `:51-55,318` | ❌ | ✅ `:116,140` | ❌ | skeleton 500ms ثابت |
| `OrdersScreen` | ❌ | ❌ | ✅ `:59-66` | ✅ `:58` | **حالة فارغة تظهر قبل التحميل** (هاي) |
| `ContentManagementScreen` | ❌ | ❌ | ❌ (لا empty tab) | ❌ | `LazyColumn` فارغ بدون أي رسالة (`:179-182`) |
| `AddProductScreen` | ✅ `isLoading` `:56,640` | ✅ toasts `:143-161` | ❌ | ⚠️ | — |
| `ReelEditorScreen` | ✅ `:403` | ✅ `:704,712,763` | ❌ | ❌ | — |
| `ReelTrackingScreen` | ✅ | ✅ إعادة محاولة `:255-257` | ❌ | ❌ | — |
| `ReelViewScreen` | ✅ `:73` | ⚠️ `:77-91` بلا زر «إعادة» | ✅ ضمني | ❌ | — |
| `QrScannerScreen` | ✅ | ✅ `galleryError` `:404` | ✅ | ❌ | — |
| `BarcodeDetailScreen` | ❌ | ❌ | ✅ `:43-48` | ❌ | **«المنتج غير موجود» يظهر أثناء التحميل** |
| `PrivacyPolicyScreen` | ✅ `:121-126` | ❌ (لا `onReceivedError`) | ❌ | ❌ | **المؤشّر يدور للأبد عند فشل الشبكة** |
| `DeliveryCompaniesScreen` | ❌ | ❌ | ✅ دائم `:163-203` | ❌ | **فارغ دائمًا** |
| `CategoriesBrowserScreen` | ❌ | ❌ | ✅ `:201-222` | ❌ | غير قابلة للوصول |
| `EditProfileScreen` | ❌ | ❌ | ❌ | ❌ | غير قابلة للوصول |

**الخلاصة:** 4 شاشات فقط من 30 تملك حالة خطأ صريحة (`ChatScreen`، `LoginScreen`، `AddProductScreen`، `ReelEditorScreen`). حالة Offline موجودة في 7 شاشات فقط. **الخطورة: عالٍ.**

---

## 6. تجربة المستخدم

### 6.1 عناصر قابلة للنقر ميتة / وعود كاذبة

| # | العنصر | file:line | الخلل | الخطورة |
|---|---|---|---|---|
| 1 | أيقونة البحث في شريط `ExploreScreen` | `screens/ExploreScreen.kt:198-205` | `Icon` بـ `contentDescription = "بحث"` داخل شريط علوي، **بلا `clickable` إطلاقًا** — إشارة قابلية نقر بلا وظيفة | **حرج** |
| 2 | زر `onOpenQrScanner` | `screens/HomeScreen.kt:61` | المعامل مُعرَّف ومستقبل في `AppNavigation.kt:245-247`، **ولا يُستدعى داخل `HomeScreen` أبدًا** ⇒ `QrScannerScreen` غير قابلة للوصول | **حرج** |
| 3 | `onNavigateToTab` | `screens/HomeScreen.kt:58` | مُعرَّف، **غير مستخدم**؛|:- ومع ذلك خريطة التحويل في `AppNavigation.kt:226-231`ela mapping `2` و`3` كلاهما → `Dashboard` (تكرار منطقي) | **عالٍ** |
| 4 | `onNavigateToChat` | `screens/HomeScreen.kt:57` | مُعرَّف، **غير مستخدم** | **عالٍ** |
| 5 | `onNavigateToContentManagement` + `onNavigateToSubscription` | `screens/DashboardScreen.kt:81-82` | مُعرَّفة ومربوطة في `AppNavigation.kt:324-325`، **غير مستخدمة في الجسم** ⇒ لا سبيل من «الإحصائيات» إلى «إدارة المحتوى» | **عالٍ** |
| 6 | `showEditSheet = true` | `screens/MerchantProfileScreen.kt:94` | لا يوجد أي إسناد لـ`true` ⇒ **ورقة `EditProfileSheet` (`:330-349`) كود ميت**، و`displayBio` (`:190`) **نص ثابت** لا يُقرأ من `prefs` بينما تُقرأ نفس القيمة من `prefs` في تبويب المتجر (`:334`) | **حرج** |
| 7 | `onCancel` في `ProfessionalActiveBanner` | `screens/SubscriptionScreen.kt:270` | المعامل مُعرَّف و**لا يُستدعى** ⇒ لا زر إلغاء في البانر، وحوار الإلغاء (`:190-205`) غير قابل للوصول رغم وجوده | **عالٍ** |
| 8 | `Surface(onClick = {})` في بانر `HomeScreen` | `screens/HomeScreen.kt:354-367` | CTA «اكتشف الآن» / «تسوق الآن» / «تصفح المجموعة» / «اكتشف العروض» — **أربع عبارات-call-to-action لا تفعل شيئًا** | **عالٍ** |
| 9 | `NotificationCard` | `screens/NotificationsScreen.kt:313-396` | البطاقة **غير قابلة للنقر** — لا يمكن الانتقال إلى المنتج/الريل/المحادثة المرتبطة من الإشعار، مع وجود `DeepLinkManager.Target` جاهز في `AppNavigation.kt:174-186` | **عالٍ** |
| 10 | «إعجاب» / «رد» تحت كل تعليق | `screens/ExploreScreen.kt:1128-1139` | نصوص تبدو أزرارًا، **بلا `clickable`**،�</برمز متطابق مع تعليق حقيقي | **متوسط** |
| 11 | `Desc` في `LegalTab` | `screens/PrivacyPolicyScreen.kt:136,139,155-157` | المعامل **مُعرَّف وغير مُستخدم**؛ additionally `label` و`desc`Filtered لنفس `privacy_policy` (`:65-66`) ⇒ تبويب-policy يُعرض عنوانه مرتين | **متوسط** |
| 12 | `onLoginClick` في `SplashScreen` | `screens/SplashScreen.kt:28` | مُعرَّف (ومربوط في `AppNavigation.kt:80-82`) وغير مستخدم ⇒ لا «تخطٍّ» للـsplash | **متوسط** |
| 13 | `isSearchFocused` | `screens/DeliveryCompaniesScreen.kt:43` | يُقرأ في `:131` ولا يُضبط إلى `true` أبدًا (فقط `false` عند `:149`) ⇒ قائمة الاقتراحات محDead | **متوسط** |
| 14 | `averageRating` / `phoneInfo` | `screens/MerchantProfileScreen.kt:100-104` | تُحسبان في كل إعادة تركيب و**لا تُعرضان في أي مكان** | **متوسط** |
| 15 | `gridPaint` | `screens/DashboardScreen.kt:385` | `Paint` يُنشأ داخل `Canvas` ثم **لا يُستخدم** (يُعاد كل إطار) | **متوسط** |
| 16 | `bellRotation` | `screens/NotificationsScreen.kt:160-168` | `animateFloat` محسوب، **لا يطبَّق على أي `Modifier`** | **متوسط** |
| 17 | `location` | `screens/EditProfileScreen.kt:52` | حالة نصوص `"الدار البيضاء، المغرب"` **غير مستخدمة** | **منخفض** |
| 18 | `expectQrResult` / `"qr_pending"` | `navigation/AppNavigation.kt:648,664-667` | **لا يُكتب `qr_pending` في أي مكان** ⇒ مسار الإرجاع عبر `savedStateHandle` كود ميت | **متوسط** |

### 6.2 بيانات مضلّلة / غير متسقة

| # |	file:line | الخلل | الخطورة |
|---|---|---|---|
| 1 | `screens/SubscriptionScreen.kt:149` | «توفير 182 درهم — 31% خصم»: 49×12=588، 588−499=**89** درهم فقط (15% وليس 31%) | **حرج** |
| 2 | `screens/SubscriptionScreen.kt:155` | «توفير 15.2 درهم/شهر»: 49 − 499/12 = **7.4** | **حرج** |
| 3 | `screens/SubscriptionScreen.kt:353` | `if (planPrice == "49") "شهرية" else "سنوية"` — منطق على نصّ بدل `planId` | **متوسط** |
| 4 | `screens/MerchantsScreen.kt:70` | تبويب «الجدد» = `list.reversed()` — **عكس ترتيب الوارد، ليس الأحدث** | **عالٍ** |
| 5 | `screens/MerchantProfileScreen.kt:159` | `ProfileStat("0", "أتابع")` — **عدد المتابَعين مُثبَّت على صفر** | **عالٍ** |
| 6 | `screens/ProductDetailsScreen.kt:576` | «بائع معتمد» لكل بائع مهما كانت حالة التحقق | **متوسط** |
| 7 | `screens/ProductDetailsScreen.kt:563` | `AsyncImage(model = product.logoUri.ifBlank { "default" })` — **نص حرفي يُمرَّر لـ Coil كـ URL** ⇒ لا صورة ولا بديل | **متوسط** |
| 8 | `screens/CategoriesBrowserScreen.kt:115` | `merchantPhone.ifEmpty { "2127857264" }` — **رقم هاتف مُشوَّه (10 أرقام)** ⇒ رابط واتساب معطوب لكل منتج بلا هاتف | **عالٍ** |
| 9 | `screens/SettingsScreen.kt:87-88` | احتياطي `"Ghassanstore"` / `"merchant@ghassanstore.ma"` يظهر كبيانات حقيقية عند `user == null` | **متوسط** |
| 10 | `screens/ProfileScreen.kt:310` مقابل `:341` | قيمة الدفع الافتراضية **مختلفة** بين العرض (`".../ تحويل بنكي"`) والتحرير (`".../ تحويل بنكي آمن"`) ⇒ الكتابة فوق تفتح غير متطابق | **متوسط** |
| 11 | `screens/MessagesScreen.kt:320-323` | شارة «قريباً» تُعرض في حالة المحادثات الفارغة رغم أن الميزة تعمل وتُستهلك فعليًا | **عالٍ** |
| 12 | `screens/BarcodeDetailScreen.kt:134` | «✓ تم المسح بنجاح» — **ادعاء بنتيجة لم يحدث**؛ المستخدم فتح الشاشة فقط | **متوسط** |
| 13 | `screens/ProductDetailsScreen.kt:175` | زر الطلب نصّه **«طلب +»** (غامض، يبدو خطأ مطبعي عن «اطلب الآن») | **عالٍ** |
| 14 | `screens/EditProfileScreen.kt:86,239` | Toast «تم تحديث الملف الشخصي!» يظهر **فورًا وبلا شرط نجاح**، ثم `onBack()` | **عالٍ** |
| 15 | `screens/OrdersScreen.kt:144-149` | زر «حذف» **بلا تأكيد** — فقدان بيانات فوري | **عالٍ** |
| 16 | `screens/ExploreScreen.kt:696` | `@${reel.merchantName.lowercase().replace(" ", "")}` — حذف المسافات من أسماء عربية يُنتج أسماء ملتصقة مشوّهة | **متوسط** |
| 17 | `screens/DeliveryCompaniesScreen.kt:44` | `allCompanies = listOf<String>()` — **مصدر بيانات فارغ حرفيًا**؛ حقل البحث يبحث في قائمة فارغة | **حرج** |
| 18 | `res/values/strings.xml:7-10` | روابط الخصوصية/الشروط/الحذف/الأمان = **مواقع Netlify مؤقتة عشوائية** تظهر داخل التطبيق كسياسة قانونية | **حرج** |
| 19 | `screens/FavoritesScreen.kt:244-257` | `SavedReelCard` يعرض **مربعًا أسود ثابتًا** بدل `reel.thumbnailUri` ⇒ لا يمكن تمييز الريلز المحفوظة | **متوسط** |
| 20 | `screens/AiChatScreen.kt:313` | «ردود فورية بالعربية الدارجة» — نص تسويقي بالدارجة يتعارض مع قاعدة المشروع (العربية الفصحى) | **منخفض** |

### 6.3 إمكانية الوصول (Accessibility)

| # |	file:line | الخلل | الخطورة |
|---|---|---|---|
| 1 | `screens/MessagesScreen.kt:154-158` | زر «محادثة جديدة» بـ `contentDescription = null` | **عالٍ** |
| 2 | `screens/ExploreScreen.kt:847-868` | زر «مشاركة» نصّه ثابت `"مشاركة"` (لا رقم) — لاiun喜欢، لكن `contentDescription = label` (`:913`) يعيد النص نفسه بدل وصف الإجراء | **متوسط** |
| 3 | كل الشاشات | **لا يوجد أي `Modifier.semantics { }` أو `clearAndSetSemantics`** خارج `CallIncomingOverlay.kt:236-239` و`EmailVerificationScreen.kt:104-107` — لا أدوار Buttons/CheBox معلنة | **متوسط** |
| 4 | `screens/ProfileScreen.kt:637`، `MerchantProfileScreen.kt:576`، `VoiceCallScreen.kt:317` | `contentDescription` بالإنجليزية داخل واجهة عربية | **متوسط** |
| 5 | ~120 موضعًا | `contentDescription = null` على أيقونات **تفاعلية أو دالّة على معنى** (مثل `NotificationsScreen.kt:188,363,419` كلها `"أيقونة"` — نص غير مفيد لقارئ الشاشة) | **متوسط** |
| 6 | `screens/SettingsScreen.kt:660-662`، `states/States.kt` | لا احترام لإعداد «تقليل الحركة» (Android `Settings.Global.ANIMATOR_DURATION_SCALE`) — كل الحركات `tween` ثابتة | **متوسط** |
| 7 | `screens/ProductDetailsScreen.kt:227-236` | صور `HorizontalPager` بـ `contentDescription = "صورة المنتج"` موحّد — لا وصف مميّز | **منخفض** |
| 8 | `screens/ContentManagementScreen.kt:218-219` | أيقوتا «تعديل» و«حذف» بمقاس `32.dp` (`IconButton`) — **تحت الحد الأدنى 48×48dp** | **متوسط** |

### 6.4 منطق غير متسق
- `screens/HomeScreen.kt:100` — قيمة الفئة الافتراضية `"الكل"` **نص عربي حرفي** يُقارن بـ`product.category` (`:108`) بينما الفئات الفعلية في `AddProductScreen.kt:290` تشمل 15 فئة — أي أن النقر على «سيارات» يصفّي بنص عربي寫 في الحقل، وهو هشّ عند تغيّر تسمية الفئة.
- `screens/HomeScreen.kt:104,108` — `"الكل"` تُعامل كقيمة فئة؛ أي منتج باسم فئة «الكل» سيظهر دائمًا.
- `screens/ProductDetailsScreen.kt:97-102` + `:224` — `images` قد تكون **قائمة فارغة** ⇒ `rememberPagerState(pageCount = { images.size })` =0 ⇒ `HorizontalPager` بـ pageCount = 0 (خطر `IllegalStateException` عند التمرير في بعض إصدارات Foundation). **لا حارس (guard).** **الخطورة: عالٍ.**
- `screens/ExploreScreen.kt:99` — `isOnline.value = …` من داخل مركّب الـUI لكتابة حالة `produceState` — تعديل يدوي لحالة مُدارة، هشّ ويتجاوز منطق الـcallback.
- `navigation/AppNavigation.kt:142` — `remember(user) { … }` يحسب `startDestination`؛ عند تبديل الحساب قد لا يُعاد بناء الـgraph بشكل نظيف.
- ازدواجية في كل نداءات التنقل: ثلاث نسخ من منطق «إن كان المتجر أنا → `Profile` وإلا → `MerchantProfile`» (`AppNavigation.kt:303-313`, `390-400`, `448-458`, `613-622`) — تكرار عرضة للتباعد.

---

## 7. مشاكل الأداء في الواجهة

| # |	file:line | الخلل | الأثر | الخطورة |
|---|---|---|---|---|
| 1 | `screens/ExploreScreen.kt:536-548` | حلقة `while(true)` تسأل `exoPlayer.currentPosition` كل **250ms** وتكتب `mutableFloatStateOf` ⇒ إعادة رسم للـprogress bar|style كامل | بطارية + معالج في شاشة الريلز | **عالٍ** |
| 2 | `screens/ExploreScreen.kt:1319-1375` | `AudioEqualizerSimulator` يشغّل **4 انتقالات لا نهائية** حتى عندما `isPlaying == false` (القيم ثابتة `:1364`) |_cpu永久_ أثناء التصفّح | **عالٍ** |
| 3 | `screens/ExploreScreen.kt:536-548` + `:1320` |ReelFullScreenItem يُركّب لكل صفحة في `VerticalPager` مع `beyondViewportPageCount = 0` (`:151`) — جيد — لكن `InstagramCommentsSheet` يُركّب كـsheet عام فوق الشاشة (`:307-314`) | | متوسط |
| 4 | `screens/MerchantsScreen.kt:175-176` | `allProducts.count { it.merchantId == merchant.id }` و`allReels.count {…}` **داخل** عنصر `LazyColumn` ⇒ O(n×m) في كل إعادة تركيب | تجميد عند وجود مئات المنتجات | **عالٍ** |
| 5 | `screens/CategoriesBrowserScreen.kt:193-199` | `category.products.forEach { … }` داخل `item` واحد من `LazyColumn` ⇒ **تركيب كل منتجات الفئة دفعة واحدة بلا مفاتيح** | انتفاخ الذاكرة والفقدان | **عالٍ** |
| 6 | `screens/NotificationsScreen.kt:231-236` | `older = filteredNotifications.filter { it !in today }` ⇒ **O(n²)** بمقارنة `data class` كاملة | بطء مع مئات الإشعارات | **متوسط** |
| 7 | `screens/HomeScreen.kt:255-263` | `while(true){ delay(4000); pagerState.animateScrollToPage(…) }` — **لا يتوقف عند لمس المستخدم**، وبلا احترام لإعداد «تقليل الحركة» | إزعاج + بطارية | **عالٍ** |
| 8 | `screens/DashboardScreen.kt:292-293` | `while(true)` نبض مستمر **دائمًا** حتى عند انقطاع WebSocket (`isConnected == false`) | بطارية | **متوسط** |
| 9 | `screens/CallIncomingOverlay.kt:82-100` | **3 انتقالات لا نهائية** مُعرَّفة في أعلى الـcomposable ⇒ تعمل **طوال عمر التطبيق** حتى عندما `show == false` |Significant استنزاف دائم | **عالٍ** |
| 10 | `screens/VoiceCallScreen.kt:224-257` و`VideoCallScreen.kt:246` | 4–7 انتقالات لا نهائية دائمة (نبض + 3 موجات +3 شفافات) تعمل حتى خارج حالة الرنين |Significant | **متوسط** |
| 11 | `screens/AiChatScreen.kt:255-264` | نبض لا نهائي في `LockedAiScreen` | | منخفض |
| 12 | `screens/EmailVerificationScreen.kt:65-89` | توهّج خلفي بـ `.blur(64.dp)` على عنصر360dp + `infiniteRepeatable(6000ms)` | gpu/cpu | **متوسط** |
| 13 | `screens/DashboardScreen.kt:382-414` | إنشاء `android.graphics.Paint()` داخل حلقة الرسم في **كل إطار** (`:386`, `:459-464`) + تمرير `centerTextColor` كـ`Int` | تخصيص ذاكرة في حلقة الرسم | **متوسط** |
| 14 | `screens/DashboardScreen.kt:458-465` | `drawContext.canvas.apply { … drawContext.canvas.nativeCanvas.drawText(…) }` — استدعاء متداخل لنفس الـcanvas | عمل بلا فائدة | **متوسط** |
| 15 | `screens/ProfileScreen.kt:84-95` و`MerchantProfileScreen.kt:96` | قراءة `SharedPreferences` (قرص) **خلال التركيب** خارج `remember`正确的 ⇒ I/O متزامن على الخيط الرئيسي في كل تركيب | **عالٍ** || 16 | `screens/ProductDetailsScreen.kt:367-371` و`:419-423` | توليد **مستقبلَي QR** (300px و600px) عند فتح الشاشة، حتى لو لم تُفتح الورقة | cpu/ذاكرة | **متوسط** |
| 17 | `screens/ProductDetailsScreen.kt:442` | `AsyncImage(model = images.firstOrNull())` **بلا `ImageRequest` ولا `size()`** ⇒ يفكّ ترميز الصورة بالحجم الأصلي داخل الورقة المنبثقة |Significant ذاكرة | **متوسط** |
| 18 | `screens/FavoritesScreen.kt:184-191`، `OrdersScreen.kt:106-114`، `MessagesScreen.kt:384-389` | `AsyncImage` **بلا `ImageRequest.size()`** ⇒ تحميل بالحجم الطبيعي | ذاكرة / زمن تحميل | **متوسط** |
| 19 | `screens/ContentManagementScreen.kt:333,410`، `screens/FavoritesScreen.kt:324`، `screens/NotificationsScreen.kt:125`، `screens/AddProductScreen.kt:254` | `items(n)` / `itemsIndexed(list)` **بلا `key`** ⇒ فقدان الحالة وإعادة تركيب كاملة عند التغيّر | أداء + restarting الحركات | **متوسط** |
| 20 | `screens/AiChatScreen.kt:198` | `itemsIndexed(messages)` بلا `key` (النوع `Pair<String,String>` بلا مُعرِّف) | | متوسط |
| 21 | **حجم الملفات:** `ChatScreen.kt` = 1548 سطرًا، `ExploreScreen.kt` = 1443، `ReelEditorScreen.kt` = 1257، `SettingsScreen.kt` = 959، `HomeScreen.kt` = 954، `LoginScreen.kt` = 830، `ProductDetailsScreen.kt` = 807، `AppNavigation.kt` = 875 | ملفات `fun @Composable` واحدة تفوق 700 سطرًا ⇒ إعادة تركيب واسعة + سجلّ تعديل متضارب | **عالٍ** |
| 22 | `screens/ProductDetailsScreen.kt:672` | `.height(560.dp)` داخل `Dialog` ⇒ تجاوز في الشاشات الصغيرة/الأفقية | قطع المحتوى | **متوسط** |
| 23 | `screens/ChatScreen.kt:943-950` | حلقة `while(isActive && isPlaying)` تستعلم `currentPosition` كل **100ms** لكل رسالة صوتية |Significant في_O(n) إذا تعدّدت | **متوسط** |
| 24 | `screens/NotificationsScreen.kt:336-339` | `AnimatedVisibility(visible = true)` **حول كل بطاقة** داخل `LazyColumn` ⇒ طبقة composition إضافية غير ضرورية | | منخفض |
| 25 | `screens/MerchantProfileScreen.kt:545` | `hiltViewModel()` **داخل** عنصر الشبكة `ReelProfileThumbnail` ⇒ بحث في السجل لكل عنصر | | منخفض |

**ملاحظة إيجابية:** الاستخدام واسع لمفاتيح `key` في `HomeScreen:691`، `FavoritesScreen:127,151`، `ProfileScreen:258,277`، `MerchantProfileScreen:272,291`، `OrdersScreen:73`، `ChatScreen:528`، `MessagesScreen:234`، `ExploreScreen:1047`، `ContentManagementScreen:179,227`، `MerchantsScreen:171`، `NotificationsScreen:258,290`، `DashboardScreen:533,586`.

---

## 8. أهم ١٠ تحسينات UI/UX مرتّبة حسب الأولوية

### 1) إصلاح انهيار الوضع الفاتح (Light Mode) — `[حرج]`
المستخدم الذي يفعّل «الوضع الفاتح» من `SettingsScreen.kt:243-252`Jen会遇到 **نصوصًا بيضاء على خلفيات بيضاء في 6 شاشات**:
- `screens/LoginScreen.kt:265` (بطاقة) مقابل `:787, 820-826, 824` (نص أبيض).
- `screens/CategoriesBrowserScreen.kt:74, 89, 175, 276` مقابل `:94, :98`.
- `screens/EditProfileScreen.kt:68, 76, 285-286` مقابل `:101`.
- `screens/PrivacyPolicyScreen.kt:48, 51` مقابل `:45, :54`.
- `screens/FavoritesScreen.kt:70` (تدرّج داكن ثابت) مقابل `:84-89` (نص إ dynamical).
- `screens/HomeScreen.kt:441` (`tint = Color.White` لأيقونة الطلبات).
**الإجراء:** إنشاء `LocalAppColors` لكل حالة (فاتح/داكن) واستبدال كل `Color.White`/`Color.Black` داخل `@Composable` يعتمد `LocalAppColors` بـ`LocalAppColors.current.onBackground/onSurface`، وحصر الألوان الثابتة في شاشات الفيديو/المكالمات فقط. **يُنصح بإضافة اختبار Roborazzi للوضعين.**

### 2) توحيد نظام الألوان وإزالة `colors.xml` المتعارض — `[حرج]`
`res/values/colors.xml:6` (`#06B6D4`) مقابل `ui/theme/Color.kt:8` (`#6366F1`)، و`:14` مقابل `:27`، و`:22` مقابل `:26`، و`:32-33` مقابل `:23-24`.
**الإجراء:** اختيار مصدر واحد (يُنصح `AppColors` لأنه مُستهلك فعليًا)، حذف الألوان غير المستهلكة من `colors.xml`، وتصحيح `AppColors.border`: `LightAppColors.border = #6E6E82` (`AppColors.kt:29`) و`DarkAppColors.borderBright = #6A6A80` (`AppColors.kt:46`) — القيم متبادلة/مقلوبة.

### 3) إحياء المسارات والـCTAs الميتة — `[حرج]`
- `screens/HomeScreen.kt:58,61` (`onNavigateToTab`, `onOpenQrScanner`) غير مستخدمين ⇒ `QrScannerScreen` معطّلة تمامًا؛ اجعل `CategoryRow` «المزيد» (`HomeScreen.kt:584`, `:607`) ينتقل إلى `Screen.CategoriesBrowser` — وهذا أيضًا **يحيي مسارًا غير قابل للوصول** (`navigation/AppNavigation.kt:698`).
- `screens/DashboardScreen.kt:81-82` غير مستخدمين ⇒ لا انتقال إلى إدارة المحتوى.
- `screens/ExploreScreen.kt:198-205` أيقونة بحث بلا `clickable`.
- `screens/HomeScreen.kt:354-367` أربع CTA في البانرات بلا `onClick`.
- `screens/MerchantProfileScreen.kt:94` (ورقة تحرير ميتة) و`screens/SubscriptionScreen.kt:270` (`onCancel` ميت).
- `screens/NotificationsScreen.kt:313` بطاقة الإشعار غير قابلة للنقر رغم جاهزية `DeepLinkManager.Target` (`navigation/AppNavigation.kt:174-186`).
- `navigation/AppNavigation.kt:698, 703`: امسح أو اربط `CategoriesBrowserScreen` و`EditProfileScreen` (كلاهما غير قابل للوصول حاليًا).
- `navigation/AppNavigation.kt:648, 664-667`: احذف مسار `qr_pending` الميت أو اكتب له.

### 4) استبدال البيانات المضلّلة والمحتوى الوهمي — `[حرج]`
- `screens/SubscriptionScreen.kt:149, 155`: أرقام الخصم **خاطئة حسابيًا** (182→89 درهم، 31%→15%، 15.2→7.4).
- `screens/MerchantsScreen.kt:70`: «الجدد» = `reversed()` ⇒ استبدلها بـ`sortedByDescending { it.createdAt }` إن كان الحقل متاحًا، أو احذف التبويب.
- `screens/MerchantProfileScreen.kt:159`: «أتابع 0» مثبَّت ⇒ اجعله `0` فقط عند غياب البيانات مع وسم «—».
- `res/values/strings.xml:7-10`: روابط Netlify المؤقتة يجب استبدالها بنصوص قانونية محلية أو روابط إنتاج فعلية.
- `screens/DeliveryCompaniesScreen.kt:44`: `listOf<String>()` فارغة ⇒ أزل الحقل والبحث أو اربطه بمصدر حقيقي.
- `screens/ProductDetailsScreen.kt:175` («طلب +») و`:576` («بائع معتمد») و`:563` (`ifBlank{"default"}`).
- `screens/OrdersScreen.kt:144`: أضف `AlertDialog` تأكيد قبل الحذف.
- `screens/MessagesScreen.kt:320-323`: احذف شارة «قريباً» من حالة فارغة عاملة.
- `screens/BarcodeDetailScreen.kt:134`: احذف ادعاء «تم المسح بنجاح».
- `screens/CategoriesBrowserScreen.kt:115`: صحّح الرقم الاحتياطي إلى `212785726415` أو اجعله `null` مع تعطيل الرابط.

### 5) استكمال التغطية لحالات الخطأ والتحميل و`Offline` — `[عالٍ]`
- `screens/OrdersScreen.kt:59` و`screens/BarcodeDetailScreen.kt:43`: أضف `isLoading` حتى لا تومض الحالة الفارغة قبل التحميل.
- `screens/PrivacyPolicyScreen.kt:100-126`: أضف `onReceivedError` + زر «إعادة المحاولة»، واستبدل `visible = true` بـ`visible = false` لتفادي وميض المؤشّر؛ وأضف `webView.destroy()` في `DisposableEffect`.
- `screens/MerchantProfileScreen.kt:75-80`: أضف مهلة + زر إعادة + حالة خطأ بدل مؤشّر لا نهائي.
- `screens/ReelViewScreen.kt:77-91`: أضف زر «إعادة المحاولة».
- `screens/AiChatScreen.kt:101-108`: اعرض `aiViewModel` أخطاء (انقل النمط من `ChatScreen.kt:103-108`).
- `screens/MerchantsScreen.kt` / `NotificationsScreen.kt:45` / `ContentManagementScreen.kt`: أضف `ShimmerPlaceholder` وحالة خطأ موحّدة (استخدم `ErrorState` الموجود في `components/States.kt:224` وهو **ميت حاليًا** — أو احذفه).
- **عمّم `OfflineBanner` (`components/OfflineBanner.kt:17`) المموجود في** `HomeScreen:129`, `MessagesScreen:83`, `OrdersScreen:58`, `DashboardScreen:117`, `ChatScreen:464` على `FavoritesScreen`, `NotificationsScreen`, `ProfileScreen`, `MerchantsScreen`, `SubscriptionScreen`.

### 6) توحيد الترجمة على كل الشاشات — `[عالٍ]`
21 شاشة بلا أي استخدام لـ`Localization.getString`. الأولوية: `HomeScreen`, `ExploreScreen`, `ProductDetailsScreen`, `ChatScreen`, `OrdersScreen`, `MerchantsScreen`, `SubscriptionScreen`, `AiChatScreen`, `NotificationsScreen`, `ProfileScreen`, `MerchantProfileScreen`, `DashboardScreen`.
- احذف `theme/AppStrings.kt` (268 سطرًا) لأنه **غير مستهلك** ويتنافس مع `Localization.kt`.
- أضف `res/xml/locales_config.xml` + `android:localeConfig` في `AndroidManifest.xml` لدعم لغة التطبيق في النظام.
- أزل `res/values/strings.xml` العربية أو اجعلها توازي `Localization.kt` (لا携 نظامان).
- وحّد اتجاه التخطيط: اختر واحدًا بين `MainActivity.kt:94` و`theme/Theme.kt:107` (تعارض على الأمازيغية).

### 7) إصلاح تنسيق الوقت والأرقام والعملة — `[عالٍ]`
- `screens/ChatScreen.kt:766, 845, 1011, 1070, 1140`: `msg.createdAt.takeLast(5)` — استبدله بمحلّل `Instant`/`DateTimeFormatter` (السلسلة من الخادم: `data/websocket/ChatWebSocketClient.kt:52, 403`).
- `screens/DashboardScreen.kt:575-579` (`"%.1fM"` / `"%.1fk"`) مقابل `screens/ExploreScreen.kt:63-67` (`"م"` / `"ك"`) — **دالة واحدة مشتركة**.
- `screens/OrdersScreen.kt:84`، `screens/NotificationsScreen.kt:438`، `screens/AiChatScreen.kt:134`: مرّر `Locale` صريحًا أو استخدم `java.time.format.DateTimeFormatter` مع `Locale("ar","MA")`.
- `screens/DashboardScreen.kt:200, 280, 493, 514-515`: أضف `Locale.getDefault()` صريحًا أو `Locale.US` للأرقام.
- توحيد العملة: `screens/HomeScreen.kt:913` يطبّع `MAD → د.م.`، بينما `screens/ExploreScreen.kt:777`، `screens/ProductDetailsScreen.kt:284`، `screens/OrdersScreen.kt:124`، `screens/FavoritesScreen.kt:202`، `screens/ContentManagementScreen.kt:214` تعرض `MAD` خامًا. أنشئ `formatPrice(price, currency)` واحدة.

### 8) ضبط الأداء: إيقاف الحركات الدائمة وتقليل الحسابات داخل القوائم — `[عالٍ]`
- `navigation/.../CallIncomingOverlay.kt:82-100`: انقل `rememberInfiniteTransition` **داخل** فرع `if (show)` (أو استخدم `Modifier.graphicsLayer` ثابتًا) — تُنفَّذ 3 انتقالات لا نهائية طوال عمر التطبيق.
- `screens/ExploreScreen.kt:1320`: لا تشغّل `AudioEqualizerSimulator` إلا عند `isPlaying == true`؛ واستبدل حلقة `currentPosition` (`:536-548`) بـ`LaunchedEffect` يعتمد على `Player.Listener`/دورة 500ms بدل 250ms.
- `screens/HomeScreen.kt:255-263`: أوقف تمرير البانرات عند `pagerState.isScrollInProgress` واحترم `Settings.Global.ANIMATOR_DURATION_SCALE`.
- `screens/MerchantsScreen.kt:175-176`: ارفع `productsCount`/`reelsCount` إلى `remember { … }` مُحسب مرّة لكل التاجر.
- `screens/CategoriesBrowserScreen.kt:193-199`: استبدل `forEach` بـ`LazyColumn` متداخل أو `items(key = …)`.
- `screens/NotificationsScreen.kt:236`: استبدل `it !in today` بـ`partition { }` أو استخدم `Set` من المُعرِّفات.
- `screens/ProfileScreen.kt:84-95` / `MerchantProfileScreen.kt:96, 318-320`: انقل قراءة `SharedPreferences` من جسم التركيب إلى `LaunchedEffect` + `produceState`.
- أضف `key` في: `screens/FavoritesScreen.kt:324`, `screens/NotificationsScreen.kt:125`, `screens/ContentManagementScreen.kt:333, 410`, `screens/AddProductScreen.kt:254`.
- أضف `ImageRequest.size(...)` في: `screens/FavoritesScreen.kt:184`, `screens/OrdersScreen.kt:106`, `screens/MessagesScreen.kt:384`, `screens/ProductDetailsScreen.kt:442`.

### 9) إصلاح RTL والأيقونات غير المعكوسة — `[عالٍ]`
- `screens/SettingsScreen.kt:205, 874, 929` و`screens/CategoriesBrowserScreen.kt:153, 288` ⇒ استخدم `Icons.AutoMirrored.Filled.KeyboardArrowLeft`.
- `navigation/components/DrawerContent.kt:104` ⇒ `Icons.AutoMirrored.Filled.ReceiptLong`.
- `screens/ContentManagementScreen.kt:218-219`: ارفع `IconButton` من `32.dp` إلى `48.dp` (حدWCAG/Material).
- أضف `contentDescription` على: `screens/MessagesScreen.kt:154-158`، واستبدل `"أيقونة"` في `screens/NotificationsScreen.kt:188, 363, 419` بأوصاف فعلية، وصحّح `screens/ProfileScreen.kt:637` و`MerchantProfileScreen.kt:576` و`VoiceCallScreen.kt:317` إلى العربية.
- صحّح orthography: `screens/ChatScreen.kt:1412` («الغاء»←«إلغاء»)، `:1424` («ارسال»←«إرسال»).
- أضف `android:localeConfig` + الظهور في إعدادات النظام (انظر البند 6).
- `navigation/AppNavigation.kt:88, 91`: allowsay `drawerEnabled` خارج `Home` — إما فعّل الزر في الشاشات الأخرى أو أظهر `NavigationDrawer` بعمود 300–360dp ثابت.

### 10) إزالة كود الواجهة الميت وتوحيد المكوّنات — `[متوسط]`
- احذف ~30 مكوّنًا غير مستهلَك (القائمة الكاملة في §1) — نحو 1,150 سطرًا.
- ازدواجيات مُؤكَّدة:
  - `components/Layouts.kt:110` و`components/MaterialComponents.kt:229` — دالتان `GsBottomSheet` في نفس الحزمة؛ الثانية فيها `onDismissRequest = {}` (`:238`) أي **ورقة لا يمكن إغلاقها** إن استُخدمت.
  - `components/Layouts.kt:36` (`SectionHeader`) مقابل `screens/SettingsScreen.kt:769` (نسخة خاصة بنفس الاسم).
  - `screens/ProfileScreen.kt:358` (`ProfileStatBig`) مقابل `screens/MerchantProfileScreen.kt:352` (`ProfileStat`).
  - `screens/ProfileScreen.kt:443` و`screens/MerchantProfileScreen.kt:397` — نسختان متطابقتان من `EditProfileSheet`.
  - `navigation/AppNavigation.kt:863` و`navigation/components/DrawerContent.kt:217` — نسختان من `launchWhatsAppSupport`.
- `screens/VoiceCallScreen.kt:338` يستعمل `GradientBrandExtended` المُعلَّم `@Deprecated` (`theme/Color.kt:44`).
- `theme/Type.kt:124` (`val Typography`) يَحجب `androidx.compose.material3.Typography` المستورد في نفس الملف.
- `theme/Type.kt:9-16`: اربط أوزان الستة بملفات `cairo` مختلفة (Regular/Medium/SemiBold/Bold/ExtraBold/Black) بدل ملف واحد — وإلا فكل «عريض» في التطبيق Synthetic.
- `theme/Type.kt:18-59`: `displayLarge/displayMedium/displaySmall/headlineLarge` غير مستخدمة في أي شاشة.
- **اختبارات:** `app/src/test/screenshots/greeting.png` نتج عن `app/src/test/java/com/example/GreetingScreenshotTest.kt:20-25` الذي يلتقط نصًّا واحدًا (`"Ghassanstore Home Preview"`) ولا يلتقط أي شاشة حقيقية، ولا يوجد `androidTest` أصلًا. أضف اختبارات Roborazzi لكل شاشة في الوضعين الفاتح/الداكن قبل أي إصلاح جماعي.

---

### ملاحظات ختامية على التغطية

- **مجلد `app/src/test/screenshots/` يحتوي ملفًا واحدًا** (`greeting.png`) ناتجًا عن اختبار ترحيب لا يمسّ أي شاشة فعلية — لا توجد تغطية بصرية لأي من الـ37 شاشة.
- **لا يوجد `androidTest`** على الإطلاق ⇒ لا اختبار UI / لا اختبار تنقّل / لا اختبار RTL.
- **حجم الملف** هو مؤشر المخاطر الأكبر في الأداء وصيانة الواجهة: 7 ملفات تتجاوز 750 سطرًا، وثلاثة منها (`ChatScreen`, `ExploreScreen`, `ReelEditorScreen`) تتجاوز 1200 سطرًا وتحتوي مكوّنات داخلية خاصة (`ReelFullScreenItem`, `InstagramCommentsSheet`, `WaTextBubble` …)aku di Dalam satu الملف.