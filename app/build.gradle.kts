plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.android)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.hilt)
  alias(libs.plugins.roborazzi)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
  alias(libs.plugins.firebase.crashlytics)
}

android {
    namespace = "com.example"
    compileSdk = 36

    // Deterministic version code — Play Console requires monotonic increase.
    // BUILD_NUMBER env (CI) + local base 1, no timestamp (timestamp broke ordering).
    val baseVersion = 1
    val computedVersionCode: Int = try {
        val buildNumber = System.getenv("BUILD_NUMBER")?.toIntOrNull()
            ?: project.findProperty("BUILD_NUMBER")?.toString()?.toIntOrNull() ?: 0
        baseVersion + buildNumber
    } catch (e: Exception) { baseVersion }

    defaultConfig {
        applicationId = "com.exemple.ghassanstore"
        minSdk = 24
        targetSdk = 36
        versionCode = computedVersionCode
        versionName = "1.0.${computedVersionCode}"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // P0 FIX ABI: ffmpeg-kit + agora ship large native .so per ABI.
        // Universal ARM (aghlabya telephonat: arm64 jdad + armv7 9dam) —
        // minSdk 24 = Android 7+. x86 excluded (emulators only).
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        create("release") {
            val customPath = project.findProperty("KEYSTORE_PATH")?.toString() ?: System.getenv("KEYSTORE_PATH")
            val resolvedFile = if (!customPath.isNullOrBlank() && file(customPath).exists()) file(customPath) else file("${rootDir}/my-upload-key.jks")
            storeFile = resolvedFile
            storePassword = project.findProperty("STORE_PASSWORD")?.toString() ?: (System.getenv("STORE_PASSWORD") ?: "")
            keyAlias = project.findProperty("KEY_ALIAS")?.toString() ?: (System.getenv("KEY_ALIAS") ?: "ghassanstore")
            keyPassword = project.findProperty("KEY_PASSWORD")?.toString() ?: (System.getenv("KEY_PASSWORD") ?: "")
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
            val releaseUrl = System.getenv("RELEASE_BASE_URL")
                ?: project.findProperty("RELEASE_BASE_URL")?.toString()
                ?: "https://api.ghassanstore.ma/"
            buildConfigField("String", "BASE_URL", "\"$releaseUrl\"")
        }
        debug {
            // Use the Android Gradle Plugin's standard debug signing.
            // The debug keystore is generated/managed automatically.
            val debugUrl = System.getenv("DEBUG_BASE_URL")
                ?: project.findProperty("DEBUG_BASE_URL")?.toString()
                ?: "https://uniformed-porous-idly.ngrok-free.dev/"
            buildConfigField("String", "BASE_URL", "\"$debugUrl\"")
        }
    }

    // Single universal APK (filtered to arm64-v8a + armeabi-v7a via ndk abiFilters
    // above — keeps ffmpeg size sane without per-ABI splits). Enable per-ABI splits
    // later if universal APK exceeds Play limits.
    splits {
        abi {
            isEnable = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        disable += "RemoveWorkManagerInitializer"
        checkReleaseBuilds = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

secrets {
  // Senior: only read secrets.properties for APK BuildConfig — never .env with DB/JWT private keys.
  // NOTE (repair): secrets-gradle-plugin 2.0.1 resolves BOTH file names relative
  // to the ROOT project dir (Ghassanstore/). Keep Ghassanstore/secrets.properties
  // (gitignored, dummy values) in sync with android/secrets.properties, or the
  // fallback .env.example emits empty values that break javac (`= ;`).
  propertiesFileName = "secrets.properties"
  defaultPropertiesFileName = ".env.example"
}


// Never allow a release artifact to be signed with debug credentials.
tasks.configureEach {
    if (name == "assembleRelease" || name == "bundleRelease") {
        doFirst {
            val customPath = project.findProperty("KEYSTORE_PATH")?.toString() ?: System.getenv("KEYSTORE_PATH")
            val keystoreFile = if (!customPath.isNullOrBlank() && file(customPath).exists()) file(customPath) else file("${rootDir}/my-upload-key.jks")
            check(keystoreFile.exists()) {
                "Release signing keystore is missing: $keystoreFile"
            }
            val storePass = project.findProperty("STORE_PASSWORD")?.toString() ?: System.getenv("STORE_PASSWORD")
            check(!storePass.isNullOrBlank()) {
                "STORE_PASSWORD must be set for release builds (env or gradle.properties)"
            }
            val keyPass = project.findProperty("KEY_PASSWORD")?.toString() ?: System.getenv("KEY_PASSWORD")
            check(!keyPass.isNullOrBlank()) {
                "KEY_PASSWORD must be set for release builds"
            }
            val baseUrl = System.getenv("RELEASE_BASE_URL") ?: System.getenv("BASE_URL") ?: project.findProperty("RELEASE_BASE_URL")?.toString()
            check(!baseUrl.isNullOrBlank()) {
                "RELEASE_BASE_URL must be set for release builds"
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
  implementation(libs.androidx.compose.ui.tooling.preview)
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
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation(libs.retrofit)
  implementation(libs.firebase.messaging)
  // Firebase Auth: phone OTP (verifyPhoneNumber/signInWithCredential) + Facebook OAuthProvider.
  implementation(libs.firebase.auth)
  // Crashlytics: no-op until enabled in Firebase console + runtime opt-in
  // (see GhassanStoreApplication). NDK lib unwraps ffmpeg/agora native crashes.
  implementation(libs.firebase.crashlytics)
  implementation(libs.firebase.crashlytics.ndk)
  implementation(libs.play.services.auth)
  implementation(libs.kotlinx.coroutines.play.services)
  implementation(libs.ffmpeg.kit)
  implementation(libs.agora.rtc)
  implementation(libs.camera.core)
  implementation(libs.camera.camera2)
  implementation(libs.camera.lifecycle)
  implementation(libs.camera.view)
  implementation(libs.mlkit.barcode.scanning)
  implementation(libs.zxing.core)
  implementation(libs.osmdroid)
  implementation(libs.play.services.location)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.androidx.paging.runtime)
  implementation(libs.androidx.paging.compose)
  // P1 reels player: Media3 ExoPlayer + cache + UI (1.4.x). Pager prefetches ±1
  // via ExoPlayerManager; ReelFullScreenItem falls back to MediaPlayer if init fails.
  implementation(libs.media3.exoplayer)
  implementation(libs.media3.cache)
  implementation(libs.media3.database)
  implementation(libs.media3.ui)
  implementation(libs.androidx.splashscreen)
  implementation(libs.timber)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  // Provides InstantTaskExecutorRule (Arch Core) used by ViewModel tests.
  testImplementation("androidx.arch.core:core-testing:2.2.0")
  testImplementation(libs.robolectric)
  testImplementation(libs.roborazzi)
  testImplementation(libs.roborazzi.compose)
  testImplementation(libs.roborazzi.junit.rule)
  testImplementation(libs.mockito.core)
  testImplementation(libs.mockito.kotlin)
  testImplementation(libs.truth)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  "ksp"(libs.moshi.kotlin.codegen)
  "ksp"(libs.hilt.android.compiler)
  implementation(libs.hilt.android)
  implementation(libs.androidx.hilt.navigation.compose)
  implementation("androidx.hilt:hilt-work:1.2.0")
  "ksp"("androidx.hilt:hilt-compiler:1.2.0")
  implementation(libs.androidx.security.crypto)
  implementation(libs.androidx.browser)
  implementation("com.github.jeziellago:compose-markdown:0.5.2")
  // NOTE: native Facebook SDK removed — Facebook login goes through
  // Firebase Auth OAuthProvider (no com.facebook.android dep).
  // Senior recommendations: LeakCanary debug-only + ProfileInstaller for baseline profiles
  debugImplementation(libs.leakcanary)
  implementation(libs.profileinstaller)
  // Baseline profile generation (run ./gradlew generateBaselineProfile)
  // androidTestImplementation(libs.baseline.profile) // added only in baseline profile module if needed
}