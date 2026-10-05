Starting a Gradle Daemon, 2 busy Daemons could not be reused, use --status for details
> Task :app:preBuild UP-TO-DATE
> Task :app:preDebugBuild UP-TO-DATE
> Task :app:mergeDebugNativeDebugMetadata NO-SOURCE
> Task :app:checkKotlinGradlePluginConfigurationErrors SKIPPED
> Task :app:generateDebugBuildConfig UP-TO-DATE
> Task :app:checkDebugAarMetadata
> Task :app:checkDebugAarMetadata FAILED
> Task :app:processDebugNavigationResources

[Incubating] Problems report is available at: file:///C:/Users/Ghassan%20PC/Documents/Projects/Ghassanstore%20v1/build/reports/problems/problems-report.html

FAILURE: Build failed with an exception.

* What went wrong:
Execution failed for task ':app:checkDebugAarMetadata'.
> A failure occurred while executing com.android.build.gradle.internal.tasks.CheckAarMetadataWorkAction
   > 26 issues were found when checking AAR metadata:
     
       1.  Dependency 'io.coil-kt.coil3:coil-network-okhttp-android:3.6.3' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
       2.  Dependency 'io.coil-kt.coil3:coil-compose-android:3.6.3' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
       3.  Dependency 'io.coil-kt.coil3:coil-android:3.6.3' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
       4.  Dependency 'io.coil-kt.coil3:coil-compose-core-android:3.6.3' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
       5.  Dependency 'io.coil-kt.coil3:coil-network-core-android:3.6.3' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
       6.  Dependency 'io.coil-kt.coil3:coil-core-android:3.6.3' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
       7.  Dependency 'androidx.compose.animation:animation-core-android:1.12.0' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
       8.  Dependency 'androidx.compose.animation:animation-core-android:1.12.0' requires Android Gradle plugin 9.1.0 or higher.
     
           This build currently uses Android Gradle plugin 8.13.2.
     
       9.  Dependency 'androidx.compose.animation:animation-android:1.12.0' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
      10.  Dependency 'androidx.compose.animation:animation-android:1.12.0' requires Android Gradle plugin 9.1.0 or higher.
     
           This build currently uses Android Gradle plugin 8.13.2.
     
      11.  Dependency 'androidx.compose.foundation:foundation-layout-android:1.12.0' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
      12.  Dependency 'androidx.compose.foundation:foundation-layout-android:1.12.0' requires Android Gradle plugin 9.1.0 or higher.
     
           This build currently uses Android Gradle plugin 8.13.2.
     
      13.  Dependency 'androidx.compose.foundation:foundation-android:1.12.0' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
      14.  Dependency 'androidx.compose.foundation:foundation-android:1.12.0' requires Android Gradle plugin 9.1.0 or higher.
     
           This build currently uses Android Gradle plugin 8.13.2.
     
      15.  Dependency 'androidx.compose.ui:ui-tooling-data-android:1.12.0' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
      16.  Dependency 'androidx.compose.ui:ui-tooling-data-android:1.12.0' requires Android Gradle plugin 9.1.0 or higher.
     
           This build currently uses Android Gradle plugin 8.13.2.
     
      17.  Dependency 'androidx.compose.ui:ui-graphics-android:1.12.0' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
      18.  Dependency 'androidx.compose.ui:ui-graphics-android:1.12.0' requires Android Gradle plugin 9.1.0 or higher.
     
           This build currently uses Android Gradle plugin 8.13.2.
     
      19.  Dependency 'androidx.compose.ui:ui-text-android:1.12.0' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
      20.  Dependency 'androidx.compose.ui:ui-text-android:1.12.0' requires Android Gradle plugin 9.1.0 or higher.
     
           This build currently uses Android Gradle plugin 8.13.2.
     
      21.  Dependency 'androidx.compose.ui:ui-tooling-android:1.12.0' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
      22.  Dependency 'androidx.compose.ui:ui-tooling-android:1.12.0' requires Android Gradle plugin 9.1.0 or higher.
     
           This build currently uses Android Gradle plugin 8.13.2.
     
      23.  Dependency 'androidx.compose.runtime:runtime-saveable-android:1.12.0' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
      24.  Dependency 'androidx.compose.runtime:runtime-saveable-android:1.12.0' requires Android Gradle plugin 9.1.0 or higher.
     
           This build currently uses Android Gradle plugin 8.13.2.
     
      25.  Dependency 'androidx.compose.ui:ui-android:1.12.0' requires libraries and applications that
           depend on it to compile against version 37 or later of the
           Android APIs.
     
           :app is currently compiled against android-36.
     
           Also, the maximum recommended compile SDK version for Android Gradle
           plugin 8.13.2 is 36.
     
           Recommended action: Update this project's version of the Android Gradle
           plugin to one that supports 37, then update this project to use
           compileSdk of at least 37.
     
           Note that updating a library or application's compileSdk (which
           allows newer APIs to be used) can be done separately from updating
           targetSdk (which opts the app in to new runtime behavior) and
           minSdk (which determines which devices the app can be installed
           on).
     
      26.  Dependency 'androidx.compose.ui:ui-android:1.12.0' requires Android Gradle plugin 9.1.0 or higher.
     
           This build currently uses Android Gradle plugin 8.13.2.

* Try:
> Run with --stacktrace option to get the stack trace.
> Run with --info or --debug option to get more log output.
> Run with --scan to get full insights from a Build Scan (powered by Develocity).
> Get more help at https://help.gradle.org.

Deprecated Gradle features were used in this build, making it incompatible with Gradle 10.

You can use '--warning-mode all' to show the individual deprecation warnings and determine if they come from your own scripts or plugins.

For more on this, please refer to https://docs.gradle.org/9.4.1/userguide/command_line_interface.html#sec:command_line_warnings in the Gradle documentation.

BUILD FAILED in 20m 15s
3 actionable tasks: 2 executed, 1 up-to-date
