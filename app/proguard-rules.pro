-keepattributes Signature,Annotation,Exceptions,*Annotation*,EnclosingMethod,InnerClasses,LineNumberTable,SourceFile
-renamesourcefileattribute SourceFile
-allowaccessmodification
-overloadaggressively
-repackageclasses ''
-mergeinterfacesaggressively
-printseeds build/outputs/mapping/release/seeds.txt
-printusage build/outputs/mapping/release/unused.txt
-printmapping build/outputs/mapping/release/mapping.txt
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn retrofit2.**
-dontwarn retrofit2.KotlinExtensions$*

-keepclasseswithmembers class * {
    @retrofit2.http.* <methods>;
}
-if interface * { @retrofit2.http.* <methods>; }
-keep,allowobfuscation interface <1>
-keepnames class com.example.data.ai.dto.**
-keepnames interface com.example.data.ai.remote.**
-keep class * implements com.squareup.moshi.JsonAdapter { *; }
-keep @com.squareup.moshi.JsonClass class * { *; }
-keep class kotlin.Metadata { *; }
-dontwarn org.jetbrains.annotations.**
-dontwarn kotlin.reflect.**
-dontwarn kotlin.Unit
-keepnames class com.example.data.database.**
-keepclassmembers class * extends androidx.room.RoomDatabase {
    abstract <methods>;
}
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class * extends androidx.room.Migration { *; }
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
-keepclassmembers class com.example.** {
    *** Companion;
}
-keep class com.example.app.GhassanStoreApplication { *; }
-keep class * implements android.os.Parcelable { *; }
-keep class * extends androidx.fragment.app.Fragment { *; }
-keepclassmembers enum * { *; }
-dontwarn com.google.firebase.**
-keep class com.google.firebase.crashlytics.** { *; }
-keep class com.google.firebase.messaging.** { *; }
-dontwarn com.google.android.gms.**
-keep class io.agora.rtc2.** { *; }
-keep class io.agora.rtc.** { *; }
-dontwarn io.agora.**
-dontwarn coil3.**
-dontwarn com.google.zxing.**
-dontwarn androidx.media3.**
-dontwarn androidx.work.**
-keep class * extends androidx.work.Worker { *; }
-keep class * extends androidx.work.ListenableWorker { *; }
-dontwarn org.webrtc.**
-keep class okhttp3.WebSocket { *; }
-keep class okhttp3.WebSocketListener { *; }
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}
-keep class com.example.core.security.** { *; }
-keep class com.example.data.ai.remote.TokenStore { *; }
-keepclassmembers class * {
    @kotlin.coroutines.jvm.internal.DebugMetadata *;
}
-dontwarn kotlinx.coroutines.**
-keep class com.example.BuildConfig { *; }
-dontwarn com.google.android.gms.internal.location.zze
