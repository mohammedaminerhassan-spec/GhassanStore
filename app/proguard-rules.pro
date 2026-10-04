-keepattributes Signature,Annotation,Exceptions,*Annotation*,EnclosingMethod,InnerClasses,LineNumberTable
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

-dontwarn org.webrtc.**
-dontwarn com.arthenica.ffmpegkit.**

-keep class com.example.data.ai.dto.** { *; }
-keep class com.example.data.database.** { *; }

-keep class com.example.data.ai.remote.** { *; }

-keepclassmembers class * {
    @com.squareup.moshi.JsonClass *;
}

-keep class kotlin.Metadata { *; }
-keep class * implements com.squareup.moshi.JsonAdapter { *; }

-keep class dagger.hilt.** { *; }
-keep class javax.inject.** { *; }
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
-keep class * extends dagger.hilt.android.internal.lifecycle.HiltViewModelFactory { *; }
-keepclassmembers class * {
    <init>(androidx.lifecycle.SavedStateHandle);
}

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

-dontwarn org.osmdroid.**
-keep class org.osmdroid.** { *; }
-keep class com.google.mlkit.** { *; }
-keep class androidx.camera.** { *; }
-keep class com.google.android.gms.location.** { *; }
-keep interface com.google.mlkit.vision.barcode.common.** { *; }

-keep class io.agora.rtc2.** { *; }
-keep class io.agora.rtc.** { *; }
-dontwarn io.agora.**
-keep class coil3.** { *; }
-keep class coil.** { *; }
-dontwarn coil3.**
-keep class com.arthenica.ffmpegkit.** { *; }
-keep class com.arthenica.screencast.** { *; }

-keep class com.google.firebase.** { *; }
-dontwarn com.google.firebase.**
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.android.gms.**
-keep class okhttp3.** { *; }
-keep interface okhttp3.** { *; }
-dontwarn okhttp3.**
-keep class okio.** { *; }
-dontwarn okio.**
-keep class retrofit2.** { *; }
-keepclasseswithmembers class * {
    @retrofit2.http.* <methods>;
}
# P0 FIX: release barcode + workers + media3 stripped by R8 fullMode
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
-keep class androidx.work.** { *; }
-keep class * extends androidx.work.Worker { *; }
-keep class * extends androidx.work.ListenableWorker { *; }
-keep class androidx.hilt.work.** { *; }
-keep class * extends androidx.navigation.** { *; }
-keep class coil3.network.** { *; }
