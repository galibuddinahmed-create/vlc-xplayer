# Keep LibVLC JNI bindings intact
-keep class org.videolan.libvlc.** { *; }
-keep interface org.videolan.libvlc.** { *; }
-dontwarn org.videolan.libvlc.**

# Keep Gson models
-keep class com.vlcxplayer.app.data.subtitle.** { *; }
