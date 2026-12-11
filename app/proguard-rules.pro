# =============================================================================
# GhassanStore Release ProGuard/R8 Rules - Optimized for Size & Performance
# =============================================================================
# This file is used by R8 for release builds (isMinifyEnabled=true, isShrinkResources=true)
# =============================================================================

# -----------------------------------------------------------------------------
# Keep Attributes (required for reflection, serialization, debugging)
# -----------------------------------------------------------------------------
-keepattributes Signature,Annotation,Exceptions,*Annotation*,EnclosingMethod,InnerClasses,LineNumberTable,SourceFile
-renamesourcefileattribute SourceFile

# -----------------------------------------------------------------------------
# Optimization Settings
# -----------------------------------------------------------------------------
-allowaccessmodification
-overloadaggressively
-repackageclasses ''
-mergeinterfacesaggressively
-printseeds build/outputs/mapping/release/seeds.txt
-printusage build/outputs/mapping/release/unused.txt
-printmapping build/outputs/mapping/release/mapping.txt

# -----------------------------------------------------------------------------
# Network/HTTP Libraries (Retrofit, OkHttp, Moshi)
# -----------------------------------------------------------------------------
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn retrofit2.**
-dontwarn retrofit2.KotlinExtensions$*

-keepclasseswithmembers class * {
    @retrofit2.http.* <methods>;
}
-if interface * { @retrofit2.http.* <methods>; }
-keep,allowobfuscation interface <1>

# Moshi - narrowed: generated adapters + class NAMES for DTOs (Moshi looks
# up <Class>$JsonAdapter reflectively, so names must survive; fields and
# bodies may obfuscate consistently). Remote interfaces are Retrofit
# proxies (annotation-driven): names kept, bodies obfuscatable.
-keepnames class com.example.data.ai.dto.**
-keepnames interface com.example.data.ai.remote.**
-keep class * implements com.squareup.moshi.JsonAdapter { *; }
-keep @com.squareup.moshi.JsonClass class * { *; }
-keep class kotlin.Metadata { *; }
-dontwarn org.jetbrains.annotations.**
-dontwarn kotlin.reflect.**
-dontwarn kotlin.Unit

# -----------------------------------------------------------------------------
# Database (Room) - narrowed: entity/DAO class names preserved for Room's
# reflective lookups; generated impls are kept by the rules below and
# consumer rules. (Entities themselves are obfuscatable — R8 renames the
# generated DAO field accesses consistently.)
# -----------------------------------------------------------------------------
-keepnames class com.example.data.database.**
-keepclassmembers class * extends androidx.room.RoomDatabase {
    abstract <methods>;
}
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class * extends androidx.room.Migration { *; }

# -----------------------------------------------------------------------------
# Dependency Injection (Hilt/Dagger) - consumer rules handle required keeps
# -----------------------------------------------------------------------------
-dontwarn dagger.hilt.**
-dontwarn javax.inject.**
-keep class * extends dagger.hilt.android.internal.managers.ViewComponentManager$FragmentContextWrapper { *; }
-keep @dagger.hilt.android.lifecycle.HiltViewModel class * { *; }
-keep class * extends androidx.lifecycle.ViewModel { *; }
-keepclassmembers class * extends androidx.lifecycle.ViewModel {
    <init>();
    public <init>(androidx.lifecycle.SavedStateHandle);
    public <init>(android.os.Bundle);
}
-keepclasseswithmembers class * {
    @dagger.hilt.android.internal.lifecycle.HiltViewModelMap *;
}
-keep class * extends dagger.hilt.android.lifecycle.HiltViewModelFactory { *; }
-keepclassmembers class * {
    <init>(androidx.lifecycle.SavedStateHandle);
}
-keep class dagger.hilt.android.internal.lifecycle.** { *; }
-keep class dagger.internal.DoubleCheck { *; }

# -----------------------------------------------------------------------------
# Kotlin/Compose - Keep companion objects, data classes, Parcelable
# -----------------------------------------------------------------------------
-keepclassmembers class com.example.** {
    *** Companion;
}
-keep class com.example.app.GhassanStoreApplication { *; }
-keep class * implements android.os.Parcelable { *; }
-keep class * extends androidx.fragment.app.Fragment { *; }
-keepclassmembers enum * { *; }

# -----------------------------------------------------------------------------
# Third-party Libraries - Keep but allow obfuscation
# -----------------------------------------------------------------------------
# Firebase
-dontwarn com.google.firebase.**
-keep class com.google.firebase.crashlytics.** { *; }
-keep class com.google.firebase.messaging.** { *; }

# Google Play Services
-dontwarn com.google.android.gms.**

# Agora RTC
-keep class io.agora.rtc2.** { *; }
-keep class io.agora.rtc.** { *; }
-dontwarn io.agora.**

# Coil (Image Loading - consumer rules handle required keeps)
-dontwarn coil3.**

# ZXing
-dontwarn com.google.zxing.**

# Media3/ExoPlayer
-dontwarn androidx.media3.**

# WorkManager
-dontwarn androidx.work.**
-keep class * extends androidx.work.Worker { *; }
-keep class * extends androidx.work.ListenableWorker { *; }

# WebRTC
-dontwarn org.webrtc.**

# -----------------------------------------------------------------------------
# WebSocket (OkHttp WebSocket)
# -----------------------------------------------------------------------------
-keep class okhttp3.WebSocket { *; }
-keep class okhttp3.WebSocketListener { *; }

# -----------------------------------------------------------------------------
# Security - Remove debug logging, keep security-related code
# -----------------------------------------------------------------------------
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}
# Keep security-related classes
-keep class com.example.core.security.** { *; }
-keep class com.example.data.ai.remote.TokenStore { *; }

# -----------------------------------------------------------------------------
# Coroutines - Keep suspend functions working
# -----------------------------------------------------------------------------
-keepclassmembers class * {
    @kotlin.coroutines.jvm.internal.DebugMetadata *;
}
-dontwarn kotlinx.coroutines.**

# -----------------------------------------------------------------------------
# Keep BuildConfig
# -----------------------------------------------------------------------------
-keep class com.example.BuildConfig { *; }

# R8 (release): play-services-location 21.3.0 references a companion object
# R8 cannot find (zze) — known upstream noise, classes are present at runtime.
-dontwarn com.google.android.gms.internal.location.zze
