-keepattributes Signature,Annotation,Exceptions,*Annotation*,EnclosingMethod,InnerClasses,LineNumberTable
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# R8 is not ProGuard — remove legacy directives (P1.87)
# -optimizationpasses/-mergeinterfacesaggressively etc. are ignored by R8

# P1.88 FIX: narrowed dontwarn (documented) — was blanket hiding real warnings
-dontwarn org.webrtc.**
-dontwarn com.arthenica.ffmpegkit.**

# P1.86 FIX: remove blanket keeps — rely on Moshi @JsonClass + Room + Hilt consumer rules
# Keep only models that use reflection (Moshi/Room) — not entire data layer
-keep class com.example.data.ai.dto.** { *; }
-keep class com.example.data.database.** { *; }

-keepclassmembers class * {
    @com.squareup.moshi.JsonClass *;
}

-keep class kotlin.Metadata { *; }
-keep class * implements com.squareup.moshi.JsonAdapter { *; }

-keep class dagger.hilt.** { *; }
-keep class javax.inject.** { *; }
-keep class * extends dagger.hilt.android.internal.managers.ViewComponentManager$FragmentContextWrapper { *; }

# -- Hilt ViewModels (P1.XX FIX) ---------------------------------------------
# R8 can rename @HiltViewModel classes / their HiltViewModel_Factory classes,
# which makes HiltViewModelFactory cast the runtime instance back to the wrong
# type -> ClassCastException in createViewModel at startup. Keep them intact.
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
-keep class * extends dagger.hilt.android.internal.lifecycle.HiltViewModelFactory { *; }
-keepclassmembers class * {
    <init>(androidx.lifecycle.SavedStateHandle);
}
# Dagger/Hilt generated internals drive HiltViewModelFactory; R8 obfuscating
# the SwitchingProvider/assisted-factory casts caused the startup ClassCast.
-keep class dagger.hilt.android.internal.lifecycle.** { *; }
-keep class dagger.internal.DoubleCheck { *; }

-keepclassmembers class * extends androidx.room.RoomDatabase {
    abstract <methods>;
}

-keep,includedescriptorclasses class com.example.**$$serializer { *; }
-keepclassmembers class com.example.** {
    *** Companion;
}
-keepclasseswithmembers class com.example.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep class com.example.app.GhassanStoreApplication { *; }

-keepclassmembers enum * { *; }

-keep class * implements android.os.Parcelable { *; }

-keep class * extends androidx.fragment.app.Fragment {}


# -- CameraX + MLKit + osmdroid -------------------------------
-dontwarn org.osmdroid.**
-keep class org.osmdroid.** { *; }
-keep class com.google.mlkit.** { *; }
-keep class androidx.camera.** { *; }
-keep class com.google.android.gms.location.** { *; }
-keep interface com.google.mlkit.vision.barcode.common.** { *; }
