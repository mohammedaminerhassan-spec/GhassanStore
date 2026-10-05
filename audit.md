# GHASSANSTORE — FULL TECHNICAL AUDIT (READ-ONLY)

Scope: 192 Kotlin files under `app/`, Gradle config, CI/CD, secrets, res, tests. All claims below verified by reading the file at the cited `file:line`.

---

## VERDICT

**SCORE: 4.5 / 10**

| Dimension | Score | Evidence |
|---|---|---|
| Build integrity | **1/10** | Manifest deleted from `src/main`, invalid res tree, test source doesn't compile, release signing secrets unreachable |
| Correctness / crash-safety | 4/10 | 8 detached scopes, ~350 blanket `catch(Exception)`, 2 sync-set races, main-thread file I/O |
| Security | 5/10 | No secrets in git history (good), but plaintext token fallback, no FLAG_SECURE/Biometric despite `USE_BIOMETRIC` declared, committed ngrok base URL |
| Architecture | 3/10 | `ShopRepository` 1726 LOC, `ShopViewModel` 963 LOC, dual DI paths, repository bypassed by ViewModels |
| Performance / jank | 5/10 | `collectAsStateWithLifecycle` used everywhere (good), but a 477-line composable and unkeyed paging lists |
| Release readiness | 3/10 | CD dormant, no `google-services.json` injection, `versionCode` non-monotonic, no baseline profile |

It does not build today. The core product logic is competent (token-refresh fail-fast, offline queue, sync worker, migrations v5→v4) but the **engineering envelope around it (build files, tests, CD, module boundaries) is broken**.

---

## FINDINGS TABLE

| ID | Sev | Location | Issue | Fix |
|---|---|---|---|---|
| F-01 | **P0** | `app/src/main/AndroidManifest.xml` (git `D`) → `app/src/main/java/com/example/AndroidManifest.xml` (git `??`) | Manifest moved into a **java source directory**. AGP's default is `src/main/AndroidManifest.xml`; grep for `sourceSets`/`manifest.srcFile` across all `.kts` = **0 hits**. Build fails at manifest processing. | `git checkout -- app/src/main/AndroidManifest.xml`, merge edits in, delete the java-dir copy. |
| F-02 | **P0** | `app/src/main/res/debug/res/xml/network_security_config.xml` (git `??`); `app/src/debug/res/xml/network_security_config.xml` (git `D`) | Invalid resource tree — `res/debug` sits *inside* a res root (must be `src/debug/res/xml/`). Either AAPT2 errors or the config is silently dropped. | `git mv` the file back to `app/src/debug/res/xml/`. |
| F-03 | **P0** | `AuthViewModelTest.kt:106,108,117,119` vs `AuthViewModel.kt:242` | `val sent = viewModel.requestPasswordReset(...)` then `assert(sent)`, but the function is `fun requestPasswordReset(email: String)` → **returns `Unit`**. Type mismatch → whole `testDebugUnitTest` compilation fails (Kotlin compiles the full source set regardless of `--tests` filters) → **CI is permanently red**. | Assert on `viewModel.otpSent.value` only; drop the `sent` variable. |
| F-04 | **P0** | `ShopRepository.kt:422` (`addProduct`) → `:448,454,460,464`; called at `ShopViewModel.kt:715` | `addProduct` is a plain `suspend fun` with **no `withContext(Dispatchers.IO)`** (next IO wrapper is line 901). Caller is `viewModelScope.launch { }` = Main. `MediaStorage.copyUriToPersistent` (`MediaStorage.kt:31-47`) does `input.copyTo(output)` → **multi-MB photo copies on the UI thread = ANR**. | Wrap body in `withContext(Dispatchers.IO)`. |
| F-05 | **P0** | `ReelEditorScreen.kt:65,173,182,185,190` | `rememberCoroutineScope().launch { }` (Main) performs `copyUriToPersistent` on a **reel video file** → same ANR, worse (video MBs). | `withContext(Dispatchers.IO)` inside the launch. |
| F-06 | **P1** | `gradle.properties:29` (`RELEASE_BASE_URL=https://uniformed-porous-idly.ngrok-free.dev/`); `app/build.gradle.kts:138-141` | The release gate `check(!baseUrl.isNullOrBlank())` is **satisfied by a committed personal ngrok tunnel**. Any release built without an env override ships pointing at a dead/attacker-owned host. | Delete `RELEASE_BASE_URL` from tracked `gradle.properties`; require env/CI secret; allowlist `api.ghassanstore.ma` only. |
| F-07 | **P1** | `local.properties` (`STORE_PASSWORD`/`KEY_PASSWORD`), `app/build.gradle.kts:127-136` | `check()` reads `project.findProperty`/`getenv`. Gradle **does not** load `local.properties` as project properties, and the `secrets` plugin only reads `secrets.properties` → `./gradlew bundleRelease` fails: *"STORE_PASSWORD must be set"*. | Read `local.properties` explicitly in `signingConfigs`, or export as env/CI secrets. |
| F-08 | **P1** | `.github/workflows/cd-android.yml` (dormant, `workflow_dispatch`) | No step writes `app/google-services.json` (gitignored, never tracked) → `google-services` plugin fails at configuration. Also no keystore provisioning, no `STORE_PASSWORD`/`RELEASE_BASE_URL` env. | Add: decode keystore from secret → write `google-services.json` from secret → export env → `bundleRelease` → `upload-release-artifact`. |
| F-09 | **P1** | `ShopDatabase.kt:431-432,455,458` | `exportSchema = false` + `fallbackToDestructiveMigrationFrom(true,1,2,3,4)` + `fallbackToDestructiveMigrationOnDowngrade(true)` → **user data wiped** on v1-4 upgrade or downgrade, and no schema JSON in git to test against. | Set `exportSchema = true`, commit `app/schemas/`, write real migration tests, drop the destructive fallback. |
| F-10 | **P1** | ~350 `catch (e: Exception)`; `ShopRepository.kt` alone ×63; `GroqService.kt:35,45`; `GeminiService.kt:34` | No `catch (e: CancellationException) { throw e }` anywhere (grep = 0). Structured cancellation is swallowed → coroutines keep running after screen exit → duplicate uploads, ghost state. | Add a `runCatchingCancellable` helper; rethrow `CancellationException` first in every catch. |
| F-11 | **P1** | `ShopRepository.kt:1533` `catch (_: Exception) { true }`; `:1469` `return response.code() in 400..499` | Sync **reports success on any non-IO exception** (incl. NPE/JSON) → `SyncWorker` never retries; and HTTP 401/403 is treated as success. | Catch only `IOException` → `false`; treat 4xx as failure except 404. |
| F-12 | **P1** | `CallSignaling.kt:20`, `CallSessionManager.kt:82`, `AppModule.kt:19`, `AgoraCallManager.kt:131`, `SmartNotificationService.kt:33`, `MyFirebaseMessagingService.kt:36`, `DraftRepository.kt:22`, `CallActionReceiver.kt:21` | 8 detached `CoroutineScope(SupervisorJob())`/`GlobalScope` usages, never cancelled → leak + duplicate listeners across login/logout. | Single `@Singleton @ApplicationScope CoroutineScope` injected via Hilt; cancel per-session scopes explicitly. |
| F-13 | **P1** | `ChatWebSocketClient.kt:82-83` vs `:213-217` | `Collections.synchronizedSet(LinkedHashSet)` — `snapshot` synchronizes (`:119`) but `subscribeToConversation` does `size`/`firstOrNull()`/`remove`/`add` **without holding the lock** → `ConcurrentModificationException`. | Do all mutation inside `synchronized(subscribedConversations)`; use `LinkedHashMap` as insertion-ordered LRU. |
| F-14 | **P1** | `ChatWebSocketClient.kt:85` (`replay = 0`) + `:205` `tryEmit`; `RepositoryModule.kt:65` passes `null` | `SharedFlow(replay=0)` + `tryEmit` with **no collector** → connect/disconnect/message events are silently dropped; and `ShopRepository` is constructed with `chatWsClient = null` → realtime chat is **not wired at all**. | Inject `ChatWebSocketClient` into the repository; give the flow `replay = 1` + a collecting layer. |
| F-15 | **P1** | `NetworkModule.kt:86-135` | `runBlocking { refreshMutex.withLock { … refreshClient.newCall().execute() … } }` inside OkHttp `Authenticator`: blocks dispatcher threads and serializes on a mutex under a Mutex → repeated 401s can **exhaust the dispatcher pool** and stall all networking. | Pre-emptive refresh with a `CompletableDeferred`/CAS token holder, or `runBlocking(RefreshDispatcher)` with a bounded single-thread executor. |
| F-16 | **P1** | `SecureStorage` (plaintext SharedPreferences fallback on KeyStore failure); grep `FLAG_SECURE\|BiometricPrompt` = **0 hits**; manifest declares `USE_BIOMETRIC` | Auth token persisted **unencrypted** on the fallback path; no screenshot protection on auth/admin/PIN screens; biometric permission declared but unused. | AES-GCM in Keystore with explicit error, `FLAG_SECURE` on auth/checkout, `BiometricPrompt` for sensitive actions. |
| F-17 | **P1** | `MyFirebaseMessagingService.kt:36` (detached scope), `:443` (`runBlocking`) | `runBlocking` inside `onMessageReceived` (main thread) → strict-mode violation/ANR on slow disk; plus detached scope. | Return early, dispatch to the injected `@ApplicationScope`. |
| F-18 | **P1** | `ShopRepository.kt` **1726 lines**; `ShopViewModel.kt` **963 lines**, public `val repository` | God objects: auth + products + reels + chat + sync + payments + AI + CSV export in one class each; untestable, forces full recomposition. | See §5 refactor plan. |
| F-19 | **P1** | `ExploreScreen.kt:390-866` (477 LOC), `:921-1323` (402 LOC), `:72-325` (254 LOC) | A single `@Composable` 477 lines long — every state change (`currentPosition`, `videoAspectRatio`, scroll) re-executes the whole body. | Extract sub-composables; hoist playback progress with `derivedStateOf`. |
| F-20 | **P1** | `HomeScreen.kt:181` `items(pagedProducts.itemCount)` (no `key`); contrast `HomeScreen.kt:760` which keys correctly | Paging inserts shift indices → **full rebind of the whole feed** on every page load. | `items(count, key = pagedProducts.itemKey { it.id })`. |
| F-21 | **P1** | `app/build.gradle.kts:20-24` `versionCode = 1 + BUILD_NUMBER` | `BUILD_NUMBER` unset locally/locally → **versionCode always 1**. Play requires strictly increasing codes; the first non-CI upload after CI breaks, or local builds collide. | Tracked `version.properties` + `+1` per release, overridable by CI. |
| F-22 | **P1** | `app/proguard-rules.pro:8,9,11,18,20,54,58,60,69-100` | `-keep class com.example.data.ai.dto.** { *; }`, `…database.** { *; }`, `…ai.remote.** { *; }`, `-dontwarn com.google.firebase.**`, `-dontwarn okhttp3.**`, `-dontwarn retrofit2.**` → **R8 can't shrink/obfuscate** the biggest packages, and `-dontwarn` hides real missing-class errors. | Keep only Moshi **generated** adapters (`@JsonClass` + codegen already enabled), Room entities via Room's own rules, delete blanket keeps. |
| F-23 | P2 | `ChatScreen.kt:664-668` | `while (isPlaying) { … delay(100); progress = … }` → **10 recompositions/sec** of the message row for the whole voice note. | Emit progress from `withFrameNanos`/a Flow into one `State`. |
| F-24 | P2 | `res/drawable/banner_fashion.png` 3.1MB, `banner_home_deals.png` 2.9MB, `banner_electronics.png` 2.4MB, `banner_shop.png` 1.1MB, `auth_background.png` 1.0MB, `raw/splash_market.mp4` 1.3MB | ~12MB of PNG in `drawable/` (device-independent → no density split, bloated `resource` section). | Convert to WebP (≈-70%), move to `drawable-nodpi`, or load via Coil from assets. |
| F-25 | P2 | `app/build.gradle.kts:239` `profileinstaller`; libs `baseline-profile` declared; grep for `baseline-prof.txt` = **0** | ProfileInstaller installed with **no profile**, no benchmark module → no startup/baseline optimization at all. | Add `androidx.benchmark.macro` module or generate a baseline profile. |
| F-26 | P2 | string `admob` = `ca-app-pub-3940256099942544~3347511713` (Google **test** App ID), no ads dependency | Harmless now, but a landmine: enabling AdMob later serves/records against a test ID. | Remove or move to a non-release resource. |
| F-27 | P2 | `src/debug/…network_security_config` deleted (F-02) | LAN/emulator cleartext (`10.0.2.2`, `192.168.1.x`) allowlist is dead → local backend dev silently fails. | Restore under `src/debug/res/xml/`. |
| F-28 | P2 | `res/xml/network_security_config.xml` | `base-config` trusts system CAs only — correct, but **no certificate pinning** for `api.ghassanstore.ma` despite PayPal + payments in-app. | Add `<pin-set>` for the production domain. |
| F-29 | P2 | `ProfileViewModel.kt:125,150` | ViewModels call `aiApiService.getProducts/getReels` **directly**, bypassing repository/Room → data vanishes offline and diverges from the `ShopRepository` source of truth. | Route through repository + cache. |
| F-30 | P2 | `ProductPagingSource.kt`, `ServerProductPagingSource.kt`, `ProductRemoteMediator.kt` | Three overlapping pagination implementations → duplicated paging bugs. | One `PagingSource` + one `RemoteMediator`. |
| F-31 | P2 | `ExoPlayerManager.kt` (0 external usages, `releaseAll()` never called), `TokenStore.init()` empty body (`TokenStore.kt:6-7`), `RepositoryModule.kt:109` `= ""`, `proguard-rules.pro:5` `-dontwarn org.webrtc.**` with no webrtc dep | Dead code and misleading configuration. | Delete or wire up. |
| F-32 | P2 | 369 occurrences of `Color(0x…)` under `ui/` | Hardcoded colors defeat dark/light theme and your `AppColors` design system. | Move into `AppColors`. |
| F-33 | P2 | `app/build.gradle.kts:52` `isCrunchPngs = true`, `:100` `warningsAsErrors`, `:101` `checkReleaseBuilds`, `:239` LeakCanary `debugImplementation` | **Strengths** — but with a 14MB res tree and no lint baseline, `lintRelease` will likely fail on the first run. | Run `:app:lintRelease` early and add a baseline only for pre-existing issues. |
| F-34 | P2 | `app/build.gradle.kts:41-49` fallback `file("${rootDir}/my-upload-key.jks")` | A keystore filename in the repo root invites accidental `git add` (not currently tracked — verified). | Remove the fallback; fail loudly. |
| F-35 | P3 | `app/build.gradle.kts:36-38` `abiFilters += arm64-v8a, armeabi-v7a` | No `x86_64` → emulator testing broken for most CI images. | Add `x86_64` in debug only. |
| F-36 | P3 | `app/build.gradle.kts:10` `roborazzi` plugin + `GreetingScreenshotTest` with `@Config(sdk=[36])` | Robolectric `sdk=36` support on 4.16.1 is unverified → tests may error at runtime (after F-03 is fixed). | Run `testDebugUnitTest` and pin the SDK Robolectric actually supports. |
| F-37 | P3 | `Manifest.xml:20-23` `READ/WRITE_EXTERNAL_STORAGE` with `maxSdkVersion 28/32`, `:ACCESS_FINE_LOCATION` | Play requires justification for fine location + broad storage in the Data Safety form. | Prefer `MediaStore`/photo picker; document location purpose. |

**No secrets were found in git history** — `git ls-files` and `git log --all` trees contain **zero** `.jks`, `.env`, `local.properties`, `google-services.json`, or admin-SDK files; only `.env.example` is tracked. The only exposure risk is on-disk (`local.properties` keystore passwords, `secrets.properties` Facebook App ID, `app/ghassanstore-real-firebase-adminsdk-fbsvc-*.json`) — keep them out of any future `git add -A`.

---

## TOP 15 FIXES (in order)

1. **Restore the manifest** — `git checkout -- app/src/main/AndroidManifest.xml`, port edits, delete `app/src/main/java/com/example/AndroidManifest.xml`. (F-01)
2. **Restore the debug network config** to `app/src/debug/res/xml/network_security_config.xml`. (F-02)
3. **Fix `AuthViewModelTest`** (lines 106/108/117/119) so `testDebugUnitTest` compiles → CI green. (F-03)
4. **`withContext(Dispatchers.IO)`** in `ShopRepository.addProduct` and `ReelEditorScreen`'s launch block. (F-04, F-05)
5. **Remove ngrok from `gradle.properties`** and enforce a real `RELEASE_BASE_URL` secret. (F-06)
6. **Make signing secrets reachable** (read `local.properties` or export env) so `bundleRelease` works. (F-07)
7. **Repair CD**: inject `google-services.json` + keystore + env, then run `bundleRelease`. (F-08)
8. **Room safety**: `exportSchema = true`, commit schemas, add migration tests, drop destructive v1-4 fallback. (F-09)
9. **Stop swallowing cancellation** — add a cancellable `runCatching` and apply across the 350 catch sites. (F-10)
10. **Fix sync truth**: `catch(Exception) { true }` → `IOException → false`; don't treat 401 as success. (F-11)
11. **Chat WS**: wire `chatWsClient` in `RepositoryModule.kt:65`, fix the synchronized-set race, buffer events. (F-13, F-14)
12. **Consolidate the 8 detached scopes** into one injected `@ApplicationScope`. (F-12)
13. **Split `ShopViewModel` (963) and `ShopRepository` (1726)** per §5. (F-18)
14. **Fix `versionCode`** to be monotonic independent of `BUILD_NUMBER`. (F-21)
15. **Slim R8 rules** to Moshi codegen + Room rules; remove `-dontwarn com.google.firebase.**`/`okhttp3`/`retrofit2`. (F-22)

---

## BUILD & PLAY-STORE READINESS CHECKLIST

**Blocking (must pass before any upload)**
- [ ] `app/src/main/AndroidManifest.xml` restored → `./gradlew :app:assembleDebug` succeeds
- [ ] `res/debug` tree removed → `:app:processDebugResources` succeeds
- [ ] `./gradlew :app:testDebugUnitTest` compiles and passes (F-03, F-36)
- [ ] `./gradlew :app:lintRelease` passes with `warningsAsErrors=true`
- [ ] `./gradlew :app:bundleRelease` with real keystore + `RELEASE_BASE_URL=https://api.ghassanstore.ma`
- [ ] `versionCode` strictly increases across every build (F-21)
- [ ] CD writes `google-services.json` from a secret (F-08)

**Google Play policy**
- [ ] Data Safety form: location (`ACCESS_FINE_LOCATION`), camera/mic, media, user IDs, crash logs — declared and matching `Manifest.xml:20-36`
- [ ] Privacy policy URL live and linked in the Play console (`PrivacyPolicyScreen` exists — confirm the URL matches the published one)
- [ ] Content-moderation path for reels/reviews present (`GeminiService` moderation call — confirm backend enforced, not just client)
- [ ] Account deletion flow (required for any account-creating app) — verify a server-side delete endpoint exists
- [ ] No Google **test** AdMob IDs in release resources (F-26)
- [ ] Target API 36 ✓ (satisfied)
- [ ] 64-bit native libs ✓ — only `abiFilters` AARs (ffmpeg-kit is bundled AAR, verify it ships arm64)

**Release hygiene**
- [ ] `google-services.json`, `.jks`, `local.properties`, `secrets.properties`, Firebase admin SDK JSON excluded from any commit (currently ✓ — verified against git history)
- [ ] Strip ngrok/debug hosts from release config entirely
- [ ] `FLAG_SECURE` on auth/checkout, `BiometricPrompt` wired to the declared `USE_BIOMETRIC`
- [ ] Convert ~12MB banner PNGs to WebP; drop `raw/splash_market.mp4` or compress
- [ ] Generate a baseline profile (F-25)
- [ ] R8 mapping file retained for Crashlytics deobfuscation (`:app:uploadCrashlyticsMappingFileRelease` — the comment at `build.gradle.kts:58-61` notes it must be run manually; automate it)

---

## ARCHITECTURE REFACTOR PLAN

**Current state:** 4 "layers" exist by folder only. `ShopRepository` is a 1726-line service locator; `ShopViewModel` (963 LOC) exposes `val repository` publicly; ViewModels call Retrofit directly (`ProfileViewModel.kt:125`); `RepositoryModule.kt:65` hand-builds `ShopRepository` with a `null` dependency while `RepositoryImpls.kt` wraps the same repository in *another* delegate layer.

**Phase 0 — make it build (1 day):** F-01, F-02, F-03. No design changes.

**Phase 1 — cut the gods (3–5 days):**
```
data/
  auth/        AuthRepository        ← ShopRepository.kt:132-410
  products/    ProductRepository     ← :422-942, :1453-1534
  reels/       ReelRepository        ← :901-1041, :1536-1656
  chat/        ChatRepository        ← :1041-1452 + ChatWebSocketClient
  calls/       CallRepository (exists) ← delete CallSessionManager/Signaling globals
  sync/        SyncRepository        ← SyncWorker + flushOfflineQueue
  media/       MediaRepository       ← MediaStorage + upload endpoints
core/           Result, errors, dispatchers, scoped CoroutineScope
```
Move every `withContext(Dispatchers.IO)` to the data layer; repositories are `@Singleton` and expose `Flow`s only. Delete `RepositoryImpls.kt` (pure indirection).

**Phase 2 — ViewModels per screen (2–3 days):** split `ShopViewModel` into `ProductListVM`, `ProductEditVM`, `ReelFeedVM`, `ReelEditorVM`, `StatsExportVM`, `AIChatVM`. Kill `val repository` — inject only what each VM needs. Replace direct `aiApiService` calls in `ProfileViewModel`/`AIViewModel` with repository methods.

**Phase 3 — UI layering (3–4 days):** extract the 477-line `ReelFullScreenItem` and 402-line `InstagramCommentsSheet` into state-hoisted sub-composables; adopt a `ui/state/*State` holder per screen; move all 369 hardcoded `Color(0x…)` into `AppColors`.

**Phase 4 — correctness plumbing (2 days):** single `@ApplicationScope`, cancellable `runCatching`, `FLAG_SECURE`/`BiometricPrompt`, Room schemas + migration tests, one paging stack.

**Phase 5 — release (1–2 days):** CD with secret injection, monotonic versioning, baseline profile, R8 slim-down.

Net: ~2 weeks to a maintainable, releasable codebase.

---

## RECOMMENDED LIBRARIES (already present vs to add)

**Already present — keep (these are the right choices):** Hilt, Room (with migrations), Retrofit + Moshi codegen, OkHttp + Kotlin serialization, Paging3, Coil3, Media3/ExoPlayer, Agora, WorkManager, Firebase (FCM/Crashlytics/Analytics), `collectAsStateWithLifecycle` (157 uses — better than most apps), LeakCanary (debug-only ✓), Timber, Robolectric, Roborazzi, `com.google.secrets` plugin.

**Add:**
| Library | Why | Replaces |
|---|---|---|
| **`androidx.biometric`** | You already declare `USE_BIOMETRIC` — actually use it | Manual PIN handling |
| **`androidx.security:security-crypto`** | `EncryptedSharedPreferences` / MasterKey — kills the plaintext token fallback | `SecureStorage` hand-rolled storage |
| **`app.cash.turbine`** | Test `Flow`/`StateFlow` emissions without the fragile `runTest` + `.first()` patterns | Ad-hoc assertions in `RepositoryTests.kt` |
| **`kotlinx-coroutines-test` + `StandardTestDispatcher`** | Deterministic VM tests (your `AuthViewModelTest` shows the gap) | `runTest` misuse |
| **`detekt` + `ktlint`** (CI, `maxIssues=0` for new code) | You have *no static analysis beyond Android Lint* — `catch(Exception)`, long methods, magic numbers would all be caught | Manual review |
| **`androidx.benchmark.macro`** | Baseline profile generation (F-25) | Nothing (missing entirely) |
| **`io.github.jan-keeman`-style R8 verification** — actually: **`com.guardsquare:R8` + `-whyareyoukeeping`** | Shrink your 20 blanket `-keep` rules (F-22) with evidence | Guesswork |
| **`org.robolectric:robolectric` upgrade check** | SDK 36 emulation support for `@Config(sdk=[36])` | Risk of red CI |
| **`kotlinx.serialization` on the WS payload** (already a dependency) | Replace `JSONObject` hand-building in `ChatWebSocketClient`/`NetworkModule` | Fragile JSON strings |

**Explicitly do NOT add:** a DI framework replacement, an ORM swap, a different image loader, or Compose Material4 — the stack is already modern; the problem is organization, not tooling.