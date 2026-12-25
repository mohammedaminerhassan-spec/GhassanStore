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
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.hilt)
  alias(libs.plugins.roborazzi)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
android {
    namespace = "com.ghassanstore.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    fun isReleaseBuild(): Boolean =
        gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }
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
        applicationId = "com.ghassanstore.app"
        minSdk = 24
        targetSdk = 37
        versionCode = computedVersionCode
        versionName = computedVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "CERT_PINS", "\"$certPins\"")
    }
    androidResources {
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
            val resolvedFile = if (!customPath.isNullOrBlank() && file(customPath).exists()) {
                file(customPath)
            } else {
                if (!allowRepoFallback) {
                    logger.warn("KEYSTORE_PATH is not set: release signing would use the repo-root keystore (refused by the release guard).")
                }
                fallbackFile
            }
            storeFile = resolvedFile
            storePassword = System.getenv("STORE_PASSWORD")
                ?: localProps.getProperty("STORE_PASSWORD", "")
            keyAlias = System.getenv("KEY_ALIAS")
                ?: localProps.getProperty("KEY_ALIAS", "ghassanstore")
            keyPassword = System.getenv("KEY_PASSWORD")
                ?: localProps.getProperty("KEY_PASSWORD", "")
        }
        // Repo debug keystore: every debug build (local + CI) is signed with
        // the SAME key, so the SHA-1/SHA-256 registered in Firebase always
        // match. Standard Android debug passwords (public knowledge).
        create("debugKey") {
            storeFile = file("${rootProject.projectDir}/config/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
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
            val debugUrl = System.getenv("DEBUG_BASE_URL")
                ?: project.findProperty("DEBUG_BASE_URL")?.toString()
                ?: "http://10.0.2.2:8080/"
            buildConfigField("String", "BASE_URL", "\"$debugUrl\"")
            signingConfig = signingConfigs.getByName("debugKey")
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
            all {
                it.jvmArgs("-Xshare:off")
                it.testLogging {
                    events("failed")
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                }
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
  ignoreList.add("FCM_PROJECT_ID")
  ignoreList.add("FCM_SERVICE_ACCOUNT_JSON")
  ignoreList.add("AGORA_APP_ID")
  ignoreList.add("AGORA_APP_CERTIFICATE")
  ignoreList.add("PAYPAL_CLIENT_ID")
  ignoreList.add("PAYPAL_SECRET")
  ignoreList.add("PAYPAL_WEBHOOK_ID")
  ignoreList.add("FACEBOOK_APP_ID")
  ignoreList.add("FACEBOOK_APP_SECRET")
  ignoreList.add("GOOGLE_CLIENT_ID")
}
tasks.configureEach {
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
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation(libs.retrofit)
  implementation(libs.firebase.messaging)
  implementation(libs.firebase.auth)
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services.auth)
  implementation(libs.googleid)
  implementation(libs.kotlinx.coroutines.play.services)
  implementation(libs.zxing.core)
  implementation(libs.play.services.location)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.androidx.paging.runtime)
  implementation(libs.androidx.paging.compose)
  implementation(libs.androidx.splashscreen)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.androidx.arch.core.testing)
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
  // Hilt 2.61 bundles kotlin-metadata-jvm 2.3.x, which cannot read Kotlin
  // 2.5 metadata (hiltJavaCompile fails). Force the Kotlin-versioned
  // metadata library onto the processor classpath (Dagger workaround,
  // google/dagger#5415). Remove once Hilt ships >= 2.5 metadata support.
  "ksp"(libs.kotlin.metadata.jvm)
  implementation(libs.hilt.android)
  implementation(libs.androidx.hilt.navigation.compose)
  implementation(libs.androidx.hilt.work)
  "ksp"(libs.androidx.hilt.compiler)
  implementation(libs.androidx.security.crypto)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.transformer)
  implementation(libs.androidx.media3.ui)
  implementation(libs.androidx.media3.datasource.okhttp)
  implementation(libs.androidx.media3.common)
  debugImplementation(libs.leakcanary)
}
configurations.configureEach {
  // See the kotlin-metadata-jvm note above (Kotlin 2.5 vs Hilt 2.61).
  resolutionStrategy.force("org.jetbrains.kotlin:kotlin-metadata-jvm:${libs.versions.kotlin.get()}")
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
    freeCompilerArgs.add("-Xannotation-default-target=param-property")
  }
}
