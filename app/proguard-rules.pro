-keepattributes Signature,Annotation,Exceptions,*Annotation*,EnclosingMethod,InnerClasses,LineNumberTable
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

-optimizationpasses 5
-dontusemixedcaseclassnames
-dontskipnonpubliclibraryclasses
-verbose
-mergeinterfacesaggressively
-overloadaggressively
-repackageclasses ''
-allowaccessmodification

-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn com.squareup.moshi.**
-dontwarn retrofit2.**
-dontwarn org.webrtc.**
-dontwarn com.arthenica.ffmpegkit.**

-keep class com.example.data.** { *; }
-keep class com.example.domain.model.** { *; }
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

-keep class com.example.GhassanStoreApplication { *; }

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
