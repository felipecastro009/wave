# Wave — R8 / ProGuard rules

# Keep Kotlin Serialization generated serializers & companion objects
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.wave.music.**$$serializer { *; }
-keep @kotlinx.serialization.Serializable class com.wave.music.** { *; }
-keepclassmembers class com.wave.music.** {
    *** Companion;
}
-keepclasseswithmembers class com.wave.music.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep Room database & generated implementations
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# Keep OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Keep Media3 reflection classes
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# NewPipeExtractor uses Rhino for JavaScript signature solving; keep its classes for R8.
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.tools.**
# Rhino's optional JSR-223 engine references desktop-only APIs absent on Android.
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**

# InnerTubeX (stream catalog + cipher), QuackJS (player JS) and Ktor are resolved reflectively.
-keep class com.metrolist.** { *; }
-keep class meow.nyx.quackjs.** { *; }
-keep class io.ktor.** { *; }
-keep @kotlinx.serialization.Serializable class com.metrolist.** { *; }
-keep class org.schabi.newpipe.** { *; }
-keep class com.grack.nanojson.** { *; }
-keep class org.jsoup.** { *; }
-dontwarn io.ktor.**
-dontwarn com.metrolist.**
-dontwarn meow.nyx.quackjs.**
-dontwarn java.lang.management.**
-dontwarn javax.el.**
-dontwarn java.beans.**
-dontwarn com.sun.nio.file.SensitivityWatchEventModifier
-keep class com.wave.music.PoTokenWebView { *; }
-keepclassmembers class com.wave.music.PoTokenWebView {
    @android.webkit.JavascriptInterface <methods>;
}
