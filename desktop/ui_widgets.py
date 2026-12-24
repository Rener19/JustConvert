import ctypes
import io
import math
import struct
import sys
import zlib
from tkinter import Canvas, PhotoImage, Tk, Toplevel

try:
    from PIL import Image, ImageDraw, ImageOps
except Exception:
    Image = ImageDraw = ImageOps = None

COLORS = {
    "bg": "#12171E",
    "surface": "#1B222C",
    "surface_dark": "#161C24",
    "surface_hover": "#232C39",
    "surface_active": "#0E1319",
    "border": "#2A3442",
    "border_strong": "#344152",
    "border_focus": "#1684B4",
    "divider": "#232C38",
    "text": "#F0F4F8",
    "text_secondary": "#A8B5C4",
    "text_muted": "#6F7E91",
    "text_disabled": "#4E5A69",
    "grad_start": "#0F6A91",
    "grad_end": "#F27121",
    "grad_hover_start": "#147FA9",
    "grad_hover_end": "#FF8336",
    "track": "#222B37",
    "success": "#4ADE80",
    "error": "#F87171",
    "close_hover": "#C9404A",
}

FONT_FAMILY = "Segoe UI"
_IMG_CACHE: dict[tuple, PhotoImage] = {}


def truncate_text(text: str, max_len: int) -> str:
    return text if len(text) <= max_len else text[: max_len - 1] + "…"


def _hex_rgb(c: str) -> tuple[int, int, int]:
    return int(c[1:3], 16), int(c[3:5], 16), int(c[5:7], 16)


def lerp_color(c1: str, c2: str, t: float) -> str:
    t = max(0.0, min(1.0, t))
    a, b = _hex_rgb(c1), _hex_rgb(c2)
    return f"#{int(a[0]+(b[0]-a[0])*t):02x}{int(a[1]+(b[1]-a[1])*t):02x}{int(a[2]+(b[2]-a[2])*t):02x}"


# ---------------------------------------------------------------------------
# Pure-Python SDF Anti-Aliased RGBA PNG Renderer
# ---------------------------------------------------------------------------
def _encode_png(w: int, h: int, rgba: bytearray) -> bytes:
    def chunk(tag: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    raw = bytearray()
    stride = w * 4
    for y in range(h):
        raw.append(0)
        raw.extend(rgba[y * stride : (y + 1) * stride])
    ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(bytes(raw), 1)) + chunk(b"IEND", b"")


def _seg_dist(px: float, py: float, x1: float, y1: float, x2: float, y2: float) -> float:
    dx, dy = x2 - x1, y2 - y1
    l2 = dx * dx + dy * dy
    if not l2:
        return math.hypot(px - x1, py - y1)
    t = max(0.0, min(1.0, ((px - x1) * dx + (py - y1) * dy) / l2))
    return math.hypot(px - (x1 + t * dx), py - (y1 + t * dy))


def make_box_photo(w: int, h: int, r: float, fill: str | None = None, border: str | None = None, bw: float = 1.0, grad: tuple[str, str] | None = None, cache: bool = True) -> PhotoImage:
    key = ("box", w, h, round(r, 2), fill, border, round(bw, 2), grad)
    if cache and key in _IMG_CACHE:
        return _IMG_CACHE[key]

    rad = min(float(r), w / 2.0, h / 2.0)
    hw, hh = w / 2.0, h / 2.0
    bx, by = hw - rad, hh - rad
    b_rgb = _hex_rgb(border) if border else None

    # Precompute per-column fill colors once (2x faster than per-pixel lerp)
    if grad:
        g1, g2 = _hex_rgb(grad[0]), _hex_rgb(grad[1])
        inv = 1.0 / max(1, w - 1)
        col_rgb = [(g1[0] + (g2[0] - g1[0]) * x * inv, g1[1] + (g2[1] - g1[1]) * x * inv, g1[2] + (g2[2] - g1[2]) * x * inv) for x in range(w)]
    else:
        col_rgb = [_hex_rgb(fill or "#000000")] * w

    dxs = [abs(x + 0.5 - hw) - bx for x in range(w)]
    buf = bytearray(w * h * 4)

    for y in range(h):
        dy = abs(y + 0.5 - hh) - by
        dy_p = dy if dy > 0.0 else 0.0
        row = y * w * 4
        for x in range(w):
            dx = dxs[x]
            inside = dx if dx > dy else dy
            sdf = math.hypot(dx if dx > 0.0 else 0.0, dy_p) + (inside if inside < 0.0 else 0.0) - rad
            oa = 0.5 - sdf
            if oa <= 0.0:
                continue
            fr, fg, fb = col_rgb[x]
            if b_rgb:
                ia = max(0.0, min(1.0, 0.5 - (sdf + bw)))
                fr = b_rgb[0] * (1.0 - ia) + fr * ia
                fg = b_rgb[1] * (1.0 - ia) + fg * ia
                fb = b_rgb[2] * (1.0 - ia) + fb * ia
            i = row + x * 4
            buf[i], buf[i + 1], buf[i + 2], buf[i + 3] = int(fr), int(fg), int(fb), int(min(1.0, oa) * 255)

    img = PhotoImage(data=_encode_png(w, h, buf))
    if cache:
        _IMG_CACHE[key] = img
    return img


# Declarative vector glyph definitions: (segments, dots) in normalized [0..1] coordinates
_GLYPHS = {
    "check": ([((0.27, 0.53), (0.43, 0.69)), ((0.43, 0.69), (0.74, 0.34))], []),
    "success": ([((0.27, 0.53), (0.43, 0.69)), ((0.43, 0.69), (0.74, 0.34))], []),
    "error": ([((0.34, 0.34), (0.66, 0.66)), ((0.66, 0.34), (0.34, 0.66))], []),
    "info": ([((0.50, 0.46), (0.50, 0.71))], [(0.50, 0.31, 1.15)]),
    "warning": ([((0.50, 0.28), (0.50, 0.55))], [(0.50, 0.71, 1.15)]),
    "question": ([((0.50, 0.52), (0.50, 0.59))], [(0.50, 0.72, 1.10)]),
}


def make_badge_photo(size: int, kind: str, bg_hex: str | None = None, fg_hex: str = "#FFFFFF") -> PhotoImage:
    key = ("badge", size, kind, bg_hex, fg_hex)
    if key in _IMG_CACHE:
        return _IMG_CACHE[key]

    bg_rgb = _hex_rgb(bg_hex) if bg_hex else None
    fg_rgb = _hex_rgb(fg_hex)
    segs, dots = _GLYPHS.get(kind, ([], []))
    s, c, rad = float(size), size / 2.0, size / 2.0 - 0.6
    sw = max(1.15, s * 0.088)
    buf = bytearray(size * size * 4)

    for y in range(size):
        py, row = y + 0.5, y * size * 4
        for x in range(size):
            px = x + 0.5
            ca = max(0.0, min(1.0, 0.5 - (math.hypot(px - c, py - c) - rad))) if bg_rgb else 0.0
            gd = 999.0
            for (x1, y1), (x2, y2) in segs:
                gd = min(gd, _seg_dist(px, py, x1 * s, y1 * s, x2 * s, y2 * s) - sw)
            for dx, dy, mul in dots:
                gd = min(gd, math.hypot(px - dx * s, py - dy * s) - sw * mul)
            if kind == "question":
                ax, ay, ar = s * 0.50, s * 0.38, s * 0.135
                ang = math.atan2(py - ay, px - ax)
                arc = abs(math.hypot(px - ax, py - ay) - ar) if -math.pi * 0.95 <= ang <= math.pi * 0.45 else min(
                    math.hypot(px - (ax - ar), py - ay), math.hypot(px - (ax + ar * 0.15), py - (ay + ar * 0.95))
                )
                gd = min(gd, arc - sw * 0.92)

            ga = max(0.0, min(1.0, 0.5 - gd))
            if bg_rgb:
                if ca <= 0.0:
                    continue
                cr = bg_rgb[0] * (1.0 - ga) + fg_rgb[0] * ga
                cg = bg_rgb[1] * (1.0 - ga) + fg_rgb[1] * ga
                cb = bg_rgb[2] * (1.0 - ga) + fg_rgb[2] * ga
                oa = ca
            else:
                if ga <= 0.0:
                    continue
                cr, cg, cb, oa = fg_rgb[0], fg_rgb[1], fg_rgb[2], ga

            i = row + x * 4
            buf[i], buf[i + 1], buf[i + 2], buf[i + 3] = int(cr), int(cg), int(cb), int(oa * 255)

    img = PhotoImage(data=_encode_png(size, size, buf))
    _IMG_CACHE[key] = img
    return img


def draw_box(canvas: Canvas, x: float, y: float, w: float, h: float, r: float = 8, fill: str | None = None, border: str | None = None, grad: tuple[str, str] | None = None, tag: str = "", cache: bool = True):
    img = make_box_photo(max(2, int(round(w))), max(2, int(round(h))), r, fill=fill, border=border, grad=grad, cache=cache)
    item = canvas.create_image(x, y, anchor="nw", image=img, tags=tag)
    if not cache:
        canvas._dyn_img = img
    return item


def load_ico_frame(ico_path: str, target_size: int = 32) -> PhotoImage | None:
    try:
        data = open(ico_path, "rb").read()
        if len(data) < 6:
            return None
        _, ico_type, count = struct.unpack_from("<HHH", data, 0)
        if ico_type != 1:
            return None
        best, best_diff = None, 9999
        for i in range(count):
            off = 6 + i * 16
            if off + 16 > len(data):
                break
            w, _, _, _, _, _, size, pos = struct.unpack_from("<BBBBHHII", data, off)
            blob = data[pos : pos + size]
            diff = abs((256 if w == 0 else w) - target_size)
            if blob.startswith(b"\x89PNG\r\n\x1a\n") and diff < best_diff:
                best, best_diff = blob, diff
        return PhotoImage(data=best) if best else None
    except Exception:
        return None


# ---------------------------------------------------------------------------
# Win32 & Window Helpers
# ---------------------------------------------------------------------------
def get_hwnd(win) -> int:
    win.update_idletasks()
    return ctypes.windll.user32.GetParent(win.winfo_id()) or win.winfo_id()


def apply_rounded_corners(win):
    if sys.platform == "win32":
        try:
            pref = ctypes.c_int(2)
            ctypes.windll.dwmapi.DwmSetWindowAttribute(get_hwnd(win), 33, ctypes.byref(pref), ctypes.sizeof(pref))
        except Exception:
            pass


def apply_taskbar_style(window: Tk):
    if sys.platform != "win32":
        return
    try:
        u32, hwnd = ctypes.windll.user32, get_hwnd(window)
        u32.SetWindowLongW(hwnd, -16, u32.GetWindowLongW(hwnd, -16) | 0x000A0000)
        u32.SetWindowLongW(hwnd, -20, (u32.GetWindowLongW(hwnd, -20) & ~0x00000080) | 0x00040000)
        apply_rounded_corners(window)
        u32.SetWindowPos(hwnd, 0, 0, 0, 0, 0, 0x0027)
        u32.ShowWindow(hwnd, 0)
        u32.ShowWindow(hwnd, 5)
    except Exception:
        pass


def make_draggable(widget, window):
    pos = [0, 0]
    widget.bind("<ButtonPress-1>", lambda e: pos.__setitem__(slice(None), [e.x, e.y]))
    widget.bind("<B1-Motion>", lambda e: window.geometry(f"+{window.winfo_x()+e.x-pos[0]}+{window.winfo_y()+e.y-pos[1]}"))


def make_icon_btn(parent: Canvas, x: int, y: int, symbol: str, hover_bg: str, cmd, bg=COLORS["bg"], w=32, h=28, font_size=9):
    btn = Canvas(parent, width=w, height=h, bg=bg, highlightthickness=0, bd=0, cursor="hand2")
    btn.place(x=x, y=y)

    def draw(hov=False):
        btn.delete("all")
        if hov:
            draw_box(btn, 1, 1, w - 2, h - 2, 6, fill=hover_bg)
        btn.create_text(w / 2, h / 2, text=symbol, fill="#FFFFFF" if hov else COLORS["text_secondary"], font=(FONT_FAMILY, font_size))

    btn.bind("<Enter>", lambda _e: draw(True))
    btn.bind("<Leave>", lambda _e: draw(False))
    btn.bind("<ButtonRelease-1>", lambda _e: cmd())
    draw(False)
    return btn


# ---------------------------------------------------------------------------
# Reusable Dark Widgets
# ---------------------------------------------------------------------------
class _CanvasControl(Canvas):
    """Shared base for custom hoverable/disableable dark Canvas widgets."""

    def __init__(self, parent, width: int, height: int, bg: str):
        super().__init__(parent, width=width, height=height, bg=bg, highlightthickness=0, bd=0, cursor="hand2")
        self._cw, self._ch = width, height
        self._hovered = self._disabled = False

    def set_disabled(self, disabled: bool):
        self._disabled = disabled
        self.configure(cursor="arrow" if disabled else "hand2")
        self._redraw()

    def _set_hover(self, state: bool):
        if not self._disabled or not state:
            self._hovered = state
            self._redraw()

    def _redraw(self):
        raise NotImplementedError


class StyledButton(_CanvasControl):
    def __init__(self, parent, text="", width=88, height=32, radius=7, variant="gradient", command=None, bg=COLORS["bg"]):
        super().__init__(parent, width, height, bg)
        self._r, self._variant, self._text, self._command = radius, variant, text, command
        self.bind("<Enter>", lambda _e: self._set_hover(True))
        self.bind("<Leave>", lambda _e: self._set_hover(False))
        self.bind("<ButtonRelease-1>", lambda e: self._command() if (not self._disabled and 0 <= e.x <= self._cw and 0 <= e.y <= self._ch and self._command) else None)
        self._redraw()

    def set_text(self, text: str):
        self._text = text
        self._redraw()

    def _redraw(self):
        self.delete("all")
        is_grad = self._variant == "gradient"
        is_danger = self._variant == "danger"
        if is_grad and not self._disabled:
            grad = (COLORS["grad_hover_start"], COLORS["grad_hover_end"]) if self._hovered else (COLORS["grad_start"], COLORS["grad_end"])
            draw_box(self, 1, 1, self._cw - 2, self._ch - 2, self._r, grad=grad)
            fg = "#FFFFFF"
        elif is_danger:
            if self._disabled:
                fill, border, fg = "#24161A", "#3A2228", "#8A555B"
            elif self._hovered:
                fill, border, fg = "#4E1F27", COLORS["error"], "#FFFFFF"
            else:
                fill, border, fg = "#33161B", "#7F303A", COLORS["error"]
            draw_box(self, 1, 1, self._cw - 2, self._ch - 2, self._r, fill=fill, border=border)
        else:
            if self._disabled:
                fill, border, fg = ("#1E2631" if is_grad else COLORS["surface_dark"]), ("#2C3746" if is_grad else "#242D39"), COLORS["text_disabled"]
            elif self._hovered:
                fill, border, fg = COLORS["surface_hover"], "#44546A", COLORS["text"]
            else:
                fill, border, fg = COLORS["surface"], COLORS["border_strong"], COLORS["text"]
            draw_box(self, 1, 1, self._cw - 2, self._ch - 2, self._r, fill=fill, border=border)
        self.create_text(self._cw / 2, self._ch / 2, text=self._text, fill=fg, font=(FONT_FAMILY, 9, "bold" if (is_grad or is_danger) else "normal"))


class SegmentedControl(_CanvasControl):
    def __init__(self, parent, items: list[str], selected: str | None = None, width=126, height=32, on_change=None, bg=COLORS["bg"]):
        super().__init__(parent, width, height, bg)
        self._items = list(items)
        self._selected = selected if selected in self._items else self._items[0]
        self._hov_idx, self._on_change = -1, on_change
        self.bind("<Motion>", self._on_motion)
        self.bind("<Leave>", lambda _e: (setattr(self, "_hov_idx", -1), self._redraw()))
        self.bind("<ButtonRelease-1>", self._on_click)
        self._redraw()

    @property
    def value(self) -> str:
        return self._selected

    def _idx_at(self, x: int) -> int:
        return max(0, min(len(self._items) - 1, int((x - 3) / ((self._cw - 6) / len(self._items))))) if self._items else -1

    def _on_motion(self, e):
        if not self._disabled:
            idx = self._idx_at(e.x)
            if idx != self._hov_idx:
                self._hov_idx = idx
                self._redraw()

    def _on_click(self, e):
        if self._disabled:
            return
        idx = self._idx_at(e.x)
        if 0 <= idx < len(self._items) and self._items[idx] != self._selected:
            self._selected = self._items[idx]
            self._redraw()
            if self._on_change:
                self._on_change(self._selected)

    def _redraw(self):
        self.delete("all")
        draw_box(self, 1, 1, self._cw - 2, self._ch - 2, 8, fill=COLORS["surface"], border=COLORS["border_strong"])
        if not self._items:
            return
        pad, seg_w = 3, (self._cw - 6) / len(self._items)
        for i, label in enumerate(self._items):
            x1 = pad + i * seg_w
            is_sel = label == self._selected
            if is_sel:
                draw_box(self, x1 + 1, pad, seg_w - 2, self._ch - pad * 2, 6, fill=COLORS["surface_active"], border=COLORS["grad_start"] if not self._disabled else COLORS["border"])
                fg, wt = (COLORS["text"] if not self._disabled else COLORS["text_muted"]), "bold"
            else:
                fg, wt = (COLORS["text_disabled"] if self._disabled else (COLORS["text"] if i == self._hov_idx else COLORS["text_secondary"])), "normal"
            self.create_text(x1 + seg_w / 2, self._ch / 2, text=label, fill=fg, font=(FONT_FAMILY, 9, wt))


class DarkDropdown(_CanvasControl):
    ROW_H = 30
    MAX_VISIBLE = 7
    _active: "DarkDropdown | None" = None
    _hooked_roots: set[int] = set()

    def __init__(self, parent, width=180, height=32, placeholder="Select stream...", on_select=None, bg=COLORS["surface_dark"]):
        super().__init__(parent, width, height, bg)
        self._placeholder, self._on_select = placeholder, on_select
        self._items: list[str] = []
        self._selected = ""
        self._popup: Toplevel | None = None
        self._list_canvas: Canvas | None = None
        self._scroll_offset, self._hover_row = 0, -1
        self._suppress_next_open, self._open_pos = False, (0, 0)
        self.bind("<Enter>", lambda _e: self._set_hover(True))
        self.bind("<Leave>", lambda _e: self._set_hover(False))
        self.bind("<ButtonRelease-1>", self._on_trigger)
        self._hook_root()
        self._redraw()

    @classmethod
    def close_active(cls):
        if cls._active is not None:
            cls._active._close_popup()

    def _hook_root(self):
        root = self.winfo_toplevel()
        if id(root) in DarkDropdown._hooked_roots:
            return
        DarkDropdown._hooked_roots.add(id(root))

        def on_press(e):
            act = DarkDropdown._active
            if not act or not act._popup or not act._popup.winfo_exists():
                DarkDropdown._active = None
                return
            if e.widget in (act._popup, act._list_canvas):
                return
            if e.widget == act:
                act._suppress_next_open = True
            act._close_popup()

        def on_cfg(e):
            act = DarkDropdown._active
            if act and e.widget == root and (root.winfo_x(), root.winfo_y()) != act._open_pos:
                act._close_popup()

        def on_blur(e):
            act = DarkDropdown._active
            if act and e.widget == root:
                root.after(20, lambda: act._close_popup() if root.focus_get() is None else None)

        root.bind("<ButtonPress-1>", on_press, add="+")
        root.bind("<Configure>", on_cfg, add="+")
        root.bind("<Escape>", lambda _e: DarkDropdown.close_active(), add="+")
        root.bind("<FocusOut>", on_blur, add="+")

    def set_items(self, items: list[str], selected: str | None = None):
        self._close_popup()
        self._items = list(items)
        self._selected = selected if selected in self._items else (self._items[0] if self._items else "")
        self._scroll_offset = 0
        self._redraw()

    def set_disabled(self, disabled: bool):
        if disabled:
            self._close_popup()
        super().set_disabled(disabled)

    def _on_trigger(self, _e):
        if self._suppress_next_open:
            self._suppress_next_open = False
            return
        if not self._disabled and self._items:
            self._close_popup() if (self._popup and self._popup.winfo_exists()) else self._open_popup()

    def _close_popup(self, _e=None):
        if DarkDropdown._active is self:
            DarkDropdown._active = None
        if self._popup:
            try:
                self._popup.destroy()
            except Exception:
                pass
            self._popup = self._list_canvas = None
        self._hover_row = -1
        self._redraw()

    def _open_popup(self):
        DarkDropdown.close_active()
        self.update_idletasks()
        n, vis = len(self._items), min(len(self._items), self.MAX_VISIBLE)
        pad_y, pw, ph = 6, self._cw, min(len(self._items), self.MAX_VISIBLE) * self.ROW_H + 12
        rx, ry = self.winfo_rootx(), self.winfo_rooty() + self._ch + 4
        if ry + ph > self.winfo_screenheight() - 48:
            ry = max(8, self.winfo_rooty() - ph - 4)

        sel_idx = self._items.index(self._selected) if self._selected in self._items else 0
        max_sc = max(0, n - vis)
        self._scroll_offset = max(0, min(max_sc, sel_idx - vis // 2))

        root = self.winfo_toplevel()
        self._open_pos = (root.winfo_x(), root.winfo_y())
        pop = Toplevel(root)
        pop.overrideredirect(True)
        pop.configure(bg=COLORS["surface_dark"])
        pop.geometry(f"{pw}x{ph}+{rx}+{ry}")
        pop.transient(root)
        pop.lift(root)
        pop.attributes("-topmost", True)
        apply_rounded_corners(pop)
        self._popup, DarkDropdown._active = pop, self

        lc = Canvas(pop, width=pw, height=ph, bg=COLORS["surface_dark"], highlightthickness=1, highlightbackground=COLORS["border_strong"], bd=0, cursor="hand2")
        lc.place(x=0, y=0, width=pw, height=ph)
        self._list_canvas = lc

        has_scroll, rpad = n > vis, (16 if n > vis else 8)

        def render():
            lc.delete("all")
            for row in range(vis):
                idx = self._scroll_offset + row
                if idx >= n:
                    break
                item = self._items[idx]
                y1, mid = pad_y + row * self.ROW_H, pad_y + row * self.ROW_H + self.ROW_H / 2
                is_sel, is_hov = item == self._selected, row == self._hover_row
                if is_hov or is_sel:
                    draw_box(lc, 6, y1 + 1, pw - rpad - 6, self.ROW_H - 2, 6, fill=COLORS["surface_hover"] if is_hov else "#192836")
                if is_sel:
                    lc.create_text(17, mid, text="✓", fill=COLORS["border_focus"], font=(FONT_FAMILY, 9, "bold"))
                disp = truncate_text(item, max(12, int((pw - rpad - 34) / 6.3)))
                lc.create_text(29, mid, text=disp, anchor="w", fill=COLORS["text"] if (is_sel or is_hov) else COLORS["text_secondary"], font=(FONT_FAMILY, 9, "bold" if is_sel else "normal"))
            if has_scroll:
                th = max(24, int((ph - pad_y * 2 - 4) * (vis / n)))
                ty = pad_y + 2 + int(((ph - pad_y * 2 - 4) - th) * (self._scroll_offset / max(1, max_sc)))
                draw_box(lc, pw - 9, pad_y + 2, 4, ph - pad_y * 2 - 4, 2, fill="#1E2733")
                draw_box(lc, pw - 9, ty, 4, th, 2, fill="#3D4E63")

        def row_at(y: int) -> int:
            r = int((y - pad_y) / self.ROW_H)
            return r if 0 <= r < vis else -1

        def on_wheel(e):
            if has_scroll:
                off = max(0, min(max_sc, self._scroll_offset + (-1 if e.delta > 0 else 1)))
                if off != self._scroll_offset:
                    self._scroll_offset = off
                    render()

        def on_pick(e):
            r = row_at(e.y)
            if 0 <= r < vis and self._scroll_offset + r < n:
                self._selected = self._items[self._scroll_offset + r]
                self._close_popup()
                if self._on_select:
                    self._on_select(self._selected)

        lc.bind("<Motion>", lambda e: (setattr(self, "_hover_row", row_at(e.y)), render()) if row_at(e.y) != self._hover_row else None)
        lc.bind("<Leave>", lambda _e: (setattr(self, "_hover_row", -1), render()))
        lc.bind("<ButtonRelease-1>", on_pick)
        lc.bind("<MouseWheel>", on_wheel)
        pop.bind("<MouseWheel>", on_wheel)
        pop.bind("<Escape>", self._close_popup)
        render()
        self._redraw()

    def _redraw(self):
        self.delete("all")
        is_open = bool(self._popup and self._popup.winfo_exists())
        if self._disabled or not self._items:
            fill, border, fg, arr = COLORS["surface_dark"], "#242D39", COLORS["text_disabled"], COLORS["text_disabled"]
        elif is_open or self._hovered:
            fill, border, fg, arr = COLORS["surface_hover"], COLORS["border_focus"], COLORS["text"], (COLORS["border_focus"] if is_open else COLORS["text"])
        else:
            fill, border, fg, arr = COLORS["surface"], COLORS["border_strong"], COLORS["text"], COLORS["text_secondary"]
        draw_box(self, 1, 1, self._cw - 2, self._ch - 2, 7, fill=fill, border=border)
        self.create_text(11, self._ch / 2, text=truncate_text(self._selected or self._placeholder, max(10, int((self._cw - 32) / 6.5))), anchor="w", fill=fg, font=(FONT_FAMILY, 9))
        self.create_text(self._cw - 13, self._ch / 2, text="▴" if is_open else "▾", fill=arr, font=(FONT_FAMILY, 9))


class PlaylistChecklist(Canvas):
    """Scrollable dark checklist capped to 5 visible rows with thumbnails and draggable scrollbar."""

    HEADER_H = 30
    ROW_H = 44
    MAX_VISIBLE = 5
    THUMB_W = 56
    THUMB_H = 32

    def __init__(self, parent, width: int, height: int, on_change=None, bg=COLORS["surface_dark"]):
        super().__init__(parent, width=width, height=height, bg=bg, highlightthickness=0, bd=0)
        self._cw, self._ch = width, height
        self._on_change = on_change
        self._items: list[dict] = []
        self._checked: list[bool] = []
        self._thumbs: dict[int, tuple[PhotoImage, PhotoImage]] = {}
        self._scroll_offset = 0
        self._hover_row = -1
        self._hover_toggle = False
        self._disabled = False
        self._dragging_sb = False
        self._list_top = self.HEADER_H + 4
        self._vis_rows = min(self.MAX_VISIBLE, max(1, (height - self._list_top - 6) // self.ROW_H))

        self.bind("<Motion>", self._on_motion)
        self.bind("<Leave>", self._on_leave)
        self.bind("<ButtonPress-1>", self._on_press)
        self.bind("<B1-Motion>", self._on_drag)
        self.bind("<ButtonRelease-1>", self._on_click)
        self.bind("<MouseWheel>", self._on_wheel)
        self._redraw()

    def set_items(self, items: list[dict]):
        self._items = list(items)
        self._checked = [True] * len(self._items)
        self._thumbs.clear()
        self._scroll_offset = 0
        self._hover_row = -1
        self._hover_toggle = False
        self._redraw()
        self._notify()

    def set_item_thumbnail(self, idx: int, normal: PhotoImage, dimmed: PhotoImage):
        if 0 <= idx < len(self._items):
            self._thumbs[idx] = (normal, dimmed)
            if self._scroll_offset <= idx < self._scroll_offset + self._vis_rows:
                self._redraw()

    def set_disabled(self, disabled: bool):
        self._disabled = disabled
        self.configure(cursor="arrow" if disabled else "hand2")
        self._redraw()

    def get_selected_items(self) -> list[dict]:
        return [it for it, chk in zip(self._items, self._checked) if chk]

    def selected_count(self) -> int:
        return sum(1 for c in self._checked if c)

    def _notify(self):
        if self._on_change:
            self._on_change(self.selected_count(), len(self._items))

    def _row_at(self, y: int) -> int:
        if y < self._list_top:
            return -1
        r = (y - self._list_top) // self.ROW_H
        return r if 0 <= r < self._vis_rows and (self._scroll_offset + r) < len(self._items) else -1

    def _in_toggle_all(self, x: int, y: int) -> bool:
        return 4 <= y <= self.HEADER_H and x >= self._cw - 98

    def _on_motion(self, e):
        if self._disabled:
            return
        hov_t = self._in_toggle_all(e.x, e.y)
        hov_r = -1 if hov_t else self._row_at(e.y)
        if hov_t != self._hover_toggle or hov_r != self._hover_row:
            self._hover_toggle, self._hover_row = hov_t, hov_r
            self.configure(cursor="hand2" if (hov_t or hov_r >= 0) else "arrow")
            self._redraw()

    def _on_leave(self, _e):
        if self._hover_toggle or self._hover_row != -1:
            self._hover_toggle, self._hover_row = False, -1
            self._redraw()

    def _in_scrollbar(self, x: int, y: int) -> bool:
        return len(self._items) > self._vis_rows and x >= self._cw - 16 and y >= self._list_top

    def _scroll_to_y(self, y: int):
        n = len(self._items)
        if n <= self._vis_rows:
            return
        track_top = self._list_top + 2
        track_h = max(1, self._ch - track_top - 8)
        frac = max(0.0, min(1.0, (y - track_top) / track_h))
        max_sc = n - self._vis_rows
        off = int(round(frac * max_sc))
        if off != self._scroll_offset:
            self._scroll_offset = off
            self._redraw()

    def _on_press(self, e):
        if self._in_scrollbar(e.x, e.y):
            self._dragging_sb = True
            self._scroll_to_y(e.y)

    def _on_drag(self, e):
        if self._dragging_sb:
            self._scroll_to_y(e.y)

    def _on_click(self, e):
        if self._dragging_sb:
            self._dragging_sb = False
            return
        if self._disabled or not self._items:
            return
        if self._in_toggle_all(e.x, e.y):
            all_on = self.selected_count() == len(self._items)
            self._checked = [not all_on] * len(self._items)
            self._redraw()
            self._notify()
            return
        r = self._row_at(e.y)
        if r >= 0:
            idx = self._scroll_offset + r
            if 0 <= idx < len(self._checked):
                self._checked[idx] = not self._checked[idx]
                self._redraw()
                self._notify()

    def _on_wheel(self, e):
        n = len(self._items)
        if n > self._vis_rows:
            max_sc = n - self._vis_rows
            off = max(0, min(max_sc, self._scroll_offset + (-1 if e.delta > 0 else 1)))
            if off != self._scroll_offset:
                self._scroll_offset = off
                self._redraw()

    def _redraw(self):
        self.delete("all")
        draw_box(self, 0, 0, self._cw, self._ch, 9, fill=COLORS["surface_dark"], border=COLORS["border"])

        total = len(self._items)
        sel = self.selected_count()
        self.create_text(
            12, self.HEADER_H / 2,
            text=f"Videos to download  •  {sel} of {total} selected",
            anchor="w",
            fill=COLORS["text"] if not self._disabled else COLORS["text_muted"],
            font=(FONT_FAMILY, 8, "bold"),
        )
        all_on = total > 0 and sel == total
        toggle_lbl = "Deselect all" if all_on else "Select all"
        toggle_col = COLORS["text_disabled"] if self._disabled else ("#25A3D8" if self._hover_toggle else COLORS["border_focus"])
        self.create_text(self._cw - 12, self.HEADER_H / 2, text=toggle_lbl, anchor="e", fill=toggle_col, font=(FONT_FAMILY, 8, "bold"))
        self.create_line(1, self.HEADER_H, self._cw - 1, self.HEADER_H, fill=COLORS["divider"], width=1)

        has_scroll = total > self._vis_rows
        rpad = 18 if has_scroll else 10
        max_sc = max(1, total - self._vis_rows)

        for row in range(self._vis_rows):
            idx = self._scroll_offset + row
            if idx >= total:
                break
            item = self._items[idx]
            checked = self._checked[idx]
            y1 = self._list_top + row * self.ROW_H
            mid = y1 + self.ROW_H / 2

            if row == self._hover_row and not self._disabled:
                draw_box(self, 6, y1 + 1, self._cw - rpad - 6, self.ROW_H - 2, 6, fill=COLORS["surface_hover"])

            # Checkbox (16x16 rounded)
            cb_x, cb_y = 12, int(mid - 8)
            if checked:
                cb_fill = COLORS["border_focus"] if not self._disabled else "#1B465B"
                draw_box(self, cb_x, cb_y, 16, 16, 4, fill=cb_fill)
                self.create_text(cb_x + 8, mid, text="✓", fill="#FFFFFF" if not self._disabled else COLORS["text_muted"], font=(FONT_FAMILY, 8, "bold"))
            else:
                draw_box(self, cb_x, cb_y, 16, 16, 4, fill=COLORS["surface_active"], border=COLORS["border_strong"] if not self._disabled else COLORS["border"])

            # Per-video 16:9 thumbnail (56x32 rounded)
            tx, ty = 36, int(mid - self.THUMB_H / 2)
            thumb_pair = self._thumbs.get(idx)
            if thumb_pair is not None:
                img = thumb_pair[0] if (checked and not self._disabled) else thumb_pair[1]
                self.create_image(tx, ty, anchor="nw", image=img)
            else:
                draw_box(self, tx, ty, self.THUMB_W, self.THUMB_H, 5, fill=COLORS["surface_active"], border=COLORS["border"])
                self.create_text(tx + self.THUMB_W / 2, mid, text="▶", fill=COLORS["text_muted"], font=(FONT_FAMILY, 8))

            # Title + "#idx • duration" subtitle
            text_x = tx + self.THUMB_W + 10
            title_avail = self._cw - rpad - text_x - 6
            title_txt = truncate_text(item.get("title", f"Video {idx + 1}"), max(14, int(title_avail / 6.3)))
            t_col = (COLORS["text"] if checked else COLORS["text_muted"]) if not self._disabled else COLORS["text_muted"]
            self.create_text(text_x, mid - 7, text=title_txt, anchor="w", fill=t_col, font=(FONT_FAMILY, 9))

            dur = item.get("duration_str", "")
            meta_txt = f"#{idx + 1}  •  {dur}" if dur else f"#{idx + 1}"
            self.create_text(text_x, mid + 9, text=meta_txt, anchor="w", fill=COLORS["text_muted"], font=(FONT_FAMILY, 7))

        if has_scroll:
            track_top = self._list_top + 2
            track_h = self._ch - track_top - 8
            th = max(24, int(track_h * (self._vis_rows / total)))
            ty = track_top + int((track_h - th) * (self._scroll_offset / max_sc))
            draw_box(self, self._cw - 10, track_top, 5, track_h, 2.5, fill="#1E2733")
            draw_box(self, self._cw - 10, ty, 5, th, 2.5, fill=COLORS["border_focus"] if not self._disabled else "#3D4E63")


def make_thumbnail_photo(image_bytes: bytes | None, w: int, h: int, radius: int = 8, dim: bool = False) -> PhotoImage | None:
    """Decode JPEG/WebP/PNG bytes via Pillow into a rounded 16:9 anti-aliased PhotoImage."""
    if not image_bytes or Image is None:
        return None
    try:
        src = Image.open(io.BytesIO(image_bytes)).convert("RGBA")
        fitted = ImageOps.fit(src, (w, h), method=Image.Resampling.LANCZOS)
        if dim:
            bg = Image.new("RGBA", (w, h), (*_hex_rgb(COLORS["surface_dark"]), 255))
            fitted = Image.blend(bg, fitted, 0.42)
        # 2x supersampled rounded-rectangle alpha mask for crisp corners
        mask = Image.new("L", (w * 2, h * 2), 0)
        draw = ImageDraw.Draw(mask)
        draw.rounded_rectangle((0, 0, w * 2 - 1, h * 2 - 1), radius=radius * 2, fill=255)
        mask = mask.resize((w, h), Image.Resampling.LANCZOS)
        fitted.putalpha(mask)
        buf = io.BytesIO()
        fitted.save(buf, format="PNG")
        return PhotoImage(data=buf.getvalue())
    except Exception:
        return None


class GradientProgressBar(Canvas):
    def __init__(self, parent, width=362, height=10, bg=COLORS["bg"]):
        super().__init__(parent, width=width, height=height, bg=bg, highlightthickness=0, bd=0)
        self._cw, self._ch, self._percent, self._last_fw = width, height, 0.0, 0
        self._redraw()

    def set_progress(self, percent: float):
        val = max(0.0, min(100.0, float(percent)))
        fw = 0 if val <= 0 else min(self._cw, max(self._ch, int(self._cw * (val / 100.0))))
        if fw != self._last_fw or val in (0.0, 100.0):
            self._percent, self._last_fw = val, fw
            self._redraw()

    def _redraw(self):
        self.delete("all")
        r = self._ch / 2.0
        draw_box(self, 0, 0, self._cw, self._ch, r, fill=COLORS["track"])
        if self._percent > 0:
            fw = min(self._cw, max(self._ch, int(self._cw * (self._percent / 100.0))))
            c_end = lerp_color(COLORS["grad_start"], COLORS["grad_end"], fw / max(1, self._cw))
            draw_box(self, 0, 0, fw, self._ch, r, grad=(COLORS["grad_start"], c_end), cache=(fw == self._cw))


class DarkDialog:
    BADGES = {"info": "#0F6A91", "success": "#1E8E5A", "warning": "#D96B1B", "error": "#C9404A", "question": "#0F6A91"}

    def __init__(self, parent: Tk, title: str, message: str, kind="info", confirm_text="OK", cancel_text: str | None = None):
        self.result, self._parent = False, parent
        w = 390
        lines = sum(max(1, (len(line) // 42) + 1) for line in message.split("\n"))
        h = 124 + max(36, min(140, lines * 19 + 8))

        parent.update_idletasks()
        px = parent.winfo_rootx() + (parent.winfo_width() - w) // 2
        py = parent.winfo_rooty() + (parent.winfo_height() - h) // 2

        self.win = Toplevel(parent)
        self.win.overrideredirect(True)
        self.win.configure(bg=COLORS["bg"])
        self.win.geometry(f"{w}x{h}+{px}+{py}")
        self.win.transient(parent)

        c = Canvas(self.win, width=w, height=h, bg=COLORS["surface_dark"], highlightthickness=1, highlightbackground=COLORS["border_strong"], bd=0)
        c.place(x=0, y=0, width=w, height=h)
        draw_box(c, 0, 0, w, 3, 0, grad=(COLORS["grad_start"], COLORS["grad_end"]))
        c.create_image(35, 35, image=make_badge_photo(28, kind, bg_hex=self.BADGES.get(kind, "#0F6A91")))
        c.create_text(60, 35, text=title, anchor="w", fill=COLORS["text"], font=(FONT_FAMILY, 10, "bold"))
        make_icon_btn(c, w - 38, 20, "✕", COLORS["close_hover"], lambda: self._finish(False), bg=COLORS["surface_dark"], w=26, h=26, font_size=8)
        c.create_text(60, 58, text=message, anchor="nw", width=w - 84, fill=COLORS["text_secondary"], font=(FONT_FAMILY, 9))
        c.create_line(20, h - 56, w - 20, h - 56, fill=COLORS["divider"], width=1)

        StyledButton(c, confirm_text, 88, 30, 7, "gradient", lambda: self._finish(True), COLORS["surface_dark"]).place(x=w - 108, y=h - 44)
        if cancel_text:
            StyledButton(c, cancel_text, 88, 30, 7, "secondary", lambda: self._finish(False), COLORS["surface_dark"]).place(x=w - 206, y=h - 44)

        make_draggable(c, self.win)
        self.win.bind("<Return>", lambda _e: self._finish(True))
        self.win.bind("<Escape>", lambda _e: self._finish(False))
        apply_rounded_corners(self.win)
        self.win.lift(parent)
        self.win.attributes("-topmost", True)
        self.win.grab_set()
        self.win.focus_force()
        parent.wait_window(self.win)

    def _finish(self, confirmed: bool):
        self.result = confirmed
        try:
            self.win.grab_release()
            self.win.destroy()
        except Exception:
            pass
        try:
            if self._parent.winfo_exists():
                self._parent.lift()
                self._parent.focus_force()
        except Exception:
            pass

    @classmethod
    def show(cls, parent: Tk, title: str, message: str, kind="info"):
        cls(parent, title, message, kind=kind)

    @classmethod
    def confirm(cls, parent: Tk, title: str, message: str, confirm_text="Exit", cancel_text="Stay") -> bool:
        return cls(parent, title, message, kind="question", confirm_text=confirm_text, cancel_text=cancel_text).result
