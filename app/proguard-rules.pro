# Application Models, Database & Serialization
-keep class com.example.model.** { *; }
-keep class com.example.db.** { *; }
-keep class com.example.vega.** { *; }
-keep class com.example.firebase.** { *; }

# Firebase Auth, Firestore, AI Logic & Credential Manager
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations
-keepclassmembers class * {
    @com.google.firebase.firestore.PropertyName *;
    @com.google.firebase.firestore.DocumentId *;
    @com.google.firebase.firestore.ServerTimestamp *;
}
-keep class com.google.android.libraries.identity.googleid.** { *; }
-dontwarn com.google.firebase.**
-dontwarn io.grpc.**

# Chaquopy / Python runtime
-keep class com.chaquo.python.** { *; }
-dontwarn com.chaquo.python.**

# NewPipeExtractor & Rhino JS Engine (exclude desktop Swing debugger tools.** for smaller APK)
-keep class org.schabi.newpipe.extractor.** { *; }
-dontwarn org.schabi.newpipe.extractor.**
-keep class org.mozilla.javascript.* { *; }
-keep class org.mozilla.javascript.optimizer.** { *; }
-keep class org.mozilla.javascript.regexp.** { *; }
-keep class org.mozilla.javascript.ast.** { *; }
-keep class org.mozilla.javascript.typedarrays.** { *; }
-keep class org.mozilla.javascript.v8dtoa.** { *; }
-keep class org.mozilla.classfile.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn javax.script.**

# Strip verbose debug logs in release builds for lighter & faster execution
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
}

# Media3 ExoPlayer (keep JNI / reflection entry points only)
-keepclasseswithmembers class androidx.media3.** {
    native <methods>;
    public <init>(...);
}
-dontwarn androidx.media3.**

# OkHttp & JSoup warnings
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.jsoup.**
-dontwarn coil.**

# Room Database
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-dontwarn androidx.room.paging.**

# Moshi & JSON models
-keepclassmembers class * {
    @com.squareup.moshi.Json *;
    @com.squareup.moshi.JsonClass *;
}

# yt-dlp / youtubedl-android & Jackson JSON mapper
-keep class com.yausername.** { *; }
-dontwarn com.yausername.**
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.fasterxml.jackson.**

# Native C++ JNI bindings
-keepclassmembers class * {
    native <methods>;
}

# Kotlin Coroutines & Reflection
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
