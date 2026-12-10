# XPlayer VLC (Android)

A lightweight, smooth, **OLED pure-black** Android video player inspired by XPlayer and powered underneath by **VideoLAN's official LibVLC engine** (`org.videolan.android:libvlc-all`).

## Key Features

### LibVLC Playback Core
* Plays virtually every format & codec supported by VLC (`MKV`, `MP4`, `AVI`, `MOV`, `FLV`, `TS`, `WEBM`, `HEVC/H.265`, `AV1`, `AC3`, `DTS`, multi-track audio, and embedded/external subtitles).
* MediaCodec hardware acceleration with instant software decoding fallback.
* Software volume boost up to **200%**, playback speed (`0.25x`–`2.0x`), audio delay sync, and 6 aspect ratio/crop modes (`Best Fit`, `Fit Screen`, `Fill / Crop`, `16:9`, `4:3`, `Original`).
* Network Stream playback (`HTTP/HTTPS`, `HLS .m3u8`, `DASH`, `RTSP`).

### OLED Dark UI, Live Auto-Refresh & Smooth Performance
* **OLED Pure Black Mode (`#000000`)** by default (with Classic Dark toggle in Settings) and clean hairline card styling.
* **Live Auto-Refresh:** Uses a debounced Android `MediaStore` `ContentObserver` so newly downloaded movies and episodes appear automatically, plus Pull-to-Refresh.
* **Lightweight & Smooth:** Memory-sized Coil video frame thumbnails (`360×220`), Continue Watching hero card, Folder & All Videos views, Grid/List toggle, live search, sorting, and automatic resume position saved locally in Room.
* **Gesture Player:** Left swipe = Brightness, Right swipe = Volume + 200% Boost, Horizontal swipe = Scrub seek with delta HUD, Double-tap left/right = `±10s`, Screen Lock, Picture-in-Picture (PiP), Orientation toggle, and Sleep Timer.

### Smart Local + Online Subtitles & 3-Layer Auto-Calibration
* **Auto-Match Subtitles on Phone:** Automatically scans local `.srt`, `.ass`, `.ssa`, and `.vtt` files (MediaStore + sibling `Subs/` folders + optional SAF Downloads/Subs folder), matching exact filenames, `.en`/`.eng` suffixes, and fuzzy movie/TV `SxxExx` episodes while rejecting mismatched episodes.
* **Multi-Source Online Subtitle Finder:** Computes the 64-bit OpenSubtitles file hash, parses movie/TV metadata, resolves IMDb titles, and searches **OpenSubtitles v3** & **YIFY Subtitles** out of the box with no API key required (plus optional OpenSubtitles.com REST API & SubDL keys in Settings), automatically unzipping `.zip`/`.gz` archives to clean UTF-8 `.srt`.
* **3-Layer Auto-Calibration:**
  1. **FPS Drift Correction** (e.g., 25fps PAL ↔ 23.976fps Film timestamp rescaling).
  2. **On-Device Audio Speech-Activity (VAD) Cross-Correlation** (`MediaExtractor` + `MediaCodec` 100ms speech envelope aligned across `±25s`).
  3. **1-Tap Hear & Sync + Fine-Tuning** (`±100ms` / `±500ms` nudges + permanent "Save to SRT" export).

## Installation

Download **`XPlayerVLC-v1.0.0.apk`** from the [Releases](../../releases) page and install it on your Android device (Android 8.0 / API 26+).

## Building from Source

```bash
./gradlew testDebugUnitTest assembleDebug
```
