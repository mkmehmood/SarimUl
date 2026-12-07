# =====================================================================
# Compose Desktop ProGuard Obfuscation & Shrinking Rules
# =====================================================================

-dontoptimize
-repackageclasses 'o'
-allowaccessmodification
-overloadaggressively
-renamesourcefileattribute s
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

-keep public class com.example.desktop.MainKt {
    public static void main(java.lang.String[]);
}

-keep class com.example.desktop.DesktopIntegrityGuard { *; }

-keep class * extends androidx.room.RoomDatabase { *; }
-keepclassmembers class * extends androidx.room.RoomDatabase {
    <init>(...);
    *** *Dao(...);
}
-keep class androidx.sqlite.** { *; }
-keep class org.sqlite.** { *; }

-keep class org.jetbrains.skiko.** { *; }
-keep class androidx.compose.** { *; }
-keep class kotlinx.coroutines.** { *; }

-assumenosideeffects class kotlin.io.ConsoleKt {
    public static void println(...);
    public static void print(...);
}

-dontwarn android.**
-dontwarn androidx.camera.**
-dontwarn org.slf4j.**
-dontwarn sun.misc.Unsafe
