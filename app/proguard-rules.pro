# Keep LibVLC JNI bindings & native callbacks intact
-keep class org.videolan.libvlc.** { *; }
-keep interface org.videolan.libvlc.** { *; }
-dontwarn org.videolan.libvlc.**

# Keep Room entities, DAOs & generated _Impl classes
-keep class com.vlcxplayer.app.data.local.** { *; }
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# Keep Subtitle models, Vault crypto, Coil fetchers & Gson serialization
-keep class com.vlcxplayer.app.data.subtitle.** { *; }
-keep class com.vlcxplayer.app.data.media.** { *; }
-keep class com.vlcxplayer.app.data.vault.** { *; }
-keep class coil.** { *; }
-keepattributes Signature, *Annotation*, EnclosingMethod, InnerClasses

# Keep Kotlin Metadata & Coroutines safe under R8
-keep class kotlin.Metadata { *; }
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
