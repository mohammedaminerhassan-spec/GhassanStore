import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.android)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.hilt)
  alias(libs.plugins.roborazzi)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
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
        applicationId = "com.example.ghassanstore"
        minSdk = 24
        targetSdk = 36
        versionCode = computedVersionCode
        versionName = "1.0.${computedVersionCode}"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
            storeFile = file(keystorePath)
            storePassword = System.getenv("STORE_PASSWORD") ?: ""
            keyAlias = System.getenv("KEY_ALIAS") ?: "ghassanstor"
            keyPassword = System.getenv("KEY_PASSWORD") ?: ""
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
            // Resolution order: env var → -P flag → local.properties → emulator fallback.
            // NOTE: local.properties is NOT exposed via findProperty — read it directly.
            fun rootLocalProp(key: String): String? =
                rootProject.file("local.properties").takeIf { it.exists() }
                    ?.readLines()
                    ?.firstOrNull { it.trim().startsWith("$key=") }
                    ?.substringAfter('=')?.trim()?.removeSurrounding("\"")
            val debugUrl = System.getenv("DEBUG_BASE_URL")
                ?: project.findProperty("DEBUG_BASE_URL")?.toString()
                ?: rootLocalProp("DEBUG_BASE_URL")
                ?: "http://10.0.2.2:8080/"
            buildConfigField("String", "BASE_URL", "\"$debugUrl\"")
        }
    }

    // Single universal APK containing all CPU architectures (like the old working APK).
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
        warningsAsErrors = false
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FCM_SERVICE_ACCOUNT_JSON")
  ignoreList.add("DATABASE_URL")
  ignoreList.add("JWT_SECRET")
}


// Never allow a release artifact to be signed with debug credentials.
tasks.configureEach {
    if (name == "assembleRelease" || name == "bundleRelease") {
        doFirst {
            val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
            val keystoreFile = file(keystorePath)
            check(keystoreFile.exists()) {
                "Release signing keystore is missing: $keystoreFile"
            }
            check(!System.getenv("STORE_PASSWORD").isNullOrBlank()) {
                "STORE_PASSWORD must be set for release builds"
            }
            check(!System.getenv("KEY_PASSWORD").isNullOrBlank()) {
                "KEY_PASSWORD must be set for release builds"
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
  implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation(libs.retrofit)
  implementation(libs.firebase.messaging)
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
  implementation(libs.androidx.splashscreen)
  implementation(libs.timber)
  testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.core)
    testImplementation(libs.androidx.arch.core.testing)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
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
  implementation(libs.androidx.security.crypto)
  implementation(libs.androidx.browser)
  implementation("com.github.jeziellago:compose-markdown:0.5.2")
  implementation("com.facebook.android:facebook-android-sdk:17.0.2")
}