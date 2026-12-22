# JustConvert 

**JustConvert** is a simple, lightweight, and user-friendly YouTube video and playlist downloader with a built-in converter. It allows you to easily grab your favorite content in either high-quality video (MP4) or audio-only (MP3) formats.

[![Download JustConvert.exe](https://img.shields.io/badge/Download-JustConvert.exe-F27121?style=for-the-badge&logo=windows&logoColor=white&labelColor=0F6A91)](https://github.com/Rener19/JustConvert/raw/main/JustConvert.exe)
 
> This is my **very first personal project**! I built this as my project for my [Harvard CS50P Final Project](https://certificates.cs50.io/7b1610ec-ad37-46dd-9ce8-952b51d46de0.pdf?size=letter)

---

## ✨ Features

- **Video & Playlist Support:** Download individual videos or entire YouTube playlists.
- **MP4 & MP3 Formats:** Choose the exact available video/audio streams for MP4, or convert audio streams to 320 kbps MP3.
- **Modern Dark UI:** Custom dark Tkinter interface with anti-aliased controls, scrollable stream selectors, dark modal dialogs, and an **Open Folder** shortcut.
- **Asynchronous & Resilient Downloads:** Multi-threaded fetching/downloading keeps the GUI responsive, with automatic client fallback, playlist retry passes, and collision-safe filenames.

---

## 🛠️ Built With

- **[Python](https://www.python.org/):** Core application (`app.py`, `ui_widgets.py`, `downloader.py`).
- **[Tkinter](https://docs.python.org/3/library/tkinter.html):** Custom dark desktop interface with zero extra GUI dependencies.
- **[Pytubefix](https://github.com/JuanBindez/pytubefix):** YouTube stream fetching and downloading.
- **[FFmpeg](https://ffmpeg.org/):** Merging video/audio streams and converting audio to MP3.
- **[PyInstaller](https://pyinstaller.org/):** Packaging into a standalone Windows executable (`JustConvert.exe`).

---

## 📖 How to Use

1. **Enter URL:** Paste a YouTube video or playlist link into the input bar and click **Fetch** (or press `Enter`).
2. **Choose Format:** Toggle between **MP4** and **MP3**.
3. **Select Quality:** Pick your preferred video and audio streams from the dropdown menus. *(Playlists automatically use the highest available quality.)*
4. **Download:** Click **Download** and choose your output file or destination folder.
5. **Open or Reset:** Follow live progress on the progress bar — once finished, click **Open Folder** to jump straight to your file, or click **Reset** for another link.

### Running from Source

```powershell
python -m venv .venv
.\.venv\Scripts\activate
pip install -r requirements.txt
python app.py
```

---

## 📜 License

This project was created for educational purposes. Please use it responsibly and respect YouTube's Terms of Service.
