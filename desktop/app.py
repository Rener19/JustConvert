import ctypes
import os
import subprocess
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from tkinter import END, Canvas, Entry, PhotoImage, Tk, filedialog

from downloader import (
    DownloadCancelled,
    download_and_convert,
    extract_streams,
    fetch_playlist,
    fetch_thumbnail_bytes,
    fetch_youtube,
    format_duration,
    format_file_size,
    get_extension,
    is_playlist,
    pick_best_stream,
    resource_path,
    sanitize_title,
    unique_output_path,
)
from ui_widgets import (
    COLORS,
    FONT_FAMILY,
    DarkDialog,
    DarkDropdown,
    GradientProgressBar,
    PlaylistChecklist,
    SegmentedControl,
    StyledButton,
    apply_taskbar_style,
    draw_box,
    get_hwnd,
    load_ico_frame,
    make_badge_photo,
    make_draggable,
    make_icon_btn,
    make_thumbnail_photo,
    truncate_text,
)

if sys.platform == "win32":
    try:
        ctypes.windll.shcore.SetProcessDpiAwareness(1)
    except Exception:
        try:
            ctypes.windll.user32.SetProcessDPIAware()
        except Exception:
            pass


class JustConvertApp:
    WINDOW_W = 560
    IDLE_H = 384
    VIDEO_H = 476
    PLAYLIST_H = 664
    PLACEHOLDER = "Paste YouTube video or playlist URL here..."

    def __init__(self):
        self.root = Tk()
        self.root.title("JustConvert")
        self.root.configure(bg=COLORS["bg"])
        self.root.overrideredirect(True)
        self.root.resizable(False, False)

        self._cur_h = self.IDLE_H
        px = (self.root.winfo_screenwidth() - self.WINDOW_W) // 2
        py = (self.root.winfo_screenheight() - self.IDLE_H) // 2
        self.root.geometry(f"{self.WINDOW_W}x{self.IDLE_H}+{px}+{py}")

        self._icon = self._header_logo = self._thumb_photo = None
        try:
            self._icon = PhotoImage(file=resource_path("JustConvert.png"))
            self.root.iconphoto(True, self._icon)
        except Exception:
            pass
        self._header_logo = load_ico_frame(resource_path("JustConvert.ico"), 32)
        if not self._header_logo and self._icon:
            self._header_logo = self._icon.subsample(max(1, round(self._icon.width() / 32)))

        self.is_processing = self.is_downloading = self.is_completed = self.app_closed = False
        self._cancel_event = threading.Event()
        self.current_yt = self.current_playlist = self.vidtag = self.audtag = None
        self.current_playlist_items: list[dict] = []
        self.mp4_options: dict[str, int] = {}
        self.mp3_options: dict[str, int] = {}
        self.last_output_path: str | None = None
        self.last_output_is_folder = False
        self._has_placeholder = True
        self._fetch_seq = 0
        self._layout_mode = "idle"

        self._build_ui()
        self.root.after(10, lambda: apply_taskbar_style(self.root))
        self.root.protocol("WM_DELETE_WINDOW", self._on_closing)

    # -----------------------------------------------------------------------
    # UI Construction
    # -----------------------------------------------------------------------
    def _build_ui(self):
        pad_x, content_w = 24, self.WINDOW_W - 48
        self.outer = Canvas(
            self.root, width=self.WINDOW_W, height=self.IDLE_H,
            bg=COLORS["bg"], highlightthickness=1, highlightbackground=COLORS["border"], bd=0,
        )
        self.outer.place(x=0, y=0, width=self.WINDOW_W, height=self.IDLE_H)
        self.outer.bind("<ButtonPress-1>", lambda _e: self.outer.focus_set())

        # Header
        self.titlebar = Canvas(self.outer, width=self.WINDOW_W - 2, height=48, bg=COLORS["bg"], highlightthickness=0, bd=0)
        self.titlebar.place(x=1, y=1)
        if self._header_logo:
            self.titlebar.create_image(34, 24, image=self._header_logo)
        self.titlebar.create_text(58, 24, text="JustConvert", anchor="w", fill=COLORS["text"], font=(FONT_FAMILY, 11, "bold"))
        make_icon_btn(self.titlebar, self.WINDOW_W - 76, 10, "—", COLORS["surface_hover"], self._on_minimize)
        make_icon_btn(self.titlebar, self.WINDOW_W - 40, 10, "✕", COLORS["close_hover"], self._on_closing)
        make_draggable(self.titlebar, self.root)
        self.outer.create_line(1, 50, self.WINDOW_W - 1, 50, fill=COLORS["divider"], width=1)

        # Row 1: URL Bar + Fetch + Reset
        input_y, reset_w, gap, input_h = 66, 72, 10, 44
        input_w = content_w - reset_w - gap

        self.url_box_canvas = Canvas(self.outer, width=input_w, height=input_h, bg=COLORS["bg"], highlightthickness=0, bd=0, cursor="xterm")
        self.url_box_canvas.place(x=pad_x, y=input_y)
        self._draw_url_border(False)
        self.url_box_canvas.bind("<ButtonPress-1>", lambda _e: self._activate_entry(move_end=True))

        self.url_entry = Entry(
            self.url_box_canvas, bg=COLORS["surface"], fg=COLORS["text_muted"], insertbackground=COLORS["text"],
            disabledbackground=COLORS["surface"], disabledforeground=COLORS["text_muted"],
            selectbackground=COLORS["grad_start"], selectforeground="#FFFFFF", relief="flat", bd=0,
            highlightthickness=0, font=(FONT_FAMILY, 10),
        )
        self.url_entry.insert(0, self.PLACEHOLDER)
        self.url_entry.place(x=13, y=11, width=input_w - 108, height=22)
        self.url_entry.bind("<ButtonPress-1>", lambda _e: self._activate_entry())
        self.url_entry.bind("<FocusIn>", lambda _e: self._activate_entry(force_os=False))
        self.url_entry.bind("<FocusOut>", self._on_url_blur)
        self.url_entry.bind("<KeyPress>", self._on_url_key)
        self.url_entry.bind("<<Paste>>", self._on_url_paste)
        self.url_entry.bind("<Control-a>", self._on_select_all)
        self.url_entry.bind("<Control-A>", self._on_select_all)
        self.url_entry.bind("<Return>", lambda _e: self._on_fetch_click())

        self.fetch_btn = StyledButton(self.url_box_canvas, "Fetch", 78, 30, 7, "gradient", self._on_fetch_click, COLORS["surface"])
        self.fetch_btn.place(x=input_w - 85, y=7)
        self.reset_btn = StyledButton(self.outer, "Reset", reset_w, input_h, 9, "secondary", self._on_reset_click)
        self.reset_btn.place(x=pad_x + input_w + gap, y=input_y)

        # Row 2: Format + Download
        row2_y = 126
        self.outer.create_text(pad_x, row2_y + 16, text="Format", anchor="w", fill=COLORS["text_secondary"], font=(FONT_FAMILY, 9))
        self.format_toggle = SegmentedControl(self.outer, ["MP4", "MP3"], "MP4", 126, 32, self._on_format_change)
        self.format_toggle.place(x=pad_x + 54, y=row2_y)
        self.download_btn = StyledButton(self.outer, "Download", 136, 32, 8, "gradient", self._on_download_click)
        self.download_btn.place(x=self.WINDOW_W - pad_x - 136, y=row2_y)
        self.download_btn.set_disabled(True)
        self.media_title_id = self.outer.create_text(
            pad_x, 176,
            text="Ready  •  Paste a YouTube video or playlist URL and click Fetch",
            anchor="w", fill=COLORS["text_muted"], font=(FONT_FAMILY, 8),
        )

        # Media Preview Card (shown in video & playlist modes with 16:9 thumbnail)
        self.preview_card = Canvas(self.outer, width=content_w, height=86, bg=COLORS["bg"], highlightthickness=0, bd=0)

        # Idle / Single-Video Stream Panel
        self.stream_panel = Canvas(self.outer, width=content_w, height=66, bg=COLORS["bg"], highlightthickness=0, bd=0)
        draw_box(self.stream_panel, 0, 0, content_w, 66, 9, fill=COLORS["surface_dark"], border=COLORS["border"])
        self.panel_hint_id = self.stream_panel.create_text(
            content_w / 2, 33,
            text="Available video & audio streams will appear here after fetching",
            fill=COLORS["text_muted"], font=(FONT_FAMILY, 9),
        )
        self.vid_label_id = self.stream_panel.create_text(14, 15, text="", anchor="w", fill=COLORS["text_secondary"], font=(FONT_FAMILY, 8))
        self.aud_label_id = self.stream_panel.create_text(266, 15, text="", anchor="w", fill=COLORS["text_secondary"], font=(FONT_FAMILY, 8))

        self.vid_dropdown = DarkDropdown(self.stream_panel, 236, 30, "Video stream...", lambda c: setattr(self, "vidtag", self.mp4_options.get(c)))
        self.aud_dropdown = DarkDropdown(self.stream_panel, 232, 30, "Audio stream...", lambda c: setattr(self, "audtag", self.mp3_options.get(c)))
        self.aud_only_dropdown = DarkDropdown(self.stream_panel, content_w - 28, 30, "Audio stream...", lambda c: setattr(self, "audtag", self.mp3_options.get(c)))

        # Playlist Checkable Video List (capped to 5 visible rows with per-video thumbnails & scrollbar)
        self.playlist_checklist = PlaylistChecklist(self.outer, content_w, 260, on_change=self._on_playlist_selection_change)

        # Bottom Progress & Output Section (self-contained canvas moved smoothly on resize)
        self.bottom_bar = Canvas(self.outer, width=content_w, height=100, bg=COLORS["bg"], highlightthickness=0, bd=0)
        self.bottom_bar.create_line(0, 2, content_w, 2, fill=COLORS["divider"], width=1)
        self.status_text_id = self.bottom_bar.create_text(0, 24, text="Ready  •  0%", anchor="w", fill=COLORS["text"], font=(FONT_FAMILY, 9))
        self.pl_counter_id = self.bottom_bar.create_text(content_w, 24, text="", anchor="e", fill=COLORS["text_secondary"], font=(FONT_FAMILY, 8))

        self.progress_bar = GradientProgressBar(self.bottom_bar, 362, 10)
        self.progress_bar.place(x=0, y=46)
        self._check_icon = make_badge_photo(18, "check", bg_hex=None, fg_hex=COLORS["success"])
        self.check_icon_id = self.bottom_bar.create_image(381, 51, image=self._check_icon, state="hidden")

        self.open_folder_btn = StyledButton(self.bottom_bar, "Open Folder", 106, 32, 7, "secondary", self._on_open_folder)
        self.open_folder_btn.place(x=content_w - 106, y=35)
        self.open_folder_btn.set_disabled(True)
        self.cancel_btn = StyledButton(self.bottom_bar, "Cancel", 106, 32, 7, "danger", self._on_cancel_download)
        self.file_info_text_id = self.bottom_bar.create_text(
            0, 72, text="MP4 merges video + audio  •  MP3 converts at 320 kbps",
            anchor="w", fill=COLORS["text_muted"], font=(FONT_FAMILY, 8),
        )

        self._set_layout_mode("idle")

    def _set_layout_mode(self, mode: str):
        pad_x = 24
        self._layout_mode = mode
        self.preview_card.place_forget()
        self.stream_panel.place_forget()
        self.playlist_checklist.place_forget()

        if mode == "video":
            target_h = self.VIDEO_H
            self.outer.itemconfigure(self.media_title_id, state="hidden")
            self.preview_card.place(x=pad_x, y=172)
            self.stream_panel.place(x=pad_x, y=270)
            bottom_y = 354
        elif mode == "playlist":
            target_h = self.PLAYLIST_H
            self.outer.itemconfigure(self.media_title_id, state="hidden")
            self.preview_card.place(x=pad_x, y=172)
            self.playlist_checklist.place(x=pad_x, y=270)
            bottom_y = 544
        else:
            target_h = self.IDLE_H
            self.outer.itemconfigure(self.media_title_id, state="normal")
            self.stream_panel.place(x=pad_x, y=194)
            bottom_y = 276

        self.bottom_bar.place(x=pad_x, y=bottom_y)
        if target_h != self._cur_h:
            self._cur_h = target_h
            self.outer.configure(height=target_h)
            self.outer.place(x=0, y=0, width=self.WINDOW_W, height=target_h)
            x, y = self.root.winfo_x(), self.root.winfo_y()
            max_y = max(12, self.root.winfo_screenheight() - target_h - 48)
            self.root.geometry(f"{self.WINDOW_W}x{target_h}+{x}+{min(y, max_y)}")

    def _render_preview_card(self, title: str, subtitle: str, badge_text: str, thumb_photo: PhotoImage | None = None):
        c = self.preview_card
        w, h = int(c["width"]), int(c["height"])
        c.delete("all")
        draw_box(c, 0, 0, w, h, 10, fill=COLORS["surface"], border=COLORS["border"])

        tx, ty, tw, th = 8, 8, 124, 70
        if thumb_photo is not None:
            self._thumb_photo = thumb_photo
            c.create_image(tx, ty, anchor="nw", image=thumb_photo)
        else:
            draw_box(c, tx, ty, tw, th, 7, fill=COLORS["surface_active"], border=COLORS["border"])
            c.create_text(tx + tw / 2, ty + th / 2, text="▶", fill=COLORS["text_muted"], font=(FONT_FAMILY, 13))

        if badge_text:
            bw = max(36, len(badge_text) * 6 + 14)
            bx, by = tx + tw - bw - 5, ty + th - 21
            draw_box(c, bx, by, bw, 17, 4, fill="#0D1218")
            c.create_text(bx + bw / 2, by + 8.5, text=badge_text, fill="#FFFFFF", font=(FONT_FAMILY, 7, "bold"))

        text_x = tx + tw + 14
        text_w = w - text_x - 14
        c.create_text(
            text_x, 14, text=truncate_text(title or "Untitled", 82),
            anchor="nw", width=text_w, fill=COLORS["text"], font=(FONT_FAMILY, 9, "bold"),
        )
        if subtitle:
            c.create_text(
                text_x, 58, text=truncate_text(subtitle, 62),
                anchor="nw", fill=COLORS["text_secondary"], font=(FONT_FAMILY, 8),
            )

    def _load_thumbnail_async(self, thumb_url: str | None, seq: int, title: str, subtitle: str, badge_text: str):
        if not thumb_url:
            return

        def worker():
            raw = fetch_thumbnail_bytes(thumb_url)
            if not raw or seq != self._fetch_seq or self.app_closed:
                return
            self._ui(lambda: self._apply_thumbnail(raw, seq, title, subtitle, badge_text))

        threading.Thread(target=worker, daemon=True).start()

    def _apply_thumbnail(self, raw: bytes, seq: int, title: str, subtitle: str, badge_text: str):
        if seq != self._fetch_seq or self._layout_mode == "idle":
            return
        photo = make_thumbnail_photo(raw, 124, 70, radius=7)
        if photo is not None:
            self._render_preview_card(title, subtitle, badge_text, thumb_photo=photo)

    # -----------------------------------------------------------------------
    # UI & Input Helpers
    # -----------------------------------------------------------------------
    def _draw_url_border(self, focused: bool):
        self.url_box_canvas.delete("box")
        w, h = int(self.url_box_canvas["width"]), int(self.url_box_canvas["height"])
        draw_box(self.url_box_canvas, 1, 1, w - 2, h - 2, 9, fill=COLORS["surface"], border=COLORS["border_focus"] if focused else COLORS["border_strong"], tag="box")
        self.url_box_canvas.tag_lower("box")

    def _ui(self, fn):
        if not self.app_closed:
            try:
                if self.root.winfo_exists():
                    self.root.after(0, fn)
            except Exception:
                pass

    def _set_text(self, canvas: Canvas, item_id: int, text: str, color: str | None = None):
        canvas.itemconfigure(item_id, **({"text": text} if color is None else {"text": text, "fill": color}))

    def _set_status(self, text: str, color: str | None = None):
        self._set_text(self.bottom_bar, self.status_text_id, text, color)

    def _set_file_info(self, text: str, color: str | None = None):
        self._set_text(self.bottom_bar, self.file_info_text_id, text, color)

    def _set_pl_counter(self, text: str):
        self._set_text(self.bottom_bar, self.pl_counter_id, text)

    def _set_checkmark(self, visible: bool):
        self.bottom_bar.itemconfigure(self.check_icon_id, state="normal" if visible else "hidden")

    def _file_type(self) -> int:
        return 0 if self.format_toggle.value == "MP4" else 1

    def _get_url(self) -> str:
        val = "" if self._has_placeholder else self.url_entry.get().strip()
        return "" if val == self.PLACEHOLDER else val

    def _activate_entry(self, force_os=True, move_end=False):
        if str(self.url_entry["state"]) != "normal":
            return
        if force_os and self.root.focus_get() != self.url_entry:
            self.root.focus_force()
            self.url_entry.focus_set()
        self._draw_url_border(True)
        if self._has_placeholder:
            self.url_entry.delete(0, END)
            self.url_entry.configure(fg=COLORS["text"])
            self._has_placeholder = False
        if move_end:
            self.url_entry.icursor(END)

    def _on_url_blur(self, _e):
        self._draw_url_border(False)
        if str(self.url_entry["state"]) == "normal" and not self.url_entry.get().strip():
            self.url_entry.delete(0, END)
            self.url_entry.insert(0, self.PLACEHOLDER)
            self.url_entry.configure(fg=COLORS["text_muted"])
            self._has_placeholder = True

    def _on_url_key(self, e):
        if self._has_placeholder and str(self.url_entry["state"]) == "normal" and (e.char or (e.state & 0x4 and e.keysym.lower() == "v")):
            self._activate_entry(force_os=False)

    def _on_url_paste(self, _e):
        if str(self.url_entry["state"]) != "normal":
            return "break"
        self._activate_entry(force_os=False)

    def _on_select_all(self, _e):
        if str(self.url_entry["state"]) == "normal" and not self._has_placeholder:
            self.url_entry.select_range(0, END)
            self.url_entry.icursor(END)
        return "break"

    def _hide_streams(self):
        for dd in (self.vid_dropdown, self.aud_dropdown, self.aud_only_dropdown):
            dd.place_forget()
        self._set_text(self.stream_panel, self.vid_label_id, "")
        self._set_text(self.stream_panel, self.aud_label_id, "")

    def _on_minimize(self):
        if sys.platform == "win32":
            try:
                ctypes.windll.user32.ShowWindow(get_hwnd(self.root), 6)
                return
            except Exception:
                pass
        self.root.iconify()

    def _on_closing(self):
        if self.is_downloading and not DarkDialog.confirm(self.root, "Confirm Exit", "A download is still in progress.\nAre you sure you want to close the app?"):
            return
        self._cancel_event.set()
        self.app_closed = True
        try:
            self.root.quit()
            self.root.destroy()
        except Exception:
            pass
        sys.exit(0)

    def _on_format_change(self, _fmt: str):
        if not self.is_downloading and not self.is_completed:
            if self.current_yt:
                self._display_streams(self.current_yt, self._file_type(), reload_thumb=False)
            elif self.current_playlist:
                self._refresh_playlist_header()

    def _on_playlist_selection_change(self, selected: int, total: int):
        if self.is_downloading or self.is_completed:
            return
        self.download_btn.set_disabled(selected == 0)
        fmt = self.format_toggle.value
        self.download_btn.set_text(f"Download ({selected})" if selected > 0 else "Select videos")
        self._set_pl_counter(f"{selected} / {total} selected")
        self._set_status(
            f"Ready to download {selected} {fmt}{'s' if selected != 1 else ''}  •  0%" if selected > 0 else "Select at least one video to download",
            COLORS["text"] if selected > 0 else COLORS["text_muted"],
        )

    def _on_reset_click(self):
        if self.is_downloading:
            DarkDialog.show(self.root, "Download in Progress", "A video/playlist is currently downloading. Please wait for it to finish.")
            return
        self._reset_ui(clear_url=True)

    def _reset_ui(self, clear_url=True, keep_last_result=False):
        self._fetch_seq += 1
        DarkDropdown.close_active()
        self._hide_streams()
        self._thumb_photo = None
        self._set_text(self.stream_panel, self.panel_hint_id, "Available video & audio streams will appear here after fetching", COLORS["text_muted"])
        self.current_yt = self.current_playlist = self.vidtag = self.audtag = None
        self.current_playlist_items, self.is_processing, self.is_completed = [], False, False
        self.mp4_options.clear()
        self.mp3_options.clear()
        self.playlist_checklist.set_disabled(False)
        for dd in (self.vid_dropdown, self.aud_dropdown, self.aud_only_dropdown):
            dd.set_disabled(False)
        self._set_layout_mode("idle")

        self.outer.focus_set()
        self._draw_url_border(False)
        self.url_box_canvas.configure(cursor="xterm")
        self.url_entry.configure(state="normal")
        if clear_url:
            self.url_entry.delete(0, END)
            self.url_entry.insert(0, self.PLACEHOLDER)
            self.url_entry.configure(fg=COLORS["text_muted"])
            self._has_placeholder = True

        self.fetch_btn.set_disabled(False)
        self.fetch_btn.set_text("Fetch")
        self.format_toggle.set_disabled(False)
        self.download_btn.set_disabled(True)
        self.download_btn.set_text("Download")
        self.reset_btn.set_disabled(False)
        self._set_text(self.outer, self.media_title_id, "Ready  •  Paste a YouTube video or playlist URL and click Fetch", COLORS["text_muted"])
        self._set_pl_counter("")
        if not keep_last_result:
            self.progress_bar.set_progress(0)
            self._set_status("Ready  •  0%", COLORS["text"])
            self._set_checkmark(False)
            self._set_file_info("MP4 merges video + audio  •  MP3 converts at 320 kbps", COLORS["text_muted"])

    def _on_open_folder(self):
        if not self.last_output_path:
            return
        try:
            if self.last_output_is_folder and os.path.isdir(self.last_output_path):
                os.startfile(self.last_output_path)
            elif os.path.isfile(self.last_output_path):
                subprocess.Popen(["explorer", "/select,", os.path.normpath(self.last_output_path)])
            elif os.path.isdir(os.path.dirname(self.last_output_path)):
                os.startfile(os.path.dirname(self.last_output_path))
        except Exception as e:
            DarkDialog.show(self.root, "Error", f"Could not open folder:\n{e}", kind="error")

    # -----------------------------------------------------------------------
    # Step 1: Fetch Video or Playlist
    # -----------------------------------------------------------------------
    def _on_fetch_click(self):
        if self.app_closed:
            return
        if self.is_downloading:
            DarkDialog.show(self.root, "Download in Progress", "A download is currently in progress. Please wait for it to finish.")
            return
        if self.is_processing:
            DarkDialog.show(self.root, "Already Loaded", "A video or playlist is currently loaded. Click Reset first.")
            return
        url = self._get_url()
        if not url:
            DarkDialog.show(self.root, "Missing URL", "Please enter a YouTube video or playlist URL.", kind="warning")
            return

        self._fetch_seq += 1
        seq = self._fetch_seq
        self.is_processing = True
        self.fetch_btn.set_disabled(True)
        self.fetch_btn.set_text("Fetching...")
        self.download_btn.set_disabled(True)
        self.outer.focus_set()
        self._draw_url_border(False)
        self.url_box_canvas.configure(cursor="arrow")
        self.url_entry.configure(state="disabled")
        self._hide_streams()
        self._set_layout_mode("idle")
        self._set_text(self.stream_panel, self.panel_hint_id, "Fetching streams & thumbnails from YouTube...", COLORS["text_secondary"])
        self._set_text(self.outer, self.media_title_id, "Connecting to YouTube...", COLORS["text_secondary"])
        self._set_status("Fetching media info...", COLORS["text"])
        self._set_checkmark(False)
        self.progress_bar.set_progress(0)

        threading.Thread(target=self._fetch_bg, args=(url, self._file_type(), seq), daemon=True).start()

    def _fetch_bg(self, url: str, file_type: int, seq: int):
        try:
            if is_playlist(url):
                pl, items = fetch_playlist(url)
                for it in items:
                    it["duration_str"] = format_duration(it.get("duration"))
                self._ui(lambda: self._setup_playlist_ui(pl, items, seq) if seq == self._fetch_seq else None)
            else:
                yt = fetch_youtube(url)
                self._ui(lambda: self._display_streams(yt, file_type, seq=seq) if seq == self._fetch_seq else None)
        except Exception as e:
            err = str(e)
            self._ui(lambda: self._on_fetch_err(seq, err))

    def _on_fetch_err(self, seq: int, err: str):
        if seq != self._fetch_seq:
            return
        self._reset_ui(clear_url=False)
        self._set_status("Failed to fetch URL", COLORS["error"])
        self._set_file_info(truncate_text(err, 72), COLORS["error"])
        DarkDialog.show(self.root, "Error", f"Failed to process URL:\n{err}", kind="error")

    def _refresh_playlist_header(self):
        if not self.current_playlist:
            return
        title = self.current_playlist.title or "YouTube Playlist"
        owner = getattr(self.current_playlist, "owner", None) or "YouTube"
        total = len(self.current_playlist_items)
        subtitle = f"{owner}  •  Playlist ({total} videos)  •  Auto highest {self.format_toggle.value}"
        self._render_preview_card(title, subtitle, f"{total} videos", thumb_photo=self._thumb_photo)
        sel = self.playlist_checklist.selected_count()
        self._on_playlist_selection_change(sel, total)

    def _setup_playlist_ui(self, pl, items: list[dict], seq: int):
        self._hide_streams()
        self.current_yt, self.current_playlist, self.current_playlist_items = None, pl, items
        self._thumb_photo = None
        self._set_layout_mode("playlist")

        title = pl.title or "YouTube Playlist"
        owner = getattr(pl, "owner", None) or "YouTube"
        total = len(items)
        subtitle = f"{owner}  •  Playlist ({total} videos)  •  Auto highest {self.format_toggle.value}"
        badge = f"{total} videos"
        self._render_preview_card(title, subtitle, badge, thumb_photo=None)

        cover_url = next((it.get("thumbnail_url") for it in items if it.get("thumbnail_url")), None)
        self._load_thumbnail_async(cover_url, seq, title, subtitle, badge)

        self.playlist_checklist.set_disabled(False)
        self.playlist_checklist.set_items(items)
        self._load_playlist_item_thumbnails_async(items, seq)
        self.fetch_btn.set_disabled(True)
        self.fetch_btn.set_text("Loaded")

    def _load_playlist_item_thumbnails_async(self, items: list[dict], seq: int):
        def fetch_one(idx: int, item: dict):
            if seq != self._fetch_seq or self.app_closed:
                return
            vid_id = item.get("video_id") or ""
            url = f"https://i.ytimg.com/vi/{vid_id}/mqdefault.jpg" if vid_id else item.get("thumbnail_url")
            raw = fetch_thumbnail_bytes(url, timeout=6.0)
            if not raw and url != item.get("thumbnail_url"):
                raw = fetch_thumbnail_bytes(item.get("thumbnail_url"), timeout=6.0)
            if not raw or seq != self._fetch_seq or self.app_closed:
                return
            self._ui(lambda i=idx, data=raw: self._apply_playlist_item_thumb(i, data, seq))

        def runner():
            with ThreadPoolExecutor(max_workers=6) as pool:
                for idx, item in enumerate(items):
                    if seq != self._fetch_seq or self.app_closed:
                        break
                    pool.submit(fetch_one, idx, item)

        threading.Thread(target=runner, daemon=True).start()

    def _apply_playlist_item_thumb(self, idx: int, raw: bytes, seq: int):
        if seq != self._fetch_seq or self._layout_mode != "playlist":
            return
        w, h = PlaylistChecklist.THUMB_W, PlaylistChecklist.THUMB_H
        normal = make_thumbnail_photo(raw, w, h, radius=5, dim=False)
        dimmed = make_thumbnail_photo(raw, w, h, radius=5, dim=True)
        if normal is not None and dimmed is not None:
            self.playlist_checklist.set_item_thumbnail(idx, normal, dimmed)

    def _display_streams(self, yt, file_type: int, seq: int | None = None, reload_thumb: bool = True):
        self._hide_streams()
        self.current_yt, self.current_playlist, self.current_playlist_items = yt, None, []
        self.vidtag = self.audtag = None

        self.mp3_options = extract_streams(yt, "audio")
        self.mp4_options = extract_streams(yt, "video") if file_type == 0 else {}

        if (file_type == 0 and (not self.mp4_options or not self.mp3_options)) or (file_type == 1 and not self.mp3_options):
            DarkDialog.show(self.root, "No Streams Found", f"No compatible {'video/audio' if file_type == 0 else 'audio'} streams were found.", kind="error")
            self._reset_ui(clear_url=False)
            return

        self._set_layout_mode("video")
        title = yt.title or "Untitled Video"
        author = getattr(yt, "author", None) or "YouTube"
        dur_str = format_duration(getattr(yt, "length", None))
        subtitle = f"{author}  •  {dur_str}" if dur_str else author
        if reload_thumb:
            self._thumb_photo = None
            self._render_preview_card(title, subtitle, dur_str, thumb_photo=None)
            self._load_thumbnail_async(getattr(yt, "thumbnail_url", None), seq if seq is not None else self._fetch_seq, title, subtitle, dur_str)
        else:
            self._render_preview_card(title, subtitle, dur_str, thumb_photo=self._thumb_photo)

        self._set_text(self.stream_panel, self.panel_hint_id, "")
        aud_keys = list(self.mp3_options)
        if file_type == 0:
            vid_keys = list(self.mp4_options)
            self._set_text(self.stream_panel, self.vid_label_id, "Video Stream")
            self._set_text(self.stream_panel, self.aud_label_id, "Audio Stream")
            self.vid_dropdown.set_items(vid_keys, vid_keys[0])
            self.aud_dropdown.set_items(aud_keys, aud_keys[0])
            self.vidtag, self.audtag = self.mp4_options[vid_keys[0]], self.mp3_options[aud_keys[0]]
            self.vid_dropdown.place(x=14, y=27)
            self.aud_dropdown.place(x=266, y=27)
        else:
            self._set_text(self.stream_panel, self.vid_label_id, "Audio Stream (converted to 320 kbps MP3)")
            self.aud_only_dropdown.set_items(aud_keys, aud_keys[0])
            self.audtag = self.mp3_options[aud_keys[0]]
            self.aud_only_dropdown.place(x=14, y=27)

        self.fetch_btn.set_disabled(True)
        self.fetch_btn.set_text("Loaded")
        self.download_btn.set_disabled(False)
        self.download_btn.set_text(f"Download {self.format_toggle.value}")
        self._set_status("Streams loaded  •  Ready to download", COLORS["text"])

    # -----------------------------------------------------------------------
    # Step 2: Download & Convert
    # -----------------------------------------------------------------------
    def _on_download_click(self):
        if self.app_closed or self.is_downloading or self.is_completed:
            if self.is_downloading:
                DarkDialog.show(self.root, "Download in Progress", "A download is already in progress. Please wait.")
            return

        ft = self._file_type()
        if self.current_playlist:
            selected_items = self.playlist_checklist.get_selected_items()
            if not selected_items:
                DarkDialog.show(self.root, "No Videos Selected", "Check at least one video in the playlist to download.", kind="warning")
                return
            folder = filedialog.askdirectory(parent=self.root, title="Select Output Folder")
            if folder:
                self._lock_download(True)
                selected_urls = [it["url"] for it in selected_items]
                threading.Thread(target=self._download_playlist_bg, args=(selected_urls, ft, folder), daemon=True).start()
        elif self.current_yt:
            ext = get_extension(ft)
            ftypes = [("MP4 files", "*.mp4")] if ext == ".mp4" else [("MP3 files", "*.mp3")]
            path = filedialog.asksaveasfilename(
                parent=self.root, defaultextension=ext, filetypes=ftypes,
                title="Save Final Output As", initialfile=f"{sanitize_title(self.current_yt.title)}{ext}",
            )
            if not path:
                return
            if os.path.exists(path):
                try:
                    os.remove(path)
                except PermissionError:
                    DarkDialog.show(self.root, "Permission Error", f"Cannot overwrite existing file (it may be open in another app):\n{path}", kind="error")
                    return
            self._lock_download(True)
            threading.Thread(target=self._download_single_bg, args=(self.current_yt, ft, self.vidtag, self.audtag, path), daemon=True).start()

    def _on_cancel_download(self):
        if not self.is_downloading or self._cancel_event.is_set():
            return
        self._cancel_event.set()
        self.cancel_btn.set_disabled(True)
        self.cancel_btn.set_text("Cancelling...")
        self._set_status("Cancelling download...", COLORS["text_secondary"])

    def _lock_download(self, locked: bool):
        self.is_downloading = locked
        if locked:
            self._cancel_event.clear()
            self.open_folder_btn.place_forget()
            self.cancel_btn.set_text("Cancel")
            self.cancel_btn.set_disabled(False)
            self.cancel_btn.place(x=(self.WINDOW_W - 48) - 106, y=35)
        else:
            self.cancel_btn.place_forget()
            self.open_folder_btn.place(x=(self.WINDOW_W - 48) - 106, y=35)
            self.open_folder_btn.set_disabled(not bool(self.last_output_path))
        self.download_btn.set_disabled(locked)
        self.download_btn.set_text("Working..." if locked else self._ready_download_label())
        self.format_toggle.set_disabled(locked)
        self.reset_btn.set_disabled(locked)
        self.playlist_checklist.set_disabled(locked)
        for dd in (self.vid_dropdown, self.aud_dropdown, self.aud_only_dropdown):
            dd.set_disabled(locked)
        if locked:
            self._set_checkmark(False)
            self.progress_bar.set_progress(0)

    def _ready_download_label(self) -> str:
        if self.current_playlist:
            sel = self.playlist_checklist.selected_count()
            return f"Download ({sel})" if sel > 0 else "Select videos"
        if self.current_yt:
            return f"Download {self.format_toggle.value}"
        return "Download"

    def _on_download_cancelled(self):
        self._lock_download(False)
        if self.current_playlist and self.playlist_checklist.selected_count() == 0:
            self.download_btn.set_disabled(True)
        self.progress_bar.set_progress(0)
        self._set_checkmark(False)
        self._set_status("Download cancelled", COLORS["text_secondary"])
        self._set_file_info("Ready to retry or choose another stream", COLORS["text_muted"])

    def _finish_download(self, out_path: str, is_folder: bool, summary: str, msg: str, dialog_kind: str = "success"):
        self.is_downloading = False
        self.is_completed = True
        self.cancel_btn.place_forget()
        self.open_folder_btn.place(x=(self.WINDOW_W - 48) - 106, y=35)
        self.download_btn.set_disabled(True)
        self.download_btn.set_text("Downloaded")
        self.format_toggle.set_disabled(True)
        self.playlist_checklist.set_disabled(True)
        for dd in (self.vid_dropdown, self.aud_dropdown, self.aud_only_dropdown):
            dd.set_disabled(True)
        self.reset_btn.set_disabled(False)
        self.last_output_path, self.last_output_is_folder = out_path, is_folder
        self.open_folder_btn.set_disabled(False)
        self.progress_bar.set_progress(100)
        self._set_status("Conversion completed  •  100%", COLORS["text"])
        self._set_checkmark(True)
        self._set_file_info(summary, COLORS["text_muted"])
        title = "Download Complete" if dialog_kind == "success" else "Completed with Skipped Items"
        DarkDialog.show(self.root, title, msg, kind=dialog_kind)

    def _fail_download(self, status: str, title: str, err: str):
        self._lock_download(False)
        self.progress_bar.set_progress(0)
        self._set_status(status, COLORS["error"])
        self._set_file_info(truncate_text(err, 72), COLORS["error"])
        DarkDialog.show(self.root, title, err, kind="error")

    def _run_item(self, yt, v_itag: int, a_itag: int, out_path: str, prefix: str = ""):
        fname = os.path.basename(out_path)
        self._ui(lambda: self._set_file_info(fname, COLORS["text_muted"]))
        download_and_convert(
            yt, v_itag, a_itag, out_path,
            on_progress=lambda p, txt: self._ui(lambda: (self.progress_bar.set_progress(p), self._set_status(f"{prefix}{txt}", COLORS["text"]))) if not self._cancel_event.is_set() else None,
            on_status=lambda p, txt: self._ui(lambda: (self.progress_bar.set_progress(p), self._set_status(f"{prefix}{txt}", COLORS["text"]))) if not self._cancel_event.is_set() else None,
            cancel_event=self._cancel_event,
        )

    def _download_single_bg(self, yt, ft: int, vidtag, audtag, out_path: str):
        try:
            self._run_item(yt, int(vidtag) if (ft == 0 and vidtag) else 0, int(audtag or 0), out_path)
            size = f" ({format_file_size(os.path.getsize(out_path))})" if os.path.exists(out_path) else ""
            self._ui(lambda: self._finish_download(out_path, False, f"{os.path.basename(out_path)}{size}", "Your download has been finished!"))
        except DownloadCancelled:
            self._ui(self._on_download_cancelled)
        except Exception as e:
            err = str(e)
            self._ui(lambda: self._fail_download("Download failed", "Download Failed", err))

    def _download_playlist_bg(self, urls: list[str], ft: int, folder: str):
        total, done, ext = len(urls), 0, get_extension(ft)
        used_paths: set[str] = set()
        failed: list[tuple[int, str, str]] = []

        def process_one(label: str, counter: str, v_url: str):
            if self._cancel_event.is_set():
                raise DownloadCancelled()
            self._ui(lambda: (self._set_pl_counter(counter), self._set_status(f"{label}Fetching video...", COLORS["text"]), self.progress_bar.set_progress(0)))
            pl_vid = fetch_youtube(v_url)
            if self._cancel_event.is_set():
                raise DownloadCancelled()
            best_aud = pick_best_stream(pl_vid, "audio", prefer_mp4=True)
            if not best_aud:
                raise ValueError("No audio stream found")
            best_vid = pick_best_stream(pl_vid, "video", prefer_mp4=True) if ft == 0 else None
            out_path = unique_output_path(folder, pl_vid.title, ext, used_paths)
            self._run_item(pl_vid, best_vid.itag if best_vid else 0, best_aud.itag, out_path, prefix=label)

        try:
            for idx, v_url in enumerate(urls, start=1):
                if self.app_closed or self._cancel_event.is_set():
                    raise DownloadCancelled()
                try:
                    process_one(f"[{idx}/{total}] ", f"Downloading {idx} / {total}", v_url)
                    done += 1
                except DownloadCancelled:
                    raise
                except Exception as item_err:
                    failed.append((idx, v_url, str(item_err)))
                if idx < total and not self._cancel_event.is_set():
                    time.sleep(0.4)

            # Automatic second retry pass for any items that hit transient errors
            still_failed: list[tuple[int, str]] = []
            if failed and not self.app_closed and not self._cancel_event.is_set():
                time.sleep(2.0)
                for r_idx, (orig_idx, v_url, _prev_err) in enumerate(failed, start=1):
                    if self.app_closed or self._cancel_event.is_set():
                        raise DownloadCancelled()
                    try:
                        process_one(f"[Retry {r_idx}/{len(failed)}] ", f"Retrying {r_idx} / {len(failed)}", v_url)
                        done += 1
                    except DownloadCancelled:
                        raise
                    except Exception as retry_err:
                        still_failed.append((orig_idx, str(retry_err)))
                    if r_idx < len(failed) and not self._cancel_event.is_set():
                        time.sleep(0.8)

            summary = f"{done}/{total} files saved in {os.path.basename(folder) or folder}"
            if still_failed:
                lines = [f"#{i}: {truncate_text(err, 42)}" for i, err in still_failed[:4]]
                if len(still_failed) > 4:
                    lines.append(f"...and {len(still_failed) - 4} more.")
                msg = f"Downloaded {done} of {total} videos.\nSkipped:\n" + "\n".join(lines)
                self._ui(lambda: self._finish_download(folder, True, summary, msg, dialog_kind="warning"))
            else:
                self._ui(lambda: self._finish_download(folder, True, summary, f"All {done} playlist files have been downloaded!"))
        except DownloadCancelled:
            self._ui(self._on_download_cancelled)
        except Exception as e:
            err = str(e)
            self._ui(lambda: self._fail_download("Playlist download failed", "Playlist Download Failed", err))

    def run(self):
        self.root.mainloop()


if __name__ == "__main__":
    JustConvertApp().run()
