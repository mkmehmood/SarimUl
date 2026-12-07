# =====================================================================
# R8 Full-Mode Obfuscation, Shrinking & Metadata Stripping Rules
# =====================================================================

-repackageclasses 'o'
-allowaccessmodification
-overloadaggressively
-renamesourcefileattribute s
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}
-assumenosideeffects class kotlin.io.ConsoleKt {
    public static void println(...);
    public static void print(...);
}

-keep public class com.example.MainActivity { *; }
-keep public class com.example.data.remote.SarimMessagingService { *; }
-keep public class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

-keep class * extends androidx.room.RoomDatabase { *; }
-keepclassmembers class * extends androidx.room.RoomDatabase {
    <init>(...);
    *** *Dao(...);
}
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

-keep class com.example.security.AndroidIntegrityGuard { *; }
-keep class com.example.security.IntegrityReport { *; }

-keep class com.google.android.libraries.identity.googleid.** { *; }
-keep class androidx.credentials.** { *; }
-keepclassmembers class * {
    @com.google.firebase.firestore.PropertyName <fields>;
    @com.google.firebase.firestore.PropertyName <methods>;
}

-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-dontwarn java.awt.**
-dontwarn javax.swing.**
-dontwarn javax.imageio.**
-dontwarn java.sound.**
-dontwarn sun.misc.Unsafe
-dontwarn org.slf4j.**
