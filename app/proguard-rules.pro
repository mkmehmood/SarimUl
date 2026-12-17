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

# AGP already keeps manifest-declared components (Activity/Service) by class name with a no-arg
# constructor, via its own auto-generated rules. We only need to stop R8 from dropping ListenableWorker
# subclasses it can't see are used (WorkManager builds them by class name from the manifest/graph).
-keep public class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Room (KSP) needs no project-level keep rules of its own: Room's generated *_Impl classes call entity
# constructors/getters and Dao methods directly at compile time (no runtime reflection), the AAR ships its
# own consumer-rules.pro, and manifest/annotation-free POJOs are otherwise invisible to Firestore's
# reflection mapper below. Dropping the previous blanket "{ *; }" keeps here lets R8 obfuscate entity and
# Dao member names (previously the most readable part of a decompiled release build) instead of leaving
# the full business schema (customer, sale, production, payment, stock field names) in clear text.

# AndroidIntegrityGuard / IntegrityReport are only ever reached through normal Kotlin calls from
# MainActivity (nothing looks them up by name), so no keep rule is needed: R8's usual reachability keeps
# what is used and is free to rename both, same as the rest of the app.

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
