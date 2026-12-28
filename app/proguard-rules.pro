# =============================================================================
# GhostRoom ProGuard / R8 Keep Rules
# =============================================================================

# --- SQLCipher for Android (net.zetetic:sqlcipher-android) -------------------
-keep,includedescriptorclasses class net.zetetic.database.sqlcipher.** { *; }
-keep,includedescriptorclasses class net.zetetic.database.** { *; }
-keep class net.zetetic.database.sqlcipher.SQLiteConnection { *; }
-keep class net.zetetic.database.sqlcipher.SQLiteDatabase { *; }
-keep class net.zetetic.database.sqlcipher.SQLiteDatabaseConfiguration { *; }
-keep class net.zetetic.database.sqlcipher.SQLiteQueryBuilder { *; }
-keep class net.zetetic.database.sqlcipher.SupportOpenHelperFactory { *; }
-keepclassmembers class net.zetetic.database.sqlcipher.** {
    native <methods>;
    private long mConnectionPtr;
    private long mStatementPtr;
}
# Legacy SQLCipher namespace (safe no-op if unused, preserves JNI hooks)
-dontwarn net.sqlcipher.**
-keep,includedescriptorclasses class net.sqlcipher.** { *; }

# --- Stream WebRTC Android (io.getstream:stream-webrtc-android) --------------
-keep class org.webrtc.** { *; }
-keepclassmembers class org.webrtc.** { *; }
-keep interface org.webrtc.** { *; }
-keep class io.getstream.webrtc.** { *; }
-keepclassmembers class io.getstream.webrtc.** { *; }
-keepclassmembers class org.webrtc.SurfaceViewRenderer { *; }
-keepclassmembers class org.webrtc.PeerConnection$Observer { *; }
-keepclassmembers class org.webrtc.DataChannel$Observer { *; }
-keepclassmembers class org.webrtc.SdpObserver { *; }
-keepclassmembers class org.webrtc.NativeLibrary$DefaultLoader { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-dontwarn org.webrtc.**
-dontwarn io.getstream.webrtc.**

# --- Kotlinx Serialization ---------------------------------------------------
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.bhumiha22.ghostroom.**$$serializer { *; }
-keepclassmembers class com.bhumiha22.ghostroom.** {
    *** Companion;
}
-keepclasseswithmembers class com.bhumiha22.ghostroom.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# Keep @Serializable annotated models and polymorphic signaling types
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class ** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    <init>(...);
}
-keep class kotlinx.serialization.KSerializer { *; }
-keep class kotlinx.serialization.SerializationStrategy { *; }
-keep class kotlinx.serialization.DeserializationStrategy { *; }

# --- Room Database -----------------------------------------------------------
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao class * { *; }
-keep class com.bhumiha22.ghostroom.data.local.** { *; }

# --- OkHttp / Okio -----------------------------------------------------------
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# --- ZXing -------------------------------------------------------------------
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**

# --- GhostRoom Crypto / Service Reflection Safety ----------------------------
-keep class com.bhumiha22.ghostroom.data.crypto.** { *; }
-keep class com.bhumiha22.ghostroom.service.CallForegroundService { *; }
