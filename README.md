# JustConvert

**JustConvert** is a lightweight, dark-themed YouTube video and playlist downloader with a built-in MP4/MP3 converter—available for **Windows Desktop** and **Android**.

[![Download for Windows](https://img.shields.io/badge/Download_Windows-JustConvert.exe-F27121?style=for-the-badge&logo=windows&logoColor=white&labelColor=0F6A91)](https://github.com/Rener19/JustConvert/raw/main/desktop/JustConvert.exe)
[![Download for Android](https://img.shields.io/badge/Download_Android-JustConvert.apk-4ADE80?style=for-the-badge&logo=android&logoColor=white&labelColor=0F6A91)](https://github.com/Rener19/JustConvert/raw/main/android/JustConvert.apk)

> This started as my **very first personal project** for my [Harvard CS50P Final Project](https://certificates.cs50.io/7b1610ec-ad37-46dd-9ce8-952b51d46de0.pdf?size=letter), and has since grown to include a native Android companion app.

---

## 📁 Repository Structure

```text
JustConvert/
├── desktop/                  # Windows desktop app (Python, Tkinter, Pytubefix, FFmpeg)
│   ├── app.py                # Main GUI entry point
│   ├── ui_widgets.py         # Custom dark widgets, dropdowns, checklist, & thumbnails
│   ├── downloader.py         # Stream fetching, fallback retries, & FFmpeg processing
│   ├── JustConvert.spec      # PyInstaller build configuration
│   ├── JustConvert.exe       # Pre-built standalone Windows executable
│   └── requirements.txt      # Python dependencies
└── android/                  # Native Android app (Kotlin, Jetpack Compose, Material 3)
    ├── app/                  # Application source, resources, & unit tests
    ├── JustConvert.apk       # Pre-built arm64-v8a release APK (~19.4 MB)
    └── gradlew(.bat)         # Gradle wrapper
```

---

## ✨ Features

### Shared Across Desktop & Android
- **Single Videos & Playlists:** Paste any YouTube video or playlist link to preview its thumbnail, channel, and duration before converting.
- **MP4 & 320 kbps MP3:** Pick exact available video and audio streams for MP4 merging, or convert audio streams to 320 kbps MP3.
- **Selective Playlist Downloads:** Playlists list all videos checked by default in a compact 5-row scrollable container—uncheck any videos to skip them, or use **Select all / Deselect all**.
- **Resilient Downloads:** Automatic retries, client fallback, and collision-safe filenames.

### Windows Desktop (`desktop/`)
- **Custom Dark Tkinter UI:** Anti-aliased rounded controls, 16:9 rounded video/playlist thumbnails, scrollable stream selectors, dark modal dialogs, and an **Open Folder** shortcut.
- **Standalone Executable:** Packaged via PyInstaller into `desktop/JustConvert.exe` with bundled `ffmpeg.exe`.

### Android Mobile (`android/`)
- **Native Kotlin + Jetpack Compose (Material 3):** Adaptive dark UI with bottom navigation on phones and a two-pane `NavigationRail` layout on landscape/tablets.
- **YouTube Share Sheet Integration:** Tap **Share → JustConvert** directly from the YouTube app to auto-fill and fetch links.
- **Background Foreground Service:** Live progress notification with a one-tap **Cancel** action; saves MP4 to `Movies/JustConvert` and MP3 to `Music/JustConvert` via `MediaStore`.
- **Downloads Manager Tab:** Play, share, long-press to multi-select (**Select all**, tap outside to deselect), and permanently delete single or multiple files from device storage with confirmation dialogs and toasts.
- **Lightweight Footprint (< 100 MB total):** Uses Android's built-in `MediaMuxer` for lossless MP4 merging and `MediaCodec` + pure-Java LAME (`jump3r`) for 320 kbps MP3 conversion (no bulky bundled FFmpeg), plus automatic `yt-dlp` updates via `youtubedl-android`.

---

## 🖥️ Windows Desktop Usage & Build

### Quick Start
Download and run [`desktop/JustConvert.exe`](https://github.com/Rener19/JustConvert/raw/main/desktop/JustConvert.exe) directly—no Python installation required.

### Running from Source
```powershell
cd desktop
python -m venv .venv
.\.venv\Scripts\activate
pip install -r requirements.txt
python app.py
```

### Packaging Executable
```powershell
cd desktop
pyinstaller --noconfirm JustConvert.spec
```

---

## 📱 Android Usage & Build

### Installing the APK
1. Download [`android/JustConvert.apk`](https://github.com/Rener19/JustConvert/raw/main/android/JustConvert.apk) (`arm64-v8a`, ~19.4 MB) onto your Android 8.0+ phone and install it (allow installing from unknown sources if prompted).
2. Paste a link inside **JustConvert** or tap **Share → JustConvert** from the YouTube app.

### Building from Source
Requires **JDK 17** and the **Android SDK** (`compileSdk 36`, `minSdk 26`):
```powershell
cd android
.\gradlew.bat testDebugUnitTest assembleRelease
```
Release APKs are output to `android/app/build/outputs/apk/release/` (split by ABI: `arm64-v8a` and `x86_64`).

---

## 🛠️ Tech Stack

| Platform | Technologies |
|---|---|
| **Desktop** | Python 3.10+, Tkinter, Pillow, [Pytubefix](https://github.com/JuanBindez/pytubefix), [FFmpeg](https://ffmpeg.org/), [PyInstaller](https://pyinstaller.org/) |
| **Android** | Kotlin, Jetpack Compose (Material 3), Coil, [youtubedl-android](https://github.com/junkfood02/youtubedl-android) (`yt-dlp` + QuickJS), Android `MediaMuxer` & `MediaCodec`, [jump3r](https://github.com/Sciss/jump3r) |

---

## 📜 License

This project was created for educational purposes. Please use it responsibly and respect YouTube's Terms of Service.
