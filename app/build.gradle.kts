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

    val versionProps = Properties().apply {
        val versionPropsFile = rootProject.file("version.properties")
        if (versionPropsFile.exists()) {
            FileInputStream(versionPropsFile).use { load(it) }
        }
    }
    val fileVersionCode = versionProps.getProperty("VERSION_CODE", "1").toIntOrNull() ?: 1
    val fileVersionName = versionProps.getProperty("VERSION_NAME", "1.0.0")
    fun cloudinaryProp(name: String): String {
        val fromProps = versionProps.getProperty(name, "").trim().trim('"')
        if (fromProps.isNotEmpty()) return fromProps
        val secretsFile = rootProject.file("app/secrets.properties")
        if (secretsFile.exists()) {
            try {
                val p = Properties()
                FileInputStream(secretsFile).use { p.load(it) }
                val v = p.getProperty(name, "").trim().trim('"')
                if (v.isNotEmpty()) return v
            } catch (_: Exception) {}
        }
        return System.getenv(name) ?: ""
    }
    val cloudinaryCloudName = cloudinaryProp("CLOUDINARY_CLOUD_NAME")
    val cloudinaryPreset = cloudinaryProp("CLOUDINARY_UPLOAD_PRESET")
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

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }

        buildConfigField("String", "CLOUDINARY_CLOUD_NAME", "\"$cloudinaryCloudName\"")
        buildConfigField("String", "CLOUDINARY_UPLOAD_PRESET", "\"$cloudinaryPreset\"")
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

            val debugUrl = System.getenv("DEBUG_BASE_URL")
                ?: project.findProperty("DEBUG_BASE_URL")?.toString()
                ?: "https://uniformed-porous-idly.ngrok-free.dev/"
            buildConfigField("String", "BASE_URL", "\"$debugUrl\"")
        }
    }

    splits {
        abi {
            isEnable = false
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

    lint {
        abortOnError = true
        warningsAsErrors = false
        disable += "RemoveWorkManagerInitializer"
        disable += "UnsafeOptInUsageError"
        disable += "ObsoleteSdkInt"
        checkReleaseBuilds = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

secrets {

  propertiesFileName = "secrets.properties"
  defaultPropertiesFileName = ".env.example"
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
            check(!baseUrl.contains("ngrok", ignoreCase = true)
                && !baseUrl.contains("localhost", ignoreCase = true)
                && !baseUrl.contains("10.0.2.2")
                && !baseUrl.contains("192.168.")) {
                "Refusing release build with non-production BASE_URL: $baseUrl (expected https://api.ghassanstore.ma/)"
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

  implementation(libs.firebase.auth)

  implementation(libs.firebase.crashlytics)
  implementation(libs.firebase.crashlytics.ndk)
  implementation(libs.play.services.auth)

  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services.auth)
  implementation(libs.googleid)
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
  implementation("androidx.hilt:hilt-work:1.3.0")
  "ksp"("androidx.hilt:hilt-compiler:1.3.0")
  implementation(libs.androidx.security.crypto)
  implementation(libs.androidx.browser)
  implementation("com.github.jeziellago:compose-markdown:0.5.2")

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
