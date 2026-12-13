# Velo — OLED Video Player (Android)

A modern, ultra-smooth, **OLED pure-black** Android video player powered underneath by **VideoLAN's official LibVLC engine** (`org.videolan.android:libvlc-all`).

## Key Features

### Modern 2026 OLED Design & Smooth Scrolling
* **Pure OLED Black (`#000000`) + Electric Indigo (`#7C6BFF`)** aesthetic with frosted glass pills, floating bottom dock, and a 2-column cinema folder gallery.
* **Expandable Continue Watching:** Cinema hero card for your latest video with a 1-tap **History** toggle to expand and resume (or clear) previously watched videos.
* **Live Auto-Refresh:** Debounced `MediaStore` `ContentObserver` automatically surfaces newly downloaded videos without restarting, plus Pull-to-Refresh.
* **Zero-Jank Thumbnails:** Hardware-cached `ContentResolver.loadThumbnail` + local JPEG disk cache (`RGB_565`, capped background decode threads) + R8-minified Release builds.

### Rock-Solid LibVLC Playback & Gesture HUD
* Plays `MKV`, `MP4`, `AVI`, `MOV`, `FLV`, `TS`, `WEBM`, `HEVC/H.265`, `AV1`, `AC3`, `DTS`, multi-track audio, and embedded/external subtitles.
* Thread-safe LibVLC wrapper that waits for surface readiness, prevents JNI deadlocks, and includes instant Retry & HW/SW Decoder recovery if a file stalls.
* Smooth gestures: Left swipe = Brightness, Right swipe = Volume + **200% Boost**, Horizontal swipe = Scrub seek, Double-tap = `±10s`, Screen Lock, Picture-in-Picture (PiP), Aspect Ratio / Crop, Playback Speed (`0.25x`–`2.0x`), and Sleep Timer.

### Local + Online Subtitles & 3-Layer Auto-Calibration
* **Auto-Match Local Subtitles:** Scans `.srt`/`.ass`/`.ssa`/`.vtt` files on your phone (MediaStore, sibling `Subs/` folders, and optional SAF Downloads/Subs folder in Settings) with exact + fuzzy movie/TV episode matching.
* **Online Subtitle Finder (No API Key Needed):** Computes 64-bit OpenSubtitles hashes, resolves IMDb titles, and searches **OpenSubtitles v3** & **YIFY Subtitles** (plus optional OpenSubtitles.com & SubDL keys), with automatic ZIP/GZIP extraction and UTF-8 normalization.
* **3-Layer Auto-Calibration:** FPS drift scaling + on-device Audio Speech-Activity (VAD) cross-correlation (`MediaExtractor` + `MediaCodec`) + 1-Tap Hear & Sync.

## Installation

Get the APK from the [latest release](https://github.com/galibuddinahmed-create/vlc-xplayer/releases/latest) for Android 8.0 or newer. Install over the existing version.

**Upgrading from a version with Vault?** Before installing the media-player-only update, use your current version to export any Vault files you want to keep and verify that the exported copies open. Export makes those copies visible to other apps; store them somewhere you trust. The update leaves the old encrypted files and backups alone, but it cannot open or restore them. Do not uninstall or clear the current app to install the update.
