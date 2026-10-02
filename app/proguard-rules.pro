# UniFFI bindings reach the Rust library through JNA reflection.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class com.tanisman.tracker.core.** { *; }

# SQLCipher
-keep class net.zetetic.database.** { *; }

# kotlinx.serialization
-keepclassmembers class ** {
    *** Companion;
}
-keepclasseswithmembers class ** {
    kotlinx.serialization.KSerializer serializer(...);
}

# snakeyaml-engine reflects over its own constructors
-keep class org.snakeyaml.engine.** { *; }
-dontwarn org.snakeyaml.engine.**

# Never leak line numbers into a release stack trace, but keep enough to
# symbolicate with the mapping file.
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable

# JNA compiles against desktop AWT and Tink against Error Prone annotations.
# Neither exists on Android, and neither is reachable from any path this app
# takes, so the references are only warnings to silence rather than classes to
# keep. Listing them explicitly, instead of a blanket -dontwarn, means a *new*
# missing class still fails the build.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
-dontwarn com.google.errorprone.annotations.CanIgnoreReturnValue
-dontwarn com.google.errorprone.annotations.CheckReturnValue
-dontwarn com.google.errorprone.annotations.Immutable
-dontwarn com.google.errorprone.annotations.RestrictedApi

# UniFFI maps Rust records onto Kotlin data classes through JNA structures whose
# field order is part of the ABI. Obfuscating or reordering them would corrupt
# every value crossing the boundary.
-keep class com.tanisman.tracker.core.** { *; }
-keepclassmembers class com.tanisman.tracker.core.** { *; }

# Room entities are constructed reflectively by generated code.
-keep class com.tanisman.tracker.data.db.entity.** { *; }

# Glance actions are resolved by class name from the widget process.
-keep class com.tanisman.tracker.widget.** { *; }
