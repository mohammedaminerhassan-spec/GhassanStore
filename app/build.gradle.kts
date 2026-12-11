import com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsExtension
import org.gradle.api.tasks.compile.JavaCompile
import java.util.Properties
import java.io.FileInputStream
val localProps = Properties().apply {
    val localPropsFile = rootProject.file("local.properties")
    if (localPropsFile.exists()) {
        FileInputStream(localPropsFile).use { load(it) }
    }
}
plugins {
  alias(libs.plugins.android.application)
  // AGP 9 provides built-in Kotlin compilation; applying org.jetbrains.kotlin.android
  // as well registers a duplicate 'kotlin' extension and fails configuration.
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.hilt)
  alias(libs.plugins.roborazzi)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
  alias(libs.plugins.firebase.crashlytics)
}
ksp {
    // Keep Room schema snapshots available for future migration review and tests.
    arg("room.schemaLocation", "$projectDir/schemas")
}
android {
    namespace = "com.example"
    compileSdk = 36
    fun isReleaseBuild(): Boolean =
        gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }
    fun isBundleBuild(): Boolean =
        gradle.startParameter.taskNames.any {
            it.contains("Bundle", ignoreCase = true) || it.contains("bundle", ignoreCase = true)
        }
    // Release builds ship the universal APK PLUS per-ABI splits
    // (arm64-v8a for modern phones, armeabi-v7a for older ones) so each
    // device can install the smallest matching artifact; x86_64 is
    // debug-only (emulators) and its native libs are stripped from
    // release packing below.
    val useAbiSplits = !isBundleBuild()
    val versionProps = Properties().apply {
        val versionPropsFile = rootProject.file("version.properties")
        if (versionPropsFile.exists()) {
            FileInputStream(versionPropsFile).use { load(it) }
        }
    }
    val fileVersionCode = versionProps.getProperty("VERSION_CODE", "1").toIntOrNull() ?: 1
    val fileVersionName = versionProps.getProperty("VERSION_NAME", "1.0.0")
    val certPins = (System.getenv("CERT_PINS")
        ?: project.findProperty("CERT_PINS")?.toString()
        ?: "").trim()
    val ciBuildNumber = System.getenv("BUILD_NUMBER")?.toIntOrNull()
        ?: project.findProperty("BUILD_NUMBER")?.toString()?.toIntOrNull()
    val computedVersionCode = ciBuildNumber?.let { fileVersionCode + it } ?: fileVersionCode
    val computedVersionName = if (ciBuildNumber != null) "$fileVersionName.$ciBuildNumber" else fileVersionName
    defaultConfig {
        applicationId = "com.example.ghassanstore"
        minSdk = 24
        targetSdk = 36
        versionCode = computedVersionCode
        versionName = computedVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "CERT_PINS", "\"$certPins\"")
    }
    androidResources {
        // Strip unused translations bundled by Play Services / AndroidX / Material.
        localeFilters += listOf("en", "ar", "fr")
    }
    signingConfigs {
        create("release") {
            val customPath = project.findProperty("KEYSTORE_PATH")?.toString()
                ?: System.getenv("KEYSTORE_PATH")
                ?: localProps.getProperty("KEYSTORE_PATH")
            val allowRepoFallback =
                project.findProperty("ALLOW_REPO_KEYSTORE")?.toString()?.toBoolean() == true
            val fallbackFile = file("${rootDir}/my-upload-key.jks")
            // Resolve permissively here (this block runs for debug builds too);
            // the release-task guard below refuses the repo fallback.
            val resolvedFile = if (!customPath.isNullOrBlank() && file(customPath).exists()) {
                file(customPath)
            } else {
                if (!allowRepoFallback) {
                    logger.warn("KEYSTORE_PATH is not set: release signing would use the repo-root keystore (refused by the release guard).")
                }
                fallbackFile
            }
            storeFile = resolvedFile
            // Never read signing passwords from the committed gradle.properties.
            storePassword = System.getenv("STORE_PASSWORD")
                ?: localProps.getProperty("STORE_PASSWORD", "")
            keyAlias = System.getenv("KEY_ALIAS")
                ?: localProps.getProperty("KEY_ALIAS", "ghassanstore")
            keyPassword = System.getenv("KEY_PASSWORD")
                ?: localProps.getProperty("KEY_PASSWORD", "")
        }
    }
    buildTypes {
        release {
            isCrunchPngs = true
            isMinifyEnabled = project.findProperty("ENABLE_MINIFY")?.toString()?.toBoolean() ?: true
            isShrinkResources = project.findProperty("ENABLE_MINIFY")?.toString()?.toBoolean() ?: true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
            configure<CrashlyticsExtension> {
                mappingFileUploadEnabled = false
            }
            val releaseUrl = System.getenv("RELEASE_BASE_URL")
                ?: project.findProperty("RELEASE_BASE_URL")?.toString()
                ?: "https://api.ghassanstore.ma/"
            buildConfigField("String", "BASE_URL", "\"$releaseUrl\"")
        }
        debug {
            val debugUrl = System.getenv("DEBUG_BASE_URL")
                ?: project.findProperty("DEBUG_BASE_URL")?.toString()
                ?: "http://10.0.2.2:8088/"
            buildConfigField("String", "BASE_URL", "\"$debugUrl\"")
        }
    }
    splits {
        abi {
            isEnable = useAbiSplits
            reset()
            include(*(if (isReleaseBuild()) {
                arrayOf("arm64-v8a", "armeabi-v7a")
            } else {
                arrayOf("arm64-v8a", "armeabi-v7a", "x86_64")
            }))
            isUniversalApk = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs {
            excludes += setOf(
                "**/libagora_spatial_audio_extension.so",
                "**/libagora_lip_sync_extension.so",
                "**/libagora_clear_vision_extension.so",
                "**/libagora_segmentation_extension.so",
                "**/libagora_audio_beauty_extension.so",
                "**/libagora_content_inspect_extension.so",
                "**/libagora_face_capture_extension.so",
                "**/libagora_face_detection_extension.so",
                "**/libagora_screen_capture_extension.so",
                "**/libagora_video_quality_analyzer_extension.so"
            )
            if (isReleaseBuild()) {
                excludes += setOf("**/x86/**", "**/x86_64/**")
            }
        }
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCY*",
                "/META-INF/*.kotlin_module",
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json"
            )
        }
    }
    lint {
        abortOnError = true
        warningsAsErrors = false
        disable += "RemoveWorkManagerInitializer"
        disable += "UnsafeOptInUsageError"
        disable += "ObsoleteSdkInt"
        disable += "PropertyEscape"
        checkReleaseBuilds = true
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            // Mockito/Byte Buddy appends instrumentation classes to the bootstrap
            // class path in test workers. Disable CDS in test JVMs rather than
            // emitting a startup warning about a feature that cannot be used.
            all {
                it.jvmArgs("-Xshare:off")
                // Print the full stack trace of a failing test in the log;
                // the default summary only shows the exception class and line.
                it.testLogging {
                    events("failed")
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                }
                // Robolectric builds its runtime path from the user home; a
                // space in the Windows profile ("Ghassan PC") becomes "%20"
                // and the jar is never found. local.properties points at a
                // space-free copy (machine-specific, not committed).
                val robolectricDeps = localProps.getProperty("robolectric.dependency.dir")
                if (!robolectricDeps.isNullOrBlank()) {
                    it.systemProperty("robolectric.dependency.dir", robolectricDeps)
                }
            }
        }
    }
}
secrets {
  propertiesFileName = "secrets.properties"
  ignoreList.add("BASE_URL")
  ignoreList.add("GEMINI_API_KEY")
  ignoreList.add("GROQ_API_KEY")
  ignoreList.add("AGORA_APP_ID")
  ignoreList.add("AGORA_APP_CERTIFICATE")
  ignoreList.add("FCM_PROJECT_ID")
  ignoreList.add("FCM_SERVICE_ACCOUNT_JSON")
  ignoreList.add("PAYPAL_CLIENT_ID")
  ignoreList.add("PAYPAL_SECRET")
  ignoreList.add("PAYPAL_WEBHOOK_ID")
  ignoreList.add("FACEBOOK_APP_ID")
  ignoreList.add("FACEBOOK_APP_SECRET")
  ignoreList.add("GOOGLE_CLIENT_ID")
}
tasks.configureEach {
    // Any task that produces/installs a release artifact, not just the two
    // canonical ones: `assemble`, `packageRelease`, IDE builds etc. must not
    // bypass the demo/keystore/URL checks.
    val releaseTask = name.contains("Release", ignoreCase = true) &&
        (name.startsWith("assemble") || name.startsWith("bundle") ||
            name.startsWith("package") || name.startsWith("install"))
    if (releaseTask) {
        doFirst {
            val demoFile = rootProject.file("app/src/main/java/com/example/core/common/DemoConfig.kt")
            if (demoFile.exists()) {
                val text = demoFile.readText()
                if (text.contains("const val ENABLED = true")) {
                    throw GradleException("Refusing release: DemoConfig.ENABLED = true. Set to false before store release.")
                }
                if (text.contains("demo-offline-token") && !text.contains("const val ENABLED = false")) {
                    throw GradleException("Refusing release: demo token present without fail-closed guard.")
                }
            }
            val customPath = project.findProperty("KEYSTORE_PATH")?.toString()
                ?: System.getenv("KEYSTORE_PATH")
                ?: localProps.getProperty("KEYSTORE_PATH")
            val allowRepoFallback =
                project.findProperty("ALLOW_REPO_KEYSTORE")?.toString()?.toBoolean() == true
            val keystoreFile = if (!customPath.isNullOrBlank() && file(customPath).exists()) {
                file(customPath)
            } else if (allowRepoFallback) {
                file("${rootDir}/my-upload-key.jks")
            } else {
                throw GradleException("KEYSTORE_PATH must be set for release builds (repo-root keystore fallback is disabled).")
            }
            check(keystoreFile.exists()) {
                "Release signing keystore is missing: $keystoreFile"
            }
            val storePass = System.getenv("STORE_PASSWORD")
                ?: localProps.getProperty("STORE_PASSWORD")
            check(!storePass.isNullOrBlank()) {
                "STORE_PASSWORD must be set for release builds (env or local.properties; never gradle.properties)"
            }
            val keyPass = System.getenv("KEY_PASSWORD")
                ?: localProps.getProperty("KEY_PASSWORD")
            check(!keyPass.isNullOrBlank()) {
                "KEY_PASSWORD must be set for release builds (env or local.properties)"
            }
            // Exactly the same value the release build type compiles in.
            val baseUrl = System.getenv("RELEASE_BASE_URL")
                ?: project.findProperty("RELEASE_BASE_URL")?.toString()
                ?: "https://api.ghassanstore.ma/"
            check(!baseUrl.isNullOrBlank()) {
                "RELEASE_BASE_URL must be set for release builds"
            }
            val allowTunnel = project.findProperty("ALLOW_TUNNEL_RELEASE")?.toString()?.toBoolean() == true ||
                System.getenv("ALLOW_TUNNEL_RELEASE") == "true"
            val isTunnelUrl = baseUrl.contains("ngrok", ignoreCase = true) ||
                baseUrl.contains("trycloudflare", ignoreCase = true)
            if (isTunnelUrl) {
                check(allowTunnel) {
                    "Refusing release build with tunnel URL: $baseUrl. " +
                        "This is only allowed for on-device testing. Pass " +
                        "-PALLOW_TUNNEL_RELEASE=true if that is really what you want, " +
                        "and never publish the resulting APK."
                }
                logger.warn("WARNING: building a RELEASE APK against the TUNNEL $baseUrl. This build is for local device testing only.")
            } else {
                check(!baseUrl.contains("localhost", ignoreCase = true)
                    && !baseUrl.contains("10.0.2.2")
                    && !baseUrl.contains("192.168.")) {
                    "Refusing release build with non-production BASE_URL: $baseUrl (expected https://api.ghassanstore.ma/)"
                }
            }
            val pinsRaw = System.getenv("CERT_PINS")
                ?: project.findProperty("CERT_PINS")?.toString()
                ?: ""
            val pins = pinsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            for (pin in pins) {
                check(Regex("^sha256/[A-Za-z0-9+/]{43}=?$").matches(pin)) {
                    "CERT_PINS entry is not a valid sha256/<base64 SPKI> pin: $pin"
                }
            }
            if (pins.isEmpty() && baseUrl.contains("ghassanstore.ma", ignoreCase = true)) {
                // F-24: refuse rather than warn — a production release with
                // empty CERT_PINS silently ships without certificate pinning.
                // (This whole guard only runs for release tasks; debug builds
                // are unaffected.)
                throw GradleException(
                    "Refusing release build: CERT_PINS is empty for production base URL $baseUrl. " +
                        "Set CERT_PINS to comma-separated sha256/<base64 SPKI> pins."
                )
            }
        }
    }
}
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.material)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  debugImplementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.room.paging)
  implementation(libs.coil.compose)
  implementation(libs.coil.network.okhttp)
  implementation(libs.converter.moshi)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  // Debug-only: release builds get the no-op factory from the release
  // source set (LoggingInterceptors); the interceptor itself ships debug-only.
  debugImplementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation(libs.retrofit)
  implementation(libs.firebase.messaging)
  implementation(libs.firebase.auth)
  implementation(libs.firebase.crashlytics)
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services.auth)
  implementation(libs.googleid)
  implementation(libs.kotlinx.coroutines.play.services)
  implementation(libs.agora.rtc)
  implementation(libs.zxing.core)
  implementation(libs.play.services.location)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.androidx.paging.runtime)
  implementation(libs.androidx.paging.compose)
  implementation(libs.media3.exoplayer)
  implementation(libs.media3.cache)
  implementation(libs.media3.database)
  implementation(libs.media3.ui)
  implementation(libs.media3.transformer)
  implementation(libs.androidx.splashscreen)
  // timber removed: SyncWorker call sites migrated to android.util.Log
  // (data-shard coordination); no other Timber usages existed.
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation("androidx.arch.core:core-testing:2.2.0")
  testImplementation(libs.robolectric)
  testImplementation(libs.roborazzi)
  testImplementation(libs.roborazzi.compose)
  testImplementation(libs.roborazzi.junit.rule)
  testImplementation(libs.mockito.core)
  testImplementation(libs.mockito.kotlin)
  testImplementation(libs.truth)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  "ksp"(libs.moshi.kotlin.codegen)
  "ksp"(libs.hilt.android.compiler)
  implementation(libs.hilt.android)
  implementation(libs.androidx.hilt.navigation.compose)
  implementation(libs.androidx.hilt.work)
  "ksp"(libs.androidx.hilt.compiler)
  implementation(libs.androidx.security.crypto)
  debugImplementation(libs.leakcanary)
  // profileinstaller removed (was shipping baseline profiles for a
  // dependency nothing referenced; revisit only with a measured install win).
}
// Hilt creates a separate hiltAnnotationProcessor<Variant> configuration
// that inherits both KAPT and KSP dependencies so SPI processors can inspect
// them. Moshi ships its old JSR-269 processor inside the same artifact as its
// KSP processor; exclude it from Hilt's processor configuration only. The
// regular KSP configuration remains unchanged, so Moshi adapters are still
// generated normally by KSP.
configurations.configureEach {
  if (name.startsWith("hiltAnnotationProcessor")) {
    exclude(mapOf("group" to "com.squareup.moshi", "module" to "moshi-kotlin-codegen"))
  }
}

tasks.withType<JavaCompile>().configureEach {
  if (!name.startsWith("hiltJavaCompile")) {
    options.compilerArgs.add("-proc:none")
  }
}
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
  compilerOptions {
    jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    // Kotlin 2.2 warns 300+ times that an annotation on a constructor
    // parameter will also apply to the property in a future release. Adopting
    // that behaviour explicitly silences it without moving @Json/@Inject/@Named
    // to a single use-site target (which would break Moshi codegen or Dagger).
    freeCompilerArgs.add("-Xannotation-default-target=param-property")
  }
}
