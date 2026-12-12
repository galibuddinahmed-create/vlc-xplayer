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

Get the APK from the [latest release](https://github.com/galibuddinahmed-create/vlc-xplayer/releases/latest) for Android 8.0 or newer. Install over the existing version. Never uninstall, clear storage, or reset your phone to troubleshoot a vault that has no other copy.

## Protect your vault

1. Unlock **Vault** and open **Backup & recovery**. Choose **Set up automatic backup** and pick a dedicated folder using Android's folder picker. A local folder is still on the same phone. For device loss, use a separate drive or a folder that syncs off-device.
2. Save the recovery code separately in a password manager, then enter it to confirm. Anyone with the code and backup can read your files. Neither the PIN nor Velo can recreate a lost code on a new phone.
3. Keep Velo open until verification finishes. Check that the count includes every item. If you use sync, also check the remote copy. The app can verify a provider read, but cannot prove a cloud transfer finished.
4. New imports automatically create a verified copy when the folder is available. If a backup fails or is off, originals remain visible in their original location. Use **Back up & verify** after interruptions, storage changes or a disconnected drive. Keep enough space for both copies.
5. Before relying on the backup, test recovery on a separate device using a non-sensitive file. Leave the working installation intact.

### Recovery on another phone

Set up a new PIN in Velo 2.3.0 or later. Open **Vault > Backup & recovery > Recover from folder**. Select the folder directly containing the .velo files and enter its recovery code. No original Android key is required. Recovery re-encrypts media locally for normal vault playback, skips identical items, and preserves conflicting copies. Allow free space for the restored files plus temporary space for checking duplicates. Configure automatic backup separately after recovery.

**Trash and retention.** Local deletion moves media to encrypted trash until you explicitly erase it. Backups include trash items. Erasing or unhiding locally leaves separate backups in place. Recovering the folder may bring previously deleted items back into the vault. Changing folders creates a new code. Keep the old code for older copies. Backups contain media, metadata and available thumbnails, excluding player settings, history and external subtitles.

**Storage boundaries.** The Android system backup excludes device-bound vault data, the shared playback database and the preference file containing credentials. Keep your own encrypted copies. A local-only vault still depends on this installation and the Android Keystore. An unreadable source or a lost key cannot be repaired retroactively by enabling backup.

### Backup format

Each file starts with VBB1 and a random 32-byte salt. The recovery code contains 128 random bits and a short transcription checksum. HMAC-SHA-256 derives a per-file key from the secret and salt. AES-256-GCM authenticates a metadata frame and ordered 1 MiB media frames. The reader checks the authenticated size and exact end of stream. No plaintext media staging file is required.
