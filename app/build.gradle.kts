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

    fun isReleaseBuild(): Boolean =
        gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }

    // AGP refuses to build an App Bundle while ABI splits are enabled, because a
    // bundle already does per-device ABI splitting (better than we can do by
    // hand). So: splits ON for assembleRelease, OFF for bundleRelease.
    fun isBundleBuild(): Boolean =
        gradle.startParameter.taskNames.any {
            it.contains("Bundle", ignoreCase = true) || it.contains("bundle", ignoreCase = true)
        }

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

        // ndk.abiFilters must NOT be set: AGP rejects it whenever splits.abi is
        // configured. The ABI list lives in splits.abi below instead.
        // Note ML Kit ships a bundled barcode model, so the
        // "barcode-scanning" (non play-services) variant is required for
        // offline scanning to work at all.

        buildConfigField("String", "CERT_PINS", "\"$certPins\"")
    }

    signingConfigs {
        create("release") {
            val customPath = project.findProperty("KEYSTORE_PATH")?.toString()
                ?: System.getenv("KEYSTORE_PATH")
                ?: localProps.getProperty("KEYSTORE_PATH")
            val isStrict = System.getenv("CI") == "true" || System.getenv("RELEASE_STRICT") == "1"
            val fallbackFile = file("${rootDir}/my-upload-key.jks")
            if (customPath.isNullOrBlank() && isStrict) {
                throw GradleException("Refusing release signing with repo-root fallback in strict mode: set KEYSTORE_PATH to a CI secret path")
            }
            val resolvedFile = if (!customPath.isNullOrBlank() && file(customPath).exists()) file(customPath) else fallbackFile
            if (resolvedFile == fallbackFile && isStrict && fallbackFile.exists()) {
                throw GradleException("Refusing release signing with archived fallback keystore (did you leak my-upload-key.jks?). Set KEYSTORE_PATH.")
            }
            storeFile = resolvedFile
            storePassword = project.findProperty("STORE_PASSWORD")?.toString()
                ?: System.getenv("STORE_PASSWORD")
                ?: localProps.getProperty("STORE_PASSWORD", "")
            keyAlias = project.findProperty("KEY_ALIAS")?.toString()
                ?: System.getenv("KEY_ALIAS")
                ?: localProps.getProperty("KEY_ALIAS", "ghassanstore")
            keyPassword = project.findProperty("KEY_PASSWORD")?.toString()
                ?: System.getenv("KEY_PASSWORD")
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

            // Never bake a live remote tunnel into the build. Debug defaults to
            // the emulator host loopback so a missing DEBUG_BASE_URL can only
            // ever reach a local docker-compose stack, never production.
            // Point it at a device with: -PDEBUG_BASE_URL=http://<lan-ip>:8088/
            val debugUrl = System.getenv("DEBUG_BASE_URL")
                ?: project.findProperty("DEBUG_BASE_URL")?.toString()
                ?: "http://10.0.2.2:8088/"
            buildConfigField("String", "BASE_URL", "\"$debugUrl\"")
        }
    }

    splits {
        abi {
            // P3-2.18: Native code (Agora RTC, Media3 Transformer, ML Kit barcode) was ~214 MB of
            // a universal APK because it is duplicated per ABI. Per-ABI APKs keep
            // every feature identical while cutting the download to roughly a
            // third. For Play, prefer the AAB from bundleRelease — Play splits
            // per device itself.
            isEnable = useAbiSplits
            reset()
            // x86_64 is emulator-only. Shipping it in release triples the native
            // payload for zero real devices, so release gets the two ARM ABIs.
            include(*(if (isReleaseBuild()) {
                arrayOf("arm64-v8a", "armeabi-v7a")
            } else {
                arrayOf("arm64-v8a", "armeabi-v7a", "x86_64")
            }))
            // A universal APK is emitted alongside the per-ABI splits so a single
            // file can be handed to testers with mixed devices. It is roughly the
            // sum of the per-ABI payloads, which is fine for sideloading; store
            // distribution should still use the AAB.
            isUniversalApk = true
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

    // Agora's optional extensions are a large slice of the APK and this app
    // never touches them: there is no ExtensionManager / AgoraExtension usage
    // anywhere in the source. Agora extensions are strictly opt-in, so the
    // shared objects for features the app never enables cannot affect calling.
    //
    // DELIBERATELY KEPT even though they are large, because removing them
    // would break real functionality:
    //   libagora_ai_echo_cancellation*  — AEC is on by default for every call
    //   libagora_ai_noise_suppression*  — NS is on by default for every call
    //   libagora_video_decoder/encoder  — software codec fallback on old devices
    //   libagora_video_av1_*            — AV1 support where hardware lacks it
    //   libagora-ffmpeg, libagora-fdkaac, libagora-soundtouch — audio codecs
    //
    // Removed here (~27 MB per ABI): spatial audio, lip sync, clear vision,
    // segmentation, audio beautify, content inspect, face capture, face
    // detection, screen capture, video quality analyzer.
    // If a feature ever needs one, delete its entry rather than discovering
    // the failure at runtime.
    packaging {
        jniLibs {
            excludes += setOf(
                // video/AI effects the app never enables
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
                // Release ships the two ARM ABIs only (see splits.abi above).
                // The splits honour that, but the universal APK takes every ABI
                // present in the merged native libs, so without this it also
                // carries the x86/x86_64 emulator payload (~110 MB) that no
                // tester device can execute.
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
        // local.properties is machine-local and holds only sdk.dir; it must
        // never be rewritten to escape the drive-letter colon. Gradle and AGP
        // both parse the unescaped form correctly.
        disable += "PropertyEscape"
        checkReleaseBuilds = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

secrets {
  // Reads app/secrets.properties ONLY, and generates a BuildConfig String for
  // every key in it — so that file must contain nothing but public-by-design
  // values. Server-side credentials live in backend/.env and are read by the
  // Drogon backend at runtime.
  // No defaultPropertiesFileName: there is deliberately no .env file anywhere
  // in the Android module.
  propertiesFileName = "secrets.properties"
  // BASE_URL is per-build-type (debug vs release, with a release guard) and is
  // driven by DEBUG_BASE_URL / RELEASE_BASE_URL or -P flags. Letting a secrets
  // file inject it silently pins every build to whatever tunnel was last
  // written there, which is how a dead trycloudflare host ended up baked in.
  ignoreList.add("BASE_URL")
}


tasks.configureEach {
    if (name == "assembleRelease" || name == "bundleRelease") {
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
            val keystoreFile = if (!customPath.isNullOrBlank() && file(customPath).exists()) file(customPath) else file("${rootDir}/my-upload-key.jks")
            val isStrict = System.getenv("CI") == "true" || System.getenv("RELEASE_STRICT") == "1"
            if (isStrict && keystoreFile.absolutePath == file("${rootDir}/my-upload-key.jks").absolutePath) {
                throw GradleException("Refusing release in strict mode with repo-root keystore fallback. Set KEYSTORE_PATH.")
            }
            check(keystoreFile.exists()) {
                "Release signing keystore is missing: $keystoreFile"
            }
            val storePass = project.findProperty("STORE_PASSWORD")?.toString()
                ?: System.getenv("STORE_PASSWORD")
                ?: localProps.getProperty("STORE_PASSWORD")
            check(!storePass.isNullOrBlank()) {
                "STORE_PASSWORD must be set for release builds (env, gradle.properties or local.properties)"
            }
            val keyPass = project.findProperty("KEY_PASSWORD")?.toString()
                ?: System.getenv("KEY_PASSWORD")
                ?: localProps.getProperty("KEY_PASSWORD")
            check(!keyPass.isNullOrBlank()) {
                "KEY_PASSWORD must be set for release builds"
            }
            val baseUrl = System.getenv("RELEASE_BASE_URL") ?: System.getenv("BASE_URL") ?: project.findProperty("RELEASE_BASE_URL")?.toString()
                ?: "https://api.ghassanstore.ma/"
            check(!baseUrl.isNullOrBlank()) {
                "RELEASE_BASE_URL must be set for release builds"
            }
            // Escape hatch for deliberately testing a signed release build against the
            // ngrok tunnel while the Cloudflare domain does not exist yet.
            // Off by default, so an accidental release build can never ship
            // pointing at a tunnel. Requires BOTH the flag and an explicit URL.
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
                logger.warn("WARNING: release build targets $baseUrl without CERT_PINS - certificate pinning is disabled")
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

  implementation(libs.firebase.auth)

  implementation(libs.firebase.crashlytics)
  implementation(libs.firebase.crashlytics.ndk)
  implementation(libs.play.services.auth)

  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services.auth)
  implementation(libs.googleid)
  implementation(libs.kotlinx.coroutines.play.services)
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

  implementation(libs.media3.exoplayer)
  implementation(libs.media3.cache)
  implementation(libs.media3.database)
  implementation(libs.media3.ui)
  implementation(libs.media3.transformer)
  implementation(libs.androidx.splashscreen)
  implementation(libs.timber)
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
  implementation(libs.markdown.renderer)
  implementation(libs.markdown.renderer.m3)

  debugImplementation(libs.leakcanary)
  implementation(libs.profileinstaller)

}

tasks.withType<JavaCompile>().configureEach {
  if (!name.startsWith("hiltJavaCompile")) {
    options.compilerArgs.add("-proc:none")
  }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
  compilerOptions {
    jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
  }
}
