L'audit kamel. Ha l'consensus dyal l'4 agents + verification dyali:

---

# 🔍 VERDICT KAMEL — GHASSAN STORE

| Mo9assas | Score | Agent |
|---|---|---|
| Backend C++ + Database | **6.5/10** | Senior C++ |
| Kotlin app (code) | **4.5/10** | Senior Android |
| UI/UX + Design | **5.5/10** | Senior Designer |
| Routing + Integration | **7/10** | Full-stack |
| **GLOBAL** | **~6/10** | — |

**L'7aqiqa:** l'code dyal backend mt9wwl bzzaf (offload patterns, worker pools, circuit breakers, nginx rate-limiting — hadi chkoun 3ndou ~7 dyal l'exp), walakin l'app Android mabninaش 3la 7doud l'production, UI zoomla f light mode, w 3ndha P0 katmen3 l'build nafsso.

---

## 🚨 HAJAT KHASSA L'CORRECTION DABA (before anything)

**1. L'APP MABNINASH DABA (build mqsour):**
- `app/src/main/AndroidManifest.xml` **tm7a** w tsarra3t l `app/src/main/java/com/example/AndroidManifest.xml` — AGP makayqraش mn hnak w makayn ta `sourceSets` kader 3lih → **`gradlew assembleDebug` kaytfasl**
- `app/src/debug/res/xml/network_security_config.xml` tm7a zado → local dev backend connections matkhdemch
- `AuthViewModelTest.kt:106-119` kayt3ada 3la fun kayrje3 `Unit` → **CI dyalk dymana 7amra**

**2. Release kayte7at 3la ngrok tunnel (CATASTROPHE):**
- `gradle.properties:6`: `RELEASE_BASE_URL=https://uniformed-porous-idly.ngrok-free.dev/` → l'APK l'masna3 kaythadda l'serveur dyalek personal, w PayPpal return_url ma kayrselch l'app → **App Links mqsourin**

**3. `check-email` contradiction:** client kaythadda public (`NetworkModule.kt:178`) w server kay7taj Bearer (`AuthController.cc:474`) → **daiman `exists:false`**

---

## 🔴 BACKEND — P0 (katkhli l'server yt9al ta7t load)

| # | Moshkil | File:line | Consequence |
|---|---|---|---|
| 1 | `/conversations` kayjib **kol jadwal `messages`** f subquery b LIMIT 100 f lekher | `ConversationController.cc:64-76` | DB saturation m3a kolla request |
| 2 | `execSqlSync` (DB call) **3la IO event-loop** f WS handshake | `ChatWsController.cc:105-124` | Connect storm = loop kaml yt3a9ad |
| 3 | Body **64MB** kaytsrifo b jsoncpp 3la IO loop | `nginx.conf:21` + `getJsonObject()` kol handler | OOM/wedge f 2GB container |
| 4 | Analytics report **bla time window** (full scan) | `AiController.cc:190` | scan l'7ta l'7sab tat3wwed |
| 5 | `ORDER BY likes` bla index + autocomplete `ILIKE '%q%'` per keystroke | `AiController.cc:182,151` | full scan per request |
| 6 | **1 wa7d `criticalPool` (4 threads)** kaykhdm kolchi, `DB_CONNS=5` | `WorkerPools.cc:18` | Wa7d query b3i9 = kol l'traffic yiwa9ef |
| 7 | 70KB JSON parse 3la IO thread f chat | `ChatWsController.cc:295-305` | message latency spiral |
| 8 | PBKDF2 600k iterations 3la **2 threads** | `PasswordService.cc:9` | ~4-6 logins/second max |

**Mzyan f backend (khass n7afdoh):** 503 backpressure, worker pools joinable, curl timeouts 15s, circuit breakers, sharded LRU, nginx layered rate-limits, money = `NUMERIC(12,2)`, JWT enforcement, no secrets f git.

**Top fixes backend:** (1) subquery dyal conversations, (2) body size cap 1MB + parse off-loop, (3) `execSqlSync` mn handshake, (4) 3 indexes + cache, (5) DB_CONNS 15-20 + criticalPool ≥8.

---

## 🔴 KOTLIN APP — P0 (crashes + leaks)

| # | Moshkil | File:line |
|---|---|---|
| 1 | `addProduct` + ReelEditor: **file copy multi-MB 3la Main thread = ANR** | `ShopRepository.kt:422`, `ReelEditorScreen.kt:65` |
| 2 | **Room destructive migration** mn v1-4 → data dyal l'motadafayn katsay7 | `ShopDatabase.kt:431-432` |
| 3 | `SharedFlow(replay=0)` + `tryEmit` bla collector + `chatWsClient = null` f DI → **realtime chat maweldch** | `ChatWebSocketClient.kt:85`, `RepositoryModule.kt:65` |
| 4 | **8 detached `CoroutineScope`** bla cancel → leaks + duplicate listeners | `CallSignaling.kt:20`, `MyFirebaseMessagingService.kt:36`, ... |
| 5 | ~350 × `catch(Exception)` **bla `CancellationException` rethrow** → coroutines katkmmel mn b3d ma skat l'screen | kolchi |
| 6 | Sync kayreporta success 3la **kol chi** (`catch {true}`) w 401 = success | `ShopRepository.kt:1533,1469` |
| 7 | Authenticator = `runBlocking` + Mutex 3la 401 → dispatcher pool exhaustion | `NetworkModule.kt:86-135` |
| 8 | Token plaintext fallback + **bla FLAG_SECURE/Biometric** (permission declared ghir) | `SecureStorage` |
| 9 | `versionCode = 1 + BUILD_NUMBER` → locally dymana **1** | `build.gradle.kts:20` |
| 10 | `ShopRepository` **1726 lines** + `ShopViewModel` **963** = god objects | — |

**Khass t3rf:** secrets **ma kanouch f git history** (verified) — walakin `.env` w Firebase admin JSON 3ndhom f disk, khasshum f `.gitignore` mzyan.

---

## 🎨 UI/UX — Ashno dyal l'app

**Dark mode: 7/10 (mzyan) · Light mode: BROKEN**

- **Text invisible f light mode:** search text `Color.White` 3la `#F0F0F5` = **1.14:1 contrast** (`HomeScreen.kt:170`), headings bayda 3la bayda (`HomeScreen.kt:648,735,848`), **back button invisible** f ProductDetails (`:133`)
- **Makaynch Cart → Checkout → Address** — purchase = WhatsApp link (`ProductDetailsScreen.kt:160`) → **ma hesch app dyal 7a9i9i store**
- **Fake loaders:** `delay(3000)` w `delay(500)` `FavoritesScreen.kt:56`, `HomeScreen.kt:717`
- **0 pull-to-refresh**, **0 snackbar** (78 × `Toast.makeText`!), **0 Lazy list keys** (jank)
- **4 languages m声明 w 0 translations** (1269 Arabic literals direct f Kotlin, `Localization.kt` = fake)
- **~10.7MB PNG banners** (2-3MB kol wa7d!) → WebP = **-95%**
- Bottom bar: Home/Reels/+/Stats/Profile — **la Cart la Search la Notifications**
- Splash: legacy `VideoView` bla skip, double-splash, `windowBackground #000000` = black flash f light mode
- Screenshot test `greeting.png` **corrupt** → regression test katchouf ta f bo7dha

**Palette مقترحة (verified WCAG):**
```
Light:  BG #F8F8FB · Surface #FFFFFF · OnSurface #14141C · Primary #7C3AED · Price #7C3AED (5.38:1)
Dark:   BG #0A0A0F · Surface #14141C · Primary #8B5CF6 · Price #FBBF24 (10.97:1)
❌ 7yed: #FBBF24/#C5A862/#9CA3AF 3la bayda (1.6-2.5:1 = invisible)
```

---

## 🔗 INTEGRATION — 7/10

**Mzyan:** 0 CLIENT-404 (kol endpoint kayn f zttoj), DTOs ≈95% match, flows A-D, H-J khdamin.

**Mqassrin:**
1. **WS heartbeat:** server kayse77 `{"type":"ping"` kolla 30s w **walo client kay3ti jawab** → **kol WS kayt3la9 kolla 5 d9aye9** w reconnect loop (`ChatWebSocketClient.kt:134-179`, `CallSignaling.kt`, `AnalyticsWebSocketClient`)
2. **FCM notification+data** → f background `onMessageReceived` **makhdmach** → call ring screen w deep links **mawldhinsh** f background
3. **Cart = phantom orders:** `OrdersRepository.kt:102-140` kaykhal9 order f server mn add-to-cart, `catch{}` 3la kolla error, w remove/clear = **local ghir** → stock kaynqas bla ma ychri 7ad
4. Order status API **matseddarch** mn app (`OrderApiService.kt:30,36` declared w 0 callers)
5. Push types `product|reel` client kaytfahom fihom, server **mabay3thumch**
6. 21 server routes mafihach client (admin stats, health/ready, orders/{id}...)

---

## 📋 KHITTA DYAL L'CORRECTION (mawqou3a ~2-3 simanat)

**Phase 0 — L'APP T9TAL (nhar 1):**
1. `git checkout -- app/src/main/AndroidManifest.xml` + `app/src/debug/res/xml/network_security_config.xml` (+ merge edits)
2. Sallah l'`AuthViewModelTest` → CI green
3. `gradle.properties:6` → 7yed l'ngrok (y7taj `api.ghassanstore.ma`)
4. `check-email`: 7eyed l'Bearer check f `AuthController.cc:478`

**Phase 1 — Crashes/ANR/Leaks (3-5 ayam):**
5. `withContext(Dispatchers.IO)` f `addProduct` + ReelEditor
6. Room: `exportSchema=true` + 7yed destructive fallback
7. Single `@ApplicationScope` (7 8 scopes)
8. `CancellationException` rethrow helper f kol catch
9. Wire `chatWsClient` f `RepositoryModule.kt:65` + `"ping"` handler f 3 WS clients
10. Sync truth: `IOException→false`, 4xx = failure

**Phase 2 — Backend ta7t load (3-4 ayam):**
11. Subquery dyal conversations (correlated) + index `idx_conversations`
12. `client_max_body_size 1m` + parse JSON off-loop
13. `execSqlSync` mn WS handshake → async
14. Index `(likes DESC, date_added) WHERE NOT is_deleted` + cache autocomplete/analytics
15. `DB_CONNS` 5→15, `criticalPool` 4→8, `kMaxConnections` 8k→16k

**Phase 3 — UI/UX (4-6 ayam):**
16. 7yed `Color.White` mn kol light-surface (Home:170,648,735,848; ProductDetails:130,133)
17. Assets → WebP (-9.5MB)
18. `PullToRefreshBox` + `key=` f kol Lazy list + Snackbar 7tal Toast
19. Shimmer real 7talo `delay()`
20. Splash: Media3 + skip + system splash
21. Theme "Follow system" + `values-night` + 7yed `#000000` window bg

**Phase 4 — Features 7a9i9iyin (1 simana):**
22. **Cart → Checkout → Address → Order tracking** (wla bddl l'WhatsApp b "طلب")
23. FCM data-only (khass call ring f background)
24. Cart ↔ server mirroring (cancel order 3nd removal)
25. Localization 7a9i9iya (`strings.xml` + `locale_config.xml`)
26. Bottom bar: Home / Search / Cart / Reels / Profile

**Phase 5 — Architecture + Release (1 simana):**
27. Split `ShopRepository` (auth/products/reels/chat/sync) + `ShopViewModel`
28. versionCode monotonic, R8 slim, baseline profile, CD secret injection
29. `FLAG_SECURE` + `BiometricPrompt`, cert pinning

---

**Libraries khassha tzyed (khass ghir):** `androidx.biometric`, `security-crypto`, `shimmer-compose`, `lottie-compose`, `turbine` (tests), `detekt` (static analysis), baseline-profile plugin (declaré w **ma ttpaqaach**). Stack dyalek modern men ghir — lmouchkil **organization machi tooling**.

**Wa9i3:** mazal ma kaynch app wajda f Play Store — walakin l'backend 3ndo l'2asa l'mhem, w 70% dyal l'mouchkilat f Android w UI kat7all f 2-3 simanat khidma mrteba.

Bghitni nbda b **Phase 0** daba (l'build + secrets + check-email)?