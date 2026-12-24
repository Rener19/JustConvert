import os
import subprocess
import sys
import tempfile
import time
import urllib.parse
import urllib.request
from subprocess import CREATE_NO_WINDOW

from pytubefix import YouTube
from pytubefix.contrib.playlist import Playlist

CLIENTS = (None, "ANDROID_VR", "IOS", "TV", "MWEB", "WEB")
_RETRY_HINTS = ("403", "429", "500", "502", "503", "504", "timeout", "timed out", "reset", "incomplete", "urlopen", "disconnected", "ssl")


class DownloadCancelled(Exception):
    """Raised when the user cancels an in-progress download or conversion."""


def _check_cancel(cancel_event):
    if cancel_event is not None and cancel_event.is_set():
        raise DownloadCancelled("Download cancelled by user.")


def is_playlist(url: str) -> bool:
    return "playlist?" in url or "/playlist" in url


def sanitize_title(title: str, max_len: int = 120) -> str:
    cleaned = "".join(c for c in title if c.isalnum() or c in " -_").strip(" .")
    if len(cleaned) > max_len:
        cleaned = cleaned[:max_len].rstrip(" .")
    return cleaned or "JustConvert_Output"


def unique_output_path(folder: str, title: str, ext: str, used: set[str]) -> str:
    """Return a Windows-safe unique output path inside folder, avoiding playlist overwrites."""
    max_name = max(24, min(120, 235 - len(folder) - len(ext)))
    base = sanitize_title(title, max_len=max_name)
    candidate = os.path.join(folder, f"{base}{ext}")
    n = 2
    while candidate.lower() in used:
        suffix = f" ({n})"
        candidate = os.path.join(folder, f"{base[: max_name - len(suffix)].rstrip()}{suffix}{ext}")
        n += 1
    used.add(candidate.lower())
    return candidate


def get_extension(file_type: int) -> str:
    if file_type == 0:
        return ".mp4"
    if file_type == 1:
        return ".mp3"
    raise ValueError("Invalid file type")


def format_file_size(num_bytes: int) -> str:
    for unit, limit in (("B", 1024), ("KB", 1024**2), ("MB", 1024**3)):
        if num_bytes < limit:
            val = num_bytes / (limit / 1024)
            return f"{int(val)} B" if unit == "B" else f"{val:.1f} {unit}"
    return f"{num_bytes / (1024**3):.2f} GB"


def format_duration(seconds: int | None) -> str:
    if not seconds or seconds <= 0:
        return ""
    h, rem = divmod(int(seconds), 3600)
    m, s = divmod(rem, 60)
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m}:{s:02d}"


def fetch_thumbnail_bytes(url: str | None, timeout: float = 8.0) -> bytes | None:
    if not url:
        return None
    try:
        parsed = urllib.parse.urlparse(url.strip())
        if parsed.scheme not in ("http", "https") or not parsed.netloc:
            return None
        req = urllib.request.Request(url.strip(), headers={"User-Agent": "Mozilla/5.0"})
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.read()
    except Exception:
        return None


def resource_path(relative_path: str) -> str:
    """Resolve asset path in both development and PyInstaller bundles."""
    base = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    return os.path.join(base, relative_path)


def fetch_youtube(url: str) -> YouTube:
    last_err = None
    for client in CLIENTS:
        try:
            yt = YouTube(url, client=client) if client else YouTube(url)
            _ = yt.title, yt.streams
            return yt
        except Exception as e:
            last_err = e
    raise last_err or ValueError("Could not retrieve video streams.")


def _parse_duration_str(text: str | None) -> int | None:
    if not text:
        return None
    parts = text.strip().split(":")
    if not (2 <= len(parts) <= 3) or not all(p.isdigit() for p in parts):
        return None
    total = 0
    for p in parts:
        total = total * 60 + int(p)
    return total if total > 0 else None


def _extract_initial_playlist_metadata(initial_data: dict) -> dict[str, dict]:
    """Extract {video_id: {title, duration, thumbnail_url}} from playlist initial_data in one pass."""
    meta: dict[str, dict] = {}

    def walk(obj):
        if isinstance(obj, dict):
            if "lockupViewModel" in obj and isinstance(obj["lockupViewModel"], dict):
                lvm = obj["lockupViewModel"]
                vid_id = (lvm.get("contentId") or "").strip()
                if vid_id and vid_id not in meta:
                    title = (
                        lvm.get("metadata", {})
                        .get("lockupMetadataViewModel", {})
                        .get("title", {})
                        .get("content", "")
                        .strip()
                    )
                    thumb_vm = lvm.get("contentImage", {}).get("thumbnailViewModel", {})
                    sources = thumb_vm.get("image", {}).get("sources") or []
                    thumb = sources[-1].get("url") if sources and isinstance(sources[-1], dict) else None
                    dur_text = None
                    for ov in thumb_vm.get("overlays") or []:
                        badges = ov.get("thumbnailBottomOverlayViewModel", {}).get("badges") or []
                        for b in badges:
                            t = b.get("thumbnailBadgeViewModel", {}).get("text", "")
                            if ":" in t:
                                dur_text = t
                                break
                        if dur_text:
                            break
                    meta[vid_id] = {
                        "title": title,
                        "duration": _parse_duration_str(dur_text),
                        "thumbnail_url": thumb or f"https://i.ytimg.com/vi/{vid_id}/hqdefault.jpg",
                    }
            elif "playlistVideoRenderer" in obj and isinstance(obj["playlistVideoRenderer"], dict):
                pvr = obj["playlistVideoRenderer"]
                vid_id = (pvr.get("videoId") or "").strip()
                if vid_id and vid_id not in meta:
                    runs = pvr.get("title", {}).get("runs") or []
                    title = "".join(r.get("text", "") for r in runs).strip() or pvr.get("title", {}).get("simpleText", "").strip()
                    dur_sec = pvr.get("lengthSeconds")
                    dur = int(dur_sec) if isinstance(dur_sec, (int, str)) and str(dur_sec).isdigit() else _parse_duration_str(pvr.get("lengthText", {}).get("simpleText"))
                    thumbs = pvr.get("thumbnail", {}).get("thumbnails") or []
                    thumb = thumbs[-1].get("url") if thumbs and isinstance(thumbs[-1], dict) else None
                    meta[vid_id] = {
                        "title": title,
                        "duration": dur,
                        "thumbnail_url": thumb or f"https://i.ytimg.com/vi/{vid_id}/hqdefault.jpg",
                    }
            for val in obj.values():
                walk(val)
        elif isinstance(obj, list):
            for val in obj:
                walk(val)

    try:
        walk(initial_data)
    except Exception:
        pass
    return meta


def _video_id_from_url(url: str) -> str:
    try:
        parsed = urllib.parse.urlparse(url)
        qs = urllib.parse.parse_qs(parsed.query)
        if "v" in qs and qs["v"]:
            return qs["v"][0]
        parts = [p for p in parsed.path.split("/") if p]
        if parts and parts[0] in ("shorts", "embed") and len(parts) > 1:
            return parts[1]
        if "youtu.be" in parsed.netloc and parts:
            return parts[0]
    except Exception:
        pass
    return ""


def fetch_playlist(url: str) -> tuple[Playlist, list[dict]]:
    pl = Playlist(url)
    urls = list(pl.video_urls)
    if not urls:
        raise ValueError("No videos found in this playlist, or the playlist is private.")
    _ = pl.title

    fast_meta = _extract_initial_playlist_metadata(getattr(pl, "initial_data", {}) or {})
    items: list[dict] = []
    for idx, v_url in enumerate(urls, start=1):
        vid_id = _video_id_from_url(v_url)
        info = fast_meta.get(vid_id)
        if info and info.get("title"):
            items.append({
                "url": v_url,
                "video_id": vid_id,
                "title": info["title"],
                "duration": info.get("duration"),
                "thumbnail_url": info.get("thumbnail_url") or (f"https://i.ytimg.com/vi/{vid_id}/hqdefault.jpg" if vid_id else None),
            })
        else:
            items.append({
                "url": v_url,
                "video_id": vid_id,
                "title": f"Video {idx}",
                "duration": None,
                "thumbnail_url": f"https://i.ytimg.com/vi/{vid_id}/hqdefault.jpg" if vid_id else None,
            })
    return pl, items


def extract_streams(yt: YouTube, kind: str) -> dict[str, int]:
    if kind == "video":
        streams = yt.streams.filter(only_video=True) or yt.streams.filter(type="video")
        return {f"{s.resolution}  {s.video_codec}": s.itag for s in streams}
    streams = yt.streams.filter(only_audio=True) or yt.streams.filter(type="audio")
    return {f"{s.abr}  {s.audio_codec}": s.itag for s in streams}


def _res_num(stream) -> int:
    try:
        return int((getattr(stream, "resolution", None) or "0p").replace("p", ""))
    except Exception:
        return 0


def pick_best_stream(yt: YouTube, kind: str, target_res: str | None = None, prefer_mp4: bool = False):
    if kind == "video":
        if target_res:
            match = yt.streams.filter(only_video=True, res=target_res).first()
            if match:
                return match
        if prefer_mp4:
            mp4s = list(yt.streams.filter(only_video=True, mime_type="video/mp4"))
            if mp4s:
                # Prefer highest resolution, breaking ties in favor of H.264 (avc1) for reliable MP4 copy-muxing
                mp4s.sort(key=lambda s: (_res_num(s), 1 if "avc1" in (getattr(s, "video_codec", "") or "").lower() else 0), reverse=True)
                return mp4s[0]
        vids = list(yt.streams.filter(only_video=True)) or list(yt.streams.filter(type="video"))
        if vids:
            vids.sort(key=_res_num, reverse=True)
            return vids[0]
        return yt.streams.get_highest_resolution(progressive=False)

    if prefer_mp4:
        mp4 = yt.streams.filter(only_audio=True, mime_type="audio/mp4").order_by("abr").desc().first()
        if mp4:
            return mp4
    return (
        yt.streams.filter(only_audio=True).order_by("abr").desc().first()
        or yt.streams.filter(type="audio").order_by("abr").desc().first()
    )


def _remove_files(paths: list[str]):
    for p in paths:
        if p and os.path.exists(p):
            try:
                os.remove(p)
            except OSError:
                pass


def _download_temp(stream, prefix: str) -> str:
    fname = f"jc_{prefix}_{os.getpid()}_{int(time.time() * 1000)}.tmp"
    out = os.path.join(tempfile.gettempdir(), fname)
    try:
        return stream.download(output_path=tempfile.gettempdir(), filename=fname)
    except Exception:
        _remove_files([out])
        raise


def _is_retryable(err: Exception) -> bool:
    msg = str(err).lower()
    return any(h in msg for h in _RETRY_HINTS)


def _download_with_fallback(yt: YouTube, itag: int, kind: str, prefix: str, on_prog, cancel_event=None) -> str:
    _check_cancel(cancel_event)
    stream = yt.streams.get_by_itag(itag)
    if not stream:
        raise ValueError(f"Selected {kind} stream is no longer available.")
    target_res = getattr(stream, "resolution", None)
    try:
        return _download_temp(stream, prefix)
    except DownloadCancelled:
        raise
    except Exception as e:
        if not _is_retryable(e):
            raise
        last_err = e

    url = getattr(yt, "watch_url", None) or f"https://www.youtube.com/watch?v={yt.video_id}"
    for client in CLIENTS[1:]:
        _check_cancel(cancel_event)
        time.sleep(0.6)
        _check_cancel(cancel_event)
        try:
            alt = YouTube(url, client=client, on_progress_callback=on_prog)
            s = alt.streams.get_by_itag(itag) or pick_best_stream(alt, kind, target_res=target_res, prefer_mp4=True)
            if s:
                return _download_temp(s, prefix)
        except DownloadCancelled:
            raise
        except Exception as retry_err:
            last_err = retry_err
    raise last_err


def _exec_ffmpeg_cancellable(cmd: list[str], cancel_event=None) -> int:
    _check_cancel(cancel_event)
    proc = subprocess.Popen(cmd, creationflags=CREATE_NO_WINDOW, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        while proc.poll() is None:
            if cancel_event is not None and cancel_event.is_set():
                proc.terminate()
                try:
                    proc.wait(timeout=2.0)
                except subprocess.TimeoutExpired:
                    proc.kill()
                raise DownloadCancelled("Download cancelled by user.")
            time.sleep(0.1)
        return proc.returncode
    except DownloadCancelled:
        raise
    except Exception:
        try:
            proc.kill()
        except Exception:
            pass
        raise


def _run_ffmpeg(cmd: list[str], err_msg: str, temp_files: list[str], output_path: str, fallback_cmd: list[str] | None = None, cancel_event=None):
    try:
        if _exec_ffmpeg_cancellable(cmd, cancel_event) != 0:
            if not fallback_cmd or _exec_ffmpeg_cancellable(fallback_cmd, cancel_event) != 0:
                raise RuntimeError(err_msg)
    except DownloadCancelled:
        _remove_files([output_path])
        raise
    finally:
        _remove_files(temp_files)


def download_and_convert(yt: YouTube, vid_itag: int, aud_itag: int, output_path: str, on_progress, on_status, cancel_event=None):
    """Download selected stream(s) and merge/convert with bundled ffmpeg.exe."""
    _check_cancel(cancel_event)
    ffmpeg = resource_path("ffmpeg.exe")
    if os.path.exists(output_path):
        os.remove(output_path)

    phase = [0.0, 1.0, "Downloading"]

    def prog_cb(stream, _chunk, remaining):
        _check_cancel(cancel_event)
        total = stream.filesize or 1
        pct = phase[0] + (max(0, total - remaining) / total) * 100.0 * phase[1]
        on_progress(pct, f"{phase[2]}  •  {int(min(99, pct))}%")

    yt.register_on_progress_callback(prog_cb)

    if vid_itag:
        if not yt.streams.get_by_itag(vid_itag) or not yt.streams.get_by_itag(aud_itag):
            raise ValueError("Selected video or audio stream is no longer available.")
        phase[:] = [0.0, 0.65, "Downloading video"]
        on_status(0, "Downloading video  •  0%")
        v_path = _download_with_fallback(yt, vid_itag, "video", "vid", prog_cb, cancel_event)

        _check_cancel(cancel_event)
        phase[:] = [65.0, 0.23, "Downloading audio"]
        on_status(65, "Downloading audio  •  65%")
        try:
            a_path = _download_with_fallback(yt, aud_itag, "audio", "aud", prog_cb, cancel_event)
        except Exception:
            _remove_files([v_path])
            raise

        _check_cancel(cancel_event)
        on_status(92, "Combining video & audio...")
        copy_cmd = [ffmpeg, "-y", "-i", v_path, "-i", a_path, "-c:v", "copy", "-c:a", "aac", "-movflags", "+faststart", "-strict", "experimental", output_path]
        reenc_cmd = [ffmpeg, "-y", "-i", v_path, "-i", a_path, "-c:v", "libx264", "-preset", "veryfast", "-crf", "20", "-c:a", "aac", "-movflags", "+faststart", output_path]
        _run_ffmpeg(copy_cmd, "FFmpeg failed while merging video and audio.", [v_path, a_path], output_path, fallback_cmd=reenc_cmd, cancel_event=cancel_event)
    else:
        if not yt.streams.get_by_itag(aud_itag):
            raise ValueError("Selected audio stream is no longer available.")
        phase[:] = [0.0, 0.75, "Downloading audio"]
        on_status(0, "Downloading audio  •  0%")
        raw = _download_with_fallback(yt, aud_itag, "audio", "raw_aud", prog_cb, cancel_event)

        _check_cancel(cancel_event)
        on_status(86, "Converting audio to MP3...")
        cmd = [ffmpeg, "-y", "-i", raw, "-vn", "-c:a", "libmp3lame", "-b:a", "320k", output_path]
        _run_ffmpeg(cmd, "FFmpeg failed while converting audio to MP3.", [raw], output_path, cancel_event=cancel_event)
