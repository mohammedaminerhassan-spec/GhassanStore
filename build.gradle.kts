plugins {
  alias(libs.plugins.android.application) apply false
  // kotlin-android intentionally absent: AGP 9 provides built-in Kotlin
  // (see app/build.gradle.kts plugins block).
  alias(libs.plugins.kotlin.compose) apply false
  alias(libs.plugins.google.devtools.ksp) apply false
  alias(libs.plugins.hilt) apply false
  alias(libs.plugins.roborazzi) apply false
  alias(libs.plugins.secrets) apply false
  alias(libs.plugins.google.services) apply false
}
