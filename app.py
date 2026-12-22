import ctypes
import os
import subprocess
import sys
import threading
import time
from tkinter import END, Canvas, Entry, PhotoImage, Tk, filedialog

from downloader import (
    download_and_convert,
    extract_streams,
    fetch_playlist,
    fetch_youtube,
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
    SegmentedControl,
    StyledButton,
    apply_taskbar_style,
    draw_box,
    get_hwnd,
    load_ico_frame,
    make_badge_photo,
    make_draggable,
    make_icon_btn,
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
    WINDOW_W, WINDOW_H = 560, 384
    PLACEHOLDER = "Paste YouTube video or playlist URL here..."

    def __init__(self):
        self.root = Tk()
        self.root.title("JustConvert")
        self.root.configure(bg=COLORS["bg"])
        self.root.overrideredirect(True)
        self.root.resizable(False, False)

        px = (self.root.winfo_screenwidth() - self.WINDOW_W) // 2
        py = (self.root.winfo_screenheight() - self.WINDOW_H) // 2
        self.root.geometry(f"{self.WINDOW_W}x{self.WINDOW_H}+{px}+{py}")

        self._icon = self._header_logo = None
        try:
            self._icon = PhotoImage(file=resource_path("JustConvert.png"))
            self.root.iconphoto(True, self._icon)
        except Exception:
            pass
        self._header_logo = load_ico_frame(resource_path("JustConvert.ico"), 32)
        if not self._header_logo and self._icon:
            self._header_logo = self._icon.subsample(max(1, round(self._icon.width() / 32)))

        self.is_processing = self.is_downloading = self.app_closed = False
        self.current_yt = self.current_playlist = self.vidtag = self.audtag = None
        self.current_playlist_urls: list[str] = []
        self.mp4_options: dict[str, int] = {}
        self.mp3_options: dict[str, int] = {}
        self.last_output_path: str | None = None
        self.last_output_is_folder = False
        self._has_placeholder = True
        self._fetch_seq = 0

        self._build_ui()
        self.root.after(10, lambda: apply_taskbar_style(self.root))
        self.root.protocol("WM_DELETE_WINDOW", self._on_closing)

    # -----------------------------------------------------------------------
    # UI Construction
    # -----------------------------------------------------------------------
    def _build_ui(self):
        pad_x, content_w = 24, self.WINDOW_W - 48
        self.outer = Canvas(self.root, width=self.WINDOW_W, height=self.WINDOW_H, bg=COLORS["bg"], highlightthickness=1, highlightbackground=COLORS["border"], bd=0)
        self.outer.place(x=0, y=0, width=self.WINDOW_W, height=self.WINDOW_H)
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
        self.download_btn = StyledButton(self.outer, "Download", 128, 32, 8, "gradient", self._on_download_click)
        self.download_btn.place(x=self.WINDOW_W - pad_x - 128, y=row2_y)
        self.download_btn.set_disabled(True)
        self.media_title_id = self.outer.create_text(pad_x, 176, text="Ready  •  Paste a YouTube video or playlist URL and click Fetch", anchor="w", fill=COLORS["text_muted"], font=(FONT_FAMILY, 8))

        # Row 3: Stream Panel
        panel_y, panel_h = 194, 66
        draw_box(self.outer, pad_x, panel_y, content_w, panel_h, 9, fill=COLORS["surface_dark"], border=COLORS["border"])
        self.panel_hint_id = self.outer.create_text(self.WINDOW_W / 2, panel_y + panel_h / 2, text="Available video & audio streams will appear here after fetching", fill=COLORS["text_muted"], font=(FONT_FAMILY, 9))
        self.vid_label_id = self.outer.create_text(pad_x + 14, panel_y + 15, text="", anchor="w", fill=COLORS["text_secondary"], font=(FONT_FAMILY, 8))
        self.aud_label_id = self.outer.create_text(pad_x + 266, panel_y + 15, text="", anchor="w", fill=COLORS["text_secondary"], font=(FONT_FAMILY, 8))

        self.vid_dropdown = DarkDropdown(self.outer, 236, 30, "Video stream...", lambda c: setattr(self, "vidtag", self.mp4_options.get(c)))
        self.aud_dropdown = DarkDropdown(self.outer, 232, 30, "Audio stream...", lambda c: setattr(self, "audtag", self.mp3_options.get(c)))
        self.aud_only_dropdown = DarkDropdown(self.outer, content_w - 28, 30, "Audio stream...", lambda c: setattr(self, "audtag", self.mp3_options.get(c)))

        # Bottom Progress & Output Row
        self.outer.create_line(pad_x, 278, self.WINDOW_W - pad_x, 278, fill=COLORS["divider"], width=1)
        self.status_text_id = self.outer.create_text(pad_x, 300, text="Ready  •  0%", anchor="w", fill=COLORS["text"], font=(FONT_FAMILY, 9))
        self.pl_counter_id = self.outer.create_text(self.WINDOW_W - pad_x, 300, text="", anchor="e", fill=COLORS["text_secondary"], font=(FONT_FAMILY, 8))

        self.progress_bar = GradientProgressBar(self.outer, 362, 10)
        self.progress_bar.place(x=pad_x, y=322)
        self._check_icon = make_badge_photo(18, "check", bg_hex=None, fg_hex=COLORS["success"])
        self.check_icon_id = self.outer.create_image(pad_x + 381, 327, image=self._check_icon, state="hidden")

        self.open_folder_btn = StyledButton(self.outer, "Open Folder", 106, 32, 7, "secondary", self._on_open_folder)
        self.open_folder_btn.place(x=self.WINDOW_W - pad_x - 106, y=311)
        self.open_folder_btn.set_disabled(True)
        self.file_info_text_id = self.outer.create_text(pad_x, 348, text="MP4 merges video + audio  •  MP3 converts at 320 kbps", anchor="w", fill=COLORS["text_muted"], font=(FONT_FAMILY, 8))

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

    def _set_text(self, item_id: int, text: str, color: str | None = None):
        self.outer.itemconfigure(item_id, **({"text": text} if color is None else {"text": text, "fill": color}))

    def _set_checkmark(self, visible: bool):
        self.outer.itemconfigure(self.check_icon_id, state="normal" if visible else "hidden")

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
        self._set_text(self.vid_label_id, "")
        self._set_text(self.aud_label_id, "")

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
        self.app_closed = True
        try:
            self.root.quit()
            self.root.destroy()
        except Exception:
            pass
        sys.exit(0)

    def _on_format_change(self, _fmt: str):
        if not self.is_downloading:
            if self.current_yt:
                self._display_streams(self.current_yt, self._file_type())
            elif self.current_playlist:
                self._setup_playlist_ui(self.current_playlist, self.current_playlist_urls)

    def _on_reset_click(self):
        if self.is_downloading:
            DarkDialog.show(self.root, "Download in Progress", "A video/playlist is currently downloading. Please wait for it to finish.")
            return
        self._reset_ui(clear_url=True)

    def _reset_ui(self, clear_url=True, keep_last_result=False):
        self._fetch_seq += 1
        DarkDropdown.close_active()
        self._hide_streams()
        self._set_text(self.panel_hint_id, "Available video & audio streams will appear here after fetching", COLORS["text_muted"])
        self.current_yt = self.current_playlist = self.vidtag = self.audtag = None
        self.current_playlist_urls, self.is_processing = [], False
        self.mp4_options.clear()
        self.mp3_options.clear()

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
        self._set_text(self.media_title_id, "Ready  •  Paste a YouTube video or playlist URL and click Fetch", COLORS["text_muted"])
        self._set_text(self.pl_counter_id, "")
        if not keep_last_result:
            self.progress_bar.set_progress(0)
            self._set_text(self.status_text_id, "Ready  •  0%", COLORS["text"])
            self._set_checkmark(False)
            self._set_text(self.file_info_text_id, "MP4 merges video + audio  •  MP3 converts at 320 kbps", COLORS["text_muted"])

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
        self._set_text(self.panel_hint_id, "Fetching streams from YouTube...", COLORS["text_secondary"])
        self._set_text(self.media_title_id, "Connecting to YouTube...", COLORS["text_secondary"])
        self._set_text(self.status_text_id, "Fetching media info...", COLORS["text"])
        self._set_checkmark(False)
        self.progress_bar.set_progress(0)

        threading.Thread(target=self._fetch_bg, args=(url, self._file_type(), seq), daemon=True).start()

    def _fetch_bg(self, url: str, file_type: int, seq: int):
        try:
            if is_playlist(url):
                pl, urls = fetch_playlist(url)
                self._ui(lambda: self._setup_playlist_ui(pl, urls) if seq == self._fetch_seq else None)
            else:
                yt = fetch_youtube(url)
                self._ui(lambda: self._display_streams(yt, file_type) if seq == self._fetch_seq else None)
        except Exception as e:
            err = str(e)
            self._ui(lambda: self._on_fetch_err(seq, err))

    def _on_fetch_err(self, seq: int, err: str):
        if seq != self._fetch_seq:
            return
        self._reset_ui(clear_url=False)
        self._set_text(self.status_text_id, "Failed to fetch URL", COLORS["error"])
        self._set_text(self.file_info_text_id, truncate_text(err, 72), COLORS["error"])
        DarkDialog.show(self.root, "Error", f"Failed to process URL:\n{err}", kind="error")

    def _setup_playlist_ui(self, pl, video_urls: list[str]):
        self._hide_streams()
        self.current_yt, self.current_playlist, self.current_playlist_urls = None, pl, video_urls
        self._set_text(self.media_title_id, f"Playlist: {truncate_text(pl.title or 'YouTube Playlist', 46)}  ({len(video_urls)} videos)", COLORS["text"])
        self._set_text(self.panel_hint_id, f"Playlist mode ({self.format_toggle.value})  •  Automatically selects highest available quality", COLORS["text_secondary"])
        self.fetch_btn.set_disabled(True)
        self.fetch_btn.set_text("Loaded")
        self.download_btn.set_disabled(False)
        self._set_text(self.status_text_id, "Ready to download playlist  •  0%", COLORS["text"])
        self._set_text(self.pl_counter_id, f"0 / {len(video_urls)}")

    def _display_streams(self, yt, file_type: int):
        self._hide_streams()
        self.current_yt, self.current_playlist, self.current_playlist_urls = yt, None, []
        self.vidtag = self.audtag = None
        self._set_text(self.media_title_id, f"Video: {truncate_text(yt.title or 'Untitled Video', 58)}", COLORS["text"])

        self.mp3_options = extract_streams(yt, "audio")
        self.mp4_options = extract_streams(yt, "video") if file_type == 0 else {}

        if (file_type == 0 and (not self.mp4_options or not self.mp3_options)) or (file_type == 1 and not self.mp3_options):
            DarkDialog.show(self.root, "No Streams Found", f"No compatible {'video/audio' if file_type == 0 else 'audio'} streams were found.", kind="error")
            self._reset_ui(clear_url=False)
            return

        self._set_text(self.panel_hint_id, "")
        aud_keys = list(self.mp3_options)
        if file_type == 0:
            vid_keys = list(self.mp4_options)
            self._set_text(self.vid_label_id, "Video Stream")
            self._set_text(self.aud_label_id, "Audio Stream")
            self.vid_dropdown.set_items(vid_keys, vid_keys[0])
            self.aud_dropdown.set_items(aud_keys, aud_keys[0])
            self.vidtag, self.audtag = self.mp4_options[vid_keys[0]], self.mp3_options[aud_keys[0]]
            self.vid_dropdown.place(x=38, y=221)
            self.aud_dropdown.place(x=290, y=221)
        else:
            self._set_text(self.vid_label_id, "Audio Stream (converted to 320 kbps MP3)")
            self.aud_only_dropdown.set_items(aud_keys, aud_keys[0])
            self.audtag = self.mp3_options[aud_keys[0]]
            self.aud_only_dropdown.place(x=38, y=221)

        self.fetch_btn.set_disabled(True)
        self.fetch_btn.set_text("Loaded")
        self.download_btn.set_disabled(False)
        self._set_text(self.status_text_id, "Streams loaded  •  Ready to download", COLORS["text"])

    # -----------------------------------------------------------------------
    # Step 2: Download & Convert
    # -----------------------------------------------------------------------
    def _on_download_click(self):
        if self.app_closed or self.is_downloading:
            if self.is_downloading:
                DarkDialog.show(self.root, "Download in Progress", "A download is already in progress. Please wait.")
            return

        ft = self._file_type()
        if self.current_playlist:
            folder = filedialog.askdirectory(parent=self.root, title="Select Output Folder")
            if folder:
                self._lock_download(True)
                threading.Thread(target=self._download_playlist_bg, args=(self.current_playlist_urls, ft, folder), daemon=True).start()
        elif self.current_yt:
            ext = get_extension(ft)
            ftypes = [("MP4 files", "*.mp4")] if ext == ".mp4" else [("MP3 files", "*.mp3")]
            path = filedialog.asksaveasfilename(parent=self.root, defaultextension=ext, filetypes=ftypes, title="Save Final Output As", initialfile=f"{sanitize_title(self.current_yt.title)}{ext}")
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

    def _lock_download(self, locked: bool):
        self.is_downloading = locked
        self.download_btn.set_disabled(locked)
        self.download_btn.set_text("Working..." if locked else "Download")
        self.format_toggle.set_disabled(locked)
        self.reset_btn.set_disabled(locked)
        for dd in (self.vid_dropdown, self.aud_dropdown, self.aud_only_dropdown):
            dd.set_disabled(locked)
        if locked:
            self._set_checkmark(False)
            self.progress_bar.set_progress(0)

    def _finish_download(self, out_path: str, is_folder: bool, summary: str, msg: str, dialog_kind: str = "success"):
        self._lock_download(False)
        self.last_output_path, self.last_output_is_folder = out_path, is_folder
        self.open_folder_btn.set_disabled(False)
        self.progress_bar.set_progress(100)
        self._set_text(self.status_text_id, "Conversion completed  •  100%", COLORS["text"])
        self._set_checkmark(True)
        self._set_text(self.file_info_text_id, summary, COLORS["text_muted"])
        self._reset_ui(clear_url=True, keep_last_result=True)
        title = "Download Complete" if dialog_kind == "success" else "Completed with Skipped Items"
        DarkDialog.show(self.root, title, msg, kind=dialog_kind)

    def _fail_download(self, status: str, title: str, err: str):
        self._lock_download(False)
        self.progress_bar.set_progress(0)
        self._set_text(self.status_text_id, status, COLORS["error"])
        self._set_text(self.file_info_text_id, truncate_text(err, 72), COLORS["error"])
        DarkDialog.show(self.root, title, err, kind="error")

    def _run_item(self, yt, v_itag: int, a_itag: int, out_path: str, prefix: str = ""):
        fname = os.path.basename(out_path)
        self._ui(lambda: self._set_text(self.file_info_text_id, fname, COLORS["text_muted"]))
        download_and_convert(
            yt, v_itag, a_itag, out_path,
            on_progress=lambda p, txt: self._ui(lambda: (self.progress_bar.set_progress(p), self._set_text(self.status_text_id, f"{prefix}{txt}", COLORS["text"]))),
            on_status=lambda p, txt: self._ui(lambda: (self.progress_bar.set_progress(p), self._set_text(self.status_text_id, f"{prefix}{txt}", COLORS["text"]))),
        )

    def _download_single_bg(self, yt, ft: int, vidtag, audtag, out_path: str):
        try:
            self._run_item(yt, int(vidtag) if (ft == 0 and vidtag) else 0, int(audtag or 0), out_path)
            size = f" ({format_file_size(os.path.getsize(out_path))})" if os.path.exists(out_path) else ""
            self._ui(lambda: self._finish_download(out_path, False, f"{os.path.basename(out_path)}{size}", "Your download has been finished!"))
        except Exception as e:
            err = str(e)
            self._ui(lambda: self._fail_download("Download failed", "Download Failed", err))

    def _download_playlist_bg(self, urls: list[str], ft: int, folder: str):
        total, done, ext = len(urls), 0, get_extension(ft)
        used_paths: set[str] = set()
        failed: list[tuple[int, str, str]] = []

        def process_one(label: str, counter: str, v_url: str):
            self._ui(lambda: (self._set_text(self.pl_counter_id, counter), self._set_text(self.status_text_id, f"{label}Fetching video...", COLORS["text"]), self.progress_bar.set_progress(0)))
            pl_vid = fetch_youtube(v_url)
            best_aud = pick_best_stream(pl_vid, "audio", prefer_mp4=True)
            if not best_aud:
                raise ValueError("No audio stream found")
            best_vid = pick_best_stream(pl_vid, "video", prefer_mp4=True) if ft == 0 else None
            out_path = unique_output_path(folder, pl_vid.title, ext, used_paths)
            self._run_item(pl_vid, best_vid.itag if best_vid else 0, best_aud.itag, out_path, prefix=label)

        try:
            for idx, v_url in enumerate(urls, start=1):
                if self.app_closed:
                    return
                try:
                    process_one(f"[{idx}/{total}] ", f"Downloading {idx} / {total}", v_url)
                    done += 1
                except Exception as item_err:
                    failed.append((idx, v_url, str(item_err)))
                if idx < total:
                    time.sleep(0.4)

            # Automatic second retry pass for any items that hit transient errors
            still_failed: list[tuple[int, str]] = []
            if failed and not self.app_closed:
                time.sleep(2.0)
                for r_idx, (orig_idx, v_url, _prev_err) in enumerate(failed, start=1):
                    if self.app_closed:
                        return
                    try:
                        process_one(f"[Retry {r_idx}/{len(failed)}] ", f"Retrying {r_idx} / {len(failed)}", v_url)
                        done += 1
                    except Exception as retry_err:
                        still_failed.append((orig_idx, str(retry_err)))
                    if r_idx < len(failed):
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
        except Exception as e:
            err = str(e)
            self._ui(lambda: self._fail_download("Playlist download failed", "Playlist Download Failed", err))

    def run(self):
        self.root.mainloop()


if __name__ == "__main__":
    JustConvertApp().run()
