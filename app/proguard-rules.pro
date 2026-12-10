# Keep LibVLC JNI bindings & native callbacks intact
-keep class org.videolan.libvlc.** { *; }
-keep interface org.videolan.libvlc.** { *; }
-dontwarn org.videolan.libvlc.**

# Keep Room entities & DAOs
-keep class com.vlcxplayer.app.data.local.** { *; }

# Keep Subtitle models & Gson serialization
-keep class com.vlcxplayer.app.data.subtitle.** { *; }
-keepattributes Signature, *Annotation*, EnclosingMethod, InnerClasses

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
