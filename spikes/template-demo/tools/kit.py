#!/usr/bin/env python3
"""Small vector-ish drawing kit used by generate_materials.py (PIL only)."""
import math
import numpy as np
from PIL import Image, ImageDraw, ImageFont, ImageFilter

W, H, S = 1080, 1920, 2
CJK = "/usr/share/fonts/noto-cjk/NotoSansCJK-VF.otf.ttc"
LATIN = "/usr/share/fonts/liberation/LiberationSans-Bold.ttf"


def p(v):
    return int(round(v * S))


def rgb(hexstr, a=255):
    h = hexstr.lstrip("#")
    return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), a)


def lerp(c1, c2, t):
    return tuple(int(round(c1[i] + (c2[i] - c1[i]) * t)) for i in range(len(c1)))


_font_cache = {}


def font(size, weight="Bold"):
    key = (round(size, 1), weight)
    if key in _font_cache:
        return _font_cache[key]
    try:
        f = ImageFont.truetype(CJK, p(size), index=2)
        try:
            f.set_variation_by_name(weight)
        except Exception:
            pass
    except Exception:
        f = ImageFont.truetype(LATIN, p(size))
    _font_cache[key] = f
    return f


def gradient_layer(w, h, top, bottom, horizontal=False):
    a = np.zeros((h, w, 4), dtype=np.uint8)
    steps = w if horizontal else h
    t = np.linspace(0, 1, steps)
    for i in range(3):
        vals = np.clip(top[i] + (bottom[i] - top[i]) * t, 0, 255).astype(np.uint8)
        if horizontal:
            a[:, :, i] = vals[None, :]
        else:
            a[:, :, i] = vals[:, None]
    a[:, :, 3] = 255
    return Image.fromarray(a, "RGBA")


class Game:
    def __init__(self, top="#141d38", bottom="#2b4472", scene=None):
        self.img = gradient_layer(p(W), p(H), rgb(top), rgb(bottom))
        self.d = ImageDraw.Draw(self.img, "RGBA")
        self.templates = []
        if scene in ("sky", "battle", "victory", "event"):
            self._decor(scene)

    def _decor(self, scene):
        d = self.d
        # soft sun/moon glow
        for r, a in ((360, 16), (250, 22), (160, 30)):
            d.ellipse([p(760 - r), p(300 - r), p(760 + r), p(300 + r)], fill=(255, 210, 120, a))
        # layered mountain / cloud silhouettes
        cols = [(28, 44, 78, 140), (22, 34, 62, 180), (16, 26, 48, 230)] if scene != "battle" else \
               [(58, 36, 52, 160), (42, 26, 40, 200), (26, 18, 30, 240)]
        for k, col in enumerate(cols):
            pts = [(0, H)]
            seed = 13 * (k + 3) + (7 if scene == "event" else 0)
            for i in range(0, 13):
                x = i * 90
                y = 980 + k * 70 - 90 * abs(math.sin(i * 0.7 + seed)) - 30 * math.sin(i * 1.9 + k)
                pts.append((x, y))
            pts += [(W, H)]
            d.polygon([(p(x), p(y)) for x, y in pts], fill=col)
        # drifting sparkles
        import random
        rnd = random.Random(91 + len(scene))
        for _ in range(40):
            x = rnd.uniform(20, W - 20)
            y = rnd.uniform(140, 1050)
            r = rnd.uniform(1.5, 4.5)
            d.ellipse([p(x - r), p(y - r), p(x + r), p(y + r)], fill=(255, 244, 200, rnd.randint(40, 150)))

    # ---------- primitives ----------
    def rrect(self, box, radius=12, fill=None, outline=None, width=1):
        self.d.rounded_rectangle([p(box[0]), p(box[1]), p(box[2]), p(box[3])],
                                 radius=p(radius), fill=fill, outline=outline, width=max(1, p(width)))

    def grad_rrect(self, box, radius, top, bottom, outline=None, width=2, horizontal=False):
        x0, y0, x1, y1 = [p(v) for v in box]
        w, h = x1 - x0, y1 - y0
        layer = gradient_layer(w, h, top, bottom, horizontal)
        mask = Image.new("L", (w, h), 0)
        ImageDraw.Draw(mask).rounded_rectangle([0, 0, w - 1, h - 1], radius=p(radius), fill=255)
        self.img.paste(layer, (x0, y0), mask)
        if outline:
            self.d.rounded_rectangle([x0, y0, x1, y1], radius=p(radius), outline=outline, width=max(1, p(width)))

    def circle(self, cx, cy, r, fill=None, outline=None, width=1):
        self.d.ellipse([p(cx - r), p(cy - r), p(cx + r), p(cy + r)], fill=fill, outline=outline, width=max(1, p(width)))

    def ellipse(self, box, fill=None, outline=None, width=1):
        self.d.ellipse([p(v) for v in box], fill=fill, outline=outline, width=max(1, p(width)))

    def line(self, pts, fill, width=2):
        self.d.line([(p(x), p(y)) for x, y in pts], fill=fill, width=max(1, p(width)), joint="curve")

    def polygon(self, pts, fill=None, outline=None, width=1):
        self.d.polygon([(p(x), p(y)) for x, y in pts], fill=fill, outline=outline, width=max(1, p(width)))

    def text(self, x, y, s, size=32, fill=(255, 255, 255, 255), anchor="la", weight="Bold",
             shadow=True, stroke=0):
        f = font(size, weight)
        if shadow:
            off = max(1.5, size * 0.07)
            self.d.text((p(x + off), p(y + off)), s, font=f, fill=(0, 0, 0, 150), anchor=anchor,
                        stroke_width=p(stroke), stroke_fill=(0, 0, 0, 150))
        self.d.text((p(x), p(y)), s, font=f, fill=fill, anchor=anchor,
                    stroke_width=p(stroke), stroke_fill=fill)

    def glow(self, cx, cy, r, color, strength=50):
        for k in range(4, 0, -1):
            rr = r * k / 4
            a = int(strength * (1 - (k - 1) / 4) + 6)
            self.d.ellipse([p(cx - rr), p(cy - rr), p(cx + rr), p(cy + rr)], fill=color[:3] + (a,))

    # ---------- game UI components ----------
    def button(self, box, label, style="gold", size=32, icon=None, mark=False):
        palettes = {
            "gold": ("#ffc84a", "#e88414", "#5a2c08", "#fff2b0"),
            "blue": ("#57b8ff", "#1f63d8", "#0c2a66", "#d6f0ff"),
            "green": ("#7ee06b", "#259d54", "#0c4028", "#e0ffd0"),
            "red": ("#ff8068", "#c92a36", "#4d0e18", "#ffe0d8"),
            "purple": ("#c48bff", "#6c36d6", "#2a1160", "#f0dcff"),
            "dark": ("#3d5a8c", "#1c2c4c", "#0b152b", "#b8d0ff"),
        }
        top, bottom, outline, hi = [rgb(c) for c in palettes[style]]
        x0, y0, x1, y1 = box
        self.rrect((x0 - 3, y0 + 4, x1 - 3, y1 + 7), (y1 - y0) / 2, fill=(0, 0, 0, 90))
        self.grad_rrect(box, (y1 - y0) / 2, top, bottom, outline=outline, width=2.5)
        self.rrect((x0 + 10, y0 + 4, x1 - 10, y0 + (y1 - y0) * 0.42), (y1 - y0) * 0.22, fill=(255, 255, 255, 46))
        if label:
            self.text((x0 + x1) / 2 + (10 if icon else 0), (y0 + y1) / 2 - 1, label, size=size,
                      fill=(255, 255, 255, 255), anchor="mm", stroke=2)
        if icon == "sword":
            icon_sword(self, x0 + 46, (y0 + y1) / 2, (y1 - y0) * 0.74)
        elif icon == "chest":
            icon_chest(self, x0 + 46, (y0 + y1) / 2, (y1 - y0) * 0.8)
        elif icon == "play":
            self.polygon([(x0 + 34, (y0 + y1) / 2 - 15), (x0 + 34, (y0 + y1) / 2 + 15), (x0 + 58, (y0 + y1) / 2)],
                         fill=(255, 255, 255, 235))
        if mark:
            self.templates.append(("mark", box))
        return box

    def pill(self, box, label, icon=None, fill=(12, 22, 44, 185), size=26, outline=(120, 160, 230, 120)):
        self.rrect(box, (box[3] - box[1]) / 2, fill=fill, outline=outline, width=1.5)
        cy = (box[1] + box[3]) / 2
        if icon == "coin":
            icon_coin(self, box[0] + 28, cy, 34)
        elif icon == "gem":
            icon_gem(self, box[0] + 28, cy, 33, "#7be3ff", "#2766d8")
        elif icon == "clock":
            self.circle(box[0] + 28, cy, 14, fill=(230, 240, 255, 255))
            self.line([(box[0] + 28, cy), (box[0] + 28, cy - 8)], (30, 50, 90, 255), 3)
            self.line([(box[0] + 28, cy), (box[0] + 35, cy + 3)], (30, 50, 90, 255), 3)
        self.text(box[0] + (52 if icon else 18), cy - 1, label, size=size, anchor="lm")

    def top_bar(self, title=None, coin="12,480", gem="320"):
        self.rrect((0, 0, W, 126), 0, fill=(8, 14, 30, 205))
        self.line([(0, 126), (W, 126)], (130, 170, 250, 110), 2)
        # avatar frame
        self.circle(72, 66, 42, fill=(20, 34, 66, 255), outline=(245, 200, 96, 255), width=4)
        self.circle(72, 58, 15, fill=(255, 216, 178, 255))
        self.polygon([(44, 98), (58, 74), (72, 82), (86, 74), (100, 98)], fill=(72, 130, 230, 255))
        self.text(128, 44, "Lv. 36  星野", size=28, anchor="lm")
        bar_x, bar_y, bar_w = 128, 78, 160
        self.rrect((bar_x, bar_y, bar_x + bar_w, bar_y + 12), 6, fill=(30, 44, 72, 255))
        self.rrect((bar_x, bar_y, bar_x + bar_w * 0.68, bar_y + 12), 6, fill=(86, 220, 156, 255))
        self.pill((588, 34, 808, 92), coin, icon="coin", size=25)
        self.pill((828, 34, 1036, 92), gem, icon="gem", size=25)
        if title:
            self.text(60, 176, title, size=50, weight="Black", stroke=2)

    def panel(self, box, radius=28, fill=(14, 24, 48, 218), outline=(120, 156, 230, 130), accent=True):
        self.rrect((box[0], box[1] + 5, box[2], box[3] + 8), radius, fill=(0, 0, 0, 65))
        self.rrect(box, radius, fill=fill, outline=outline, width=2)
        if accent:
            self.line([(box[0] + radius, box[1] + 3), (box[2] - radius, box[1] + 3)], (160, 200, 255, 70), 2)

    def crop(self, img, box, name, kind="normal"):
        # Crop is cut from the final 1080x1920 screenshot, so ground truth is exact.
        x0, y0, x1, y1 = [int(round(v)) for v in box]
        self.templates.append((name, (x0, y0, x1 - x0, y1 - y0), kind))

    def render(self):
        return self.img.resize((W, H), Image.Resampling.LANCZOS).convert("RGB")


# ---------- icons (drawn inside a square of side ~size centered at cx,cy) ----------
def icon_sword(g, cx, cy, sz):
    s = sz / 2
    g.polygon([(cx + 0.55 * s, cy - 0.9 * s), (cx + 0.8 * s, cy - 0.65 * s), (cx - 0.15 * s, cy + 0.35 * s),
               (cx - 0.45 * s, cy + 0.2 * s)], fill=(235, 245, 255, 255), outline=(120, 150, 190, 255), width=2)
    g.line([(cx - 0.55 * s, cy + 0.1 * s), (cx - 0.1 * s, cy + 0.55 * s)], rgb("#ffd35a"), max(3, s * 0.16))
    g.line([(cx - 0.28 * s, cy + 0.38 * s), (cx - 0.72 * s, cy + 0.82 * s)], rgb("#8a4b20"), max(3, s * 0.16))
    g.circle(cx - 0.78 * s, cy + 0.88 * s, s * 0.13, fill=rgb("#ffd35a"))


def icon_coin(g, cx, cy, sz):
    r = sz / 2
    g.circle(cx, cy, r, fill=rgb("#b86a0c"), outline=rgb("#5c2f04"), width=2)
    g.circle(cx, cy, r * 0.84, fill=rgb("#ffd24a"), outline=rgb("#ffe9a0"), width=2)
    g.polygon([(cx, cy - r * 0.5), (cx + r * 0.42, cy), (cx, cy + r * 0.5), (cx - r * 0.42, cy)],
              fill=rgb("#fff2b0"), outline=rgb("#b86a0c"), width=1)


def icon_gem(g, cx, cy, sz, light="#7be3ff", dark="#2766d8"):
    r = sz / 2
    lc, dc = rgb(light), rgb(dark)
    g.polygon([(cx - 0.55 * r, cy - 0.45 * r), (cx, cy - 0.85 * r), (cx + 0.55 * r, cy - 0.45 * r),
               (cx + 0.35 * r, cy + 0.65 * r), (cx, cy + 0.95 * r), (cx - 0.35 * r, cy + 0.65 * r)],
              fill=dc, outline=rgb("#e0f8ff"), width=2)
    g.polygon([(cx - 0.55 * r, cy - 0.45 * r), (cx, cy - 0.85 * r), (cx - 0.1 * r, cy - 0.1 * r), (cx - 0.45 * r, cy + 0.1 * r)],
              fill=lc[:3] + (235,))
    g.line([(cx - 0.55 * r, cy - 0.45 * r), (cx + 0.55 * r, cy - 0.45 * r)], rgb("#d8f8ff"), 2)
    g.line([(cx + 0.55 * r, cy - 0.45 * r), (cx + 0.35 * r, cy + 0.65 * r)], rgb("#a4eeff"), 2)
    g.line([(cx - 0.1 * r, cy - 0.1 * r), (cx, cy + 0.95 * r)], rgb("#a4eeff"), 2)


def icon_chest(g, cx, cy, sz):
    s = sz / 2
    g.grad_rrect((cx - s, cy - 0.25 * s, cx + s, cy + 0.85 * s), s * 0.22, rgb("#d9903a"), rgb("#7a3c14"),
                 outline=rgb("#3e1c06"), width=3)
    g.grad_rrect((cx - s, cy - 0.8 * s, cx + s, cy + 0.05 * s), s * 0.45, rgb("#ffbe56"), rgb("#c26a1e"),
                 outline=rgb("#3e1c06"), width=3)
    for dx in (-0.55, 0.55):
        g.rrect((cx + dx * s - 0.13 * s, cy - 0.82 * s, cx + dx * s + 0.13 * s, cy + 0.87 * s), s * 0.08,
                fill=rgb("#ffe08a"), outline=rgb("#8a4a14"), width=2)
    g.rrect((cx - 0.28 * s, cy - 0.14 * s, cx + 0.28 * s, cy + 0.36 * s), s * 0.12, fill=rgb("#ffe680"),
            outline=rgb("#5a2c08"), width=3)
    g.circle(cx, cy + 0.06 * s, s * 0.09, fill=rgb("#5a2c08"))


def icon_bag(g, cx, cy, sz):
    s = sz / 2
    g.line([(cx - 0.4 * s, cy - 0.55 * s), (cx - 0.25 * s, cy - 0.95 * s)], rgb("#ffd35a"), s * 0.16)
    g.line([(cx + 0.4 * s, cy - 0.55 * s), (cx + 0.25 * s, cy - 0.95 * s)], rgb("#ffd35a"), s * 0.16)
    g.grad_rrect((cx - 0.85 * s, cy - 0.55 * s, cx + 0.85 * s, cy + 0.9 * s), s * 0.35, rgb("#c77a3a"), rgb("#6b3414"),
                 outline=rgb("#321404"), width=3)
    g.rrect((cx - 0.85 * s, cy - 0.55 * s, cx + 0.85 * s, cy - 0.05 * s), s * 0.28, fill=rgb("#e6a24c"),
            outline=rgb("#321404"), width=3)
    g.circle(cx, cy + 0.1 * s, s * 0.2, fill=rgb("#ffd35a"), outline=rgb("#5a2c08"), width=3)
    g.polygon([(cx, cy - 0.02 * s), (cx + 0.13 * s, cy + 0.13 * s), (cx, cy + 0.28 * s), (cx - 0.13 * s, cy + 0.13 * s)],
              fill=rgb("#fff2b0"))


def icon_potion(g, cx, cy, sz, liquid="#ff5470", glow="#ffd0d8"):
    s = sz / 2
    g.rrect((cx - 0.26 * s, cy - 0.95 * s, cx + 0.26 * s, cy - 0.55 * s), s * 0.12, fill=rgb("#d6c6aa"),
            outline=rgb("#4e3820"), width=3)
    g.rrect((cx - 0.32 * s, cy - 1.0 * s, cx + 0.32 * s, cy - 0.84 * s), s * 0.08, fill=rgb("#8a5a2b"),
            outline=rgb("#3e240e"), width=2)
    g.circle(cx, cy + 0.25 * s, s * 0.78, fill=rgb("#bfe6ff", 220), outline=rgb("#4e3820"), width=4)
    g.ellipse((cx - 0.64 * s, cy + 0.02 * s, cx + 0.64 * s, cy + 0.86 * s), fill=rgb(liquid))
    g.ellipse((cx - 0.45 * s, cy - 0.2 * s, cx - 0.2 * s, cy - 0.02 * s), fill=rgb(glow))


def icon_star(g, cx, cy, r, fill="#ffd95a", outline="#8a5200"):
    pts = []
    for i in range(10):
        ang = -math.pi / 2 + i * math.pi / 5
        rr = r if i % 2 == 0 else r * 0.45
        pts.append((cx + rr * math.cos(ang), cy + rr * math.sin(ang)))
    g.polygon(pts, fill=rgb(fill), outline=rgb(outline), width=2.5)


def icon_hero(g, cx, cy, r, style="knight"):
    palettes = {
        "knight": ("#ffd7a8", "#5da8ff", "#d9e8ff", "#c48a2a"),
        "mage": ("#ffe0c2", "#a56bff", "#e6d4ff", "#4b2a8a"),
        "archer": ("#ffd7a8", "#50d39a", "#d4ffe8", "#1d6b4f"),
        "priest": ("#ffe4cf", "#ff8fa8", "#ffe0ea", "#8a3958"),
        "rogue": ("#f2d0b0", "#525a78", "#cfd6ee", "#222840"),
        "dragon": ("#ffd0a0", "#f2643c", "#ffd9c8", "#8a2a12"),
    }
    skin, cloth, hi, dark = [rgb(c) for c in palettes.get(style, palettes["knight"])]
    g.circle(cx, cy, r, fill=rgb("#101a32"), outline=rgb("#f5c860"), width=max(2, r * 0.08))
    g.circle(cx, cy, r * 0.88, fill=dark)
    # shoulders
    g.ellipse((cx - r * 0.78, cy + r * 0.28, cx + r * 0.78, cy + r * 1.45), fill=cloth)
    g.ellipse((cx - r * 0.32, cy + r * 0.2, cx + r * 0.32, cy + r * 0.62), fill=skin)
    # hair / hood
    if style in ("mage", "rogue", "priest"):
        g.ellipse((cx - r * 0.58, cy - r * 0.68, cx + r * 0.58, cy + r * 0.44), fill=hi if style == "priest" else cloth)
        g.ellipse((cx - r * 0.32, cy - r * 0.36, cx + r * 0.32, cy + r * 0.34), fill=skin)
    else:
        g.ellipse((cx - r * 0.4, cy - r * 0.5, cx + r * 0.4, cy + r * 0.32), fill=skin)
        g.ellipse((cx - r * 0.44, cy - r * 0.58, cx + r * 0.44, cy - r * 0.22), fill=hi if style == "knight" else cloth)
    if style == "knight":
        g.rrect((cx - r * 0.34, cy - r * 0.62, cx + r * 0.34, cy - r * 0.36), r * 0.1, fill=hi, outline=dark, width=2)
    if style in ("mage", "priest"):
        g.polygon([(cx - r * 0.38, cy - r * 0.5), (cx, cy - r * 1.0), (cx + r * 0.38, cy - r * 0.5)], fill=cloth,
                  outline=hi, width=2)
    # eyes
    for dx in (-0.13, 0.13):
        g.ellipse((cx + dx * r - r * 0.05, cy - r * 0.06, cx + dx * r + r * 0.05, cy + r * 0.05), fill=rgb("#2a1a1a"))


def icon_scroll(g, cx, cy, sz):
    s = sz / 2
    g.rrect((cx - 0.65 * s, cy - 0.8 * s, cx + 0.65 * s, cy + 0.8 * s), s * 0.12, fill=rgb("#f2dfb2"),
            outline=rgb("#6b4a20"), width=3)
    for x in (-0.65, 0.65):
        g.rrect((cx + x * s - 0.12 * s, cy - 0.92 * s, cx + x * s + 0.12 * s, cy + 0.92 * s), s * 0.1,
                fill=rgb("#b9793a"), outline=rgb("#4d2c0e"), width=2)
    for dy in (-0.4, -0.05, 0.3):
        g.line([(cx - 0.38 * s, cy + dy * s), (cx + 0.38 * s, cy + dy * s)], rgb("#8a5a30"), 3)


def icon_mail(g, cx, cy, sz):
    s = sz / 2
    g.rrect((cx - 0.9 * s, cy - 0.6 * s, cx + 0.9 * s, cy + 0.65 * s), s * 0.14, fill=rgb("#fff2da"),
            outline=rgb("#5b3a1a"), width=3)
    g.line([(cx - 0.88 * s, cy - 0.52 * s), (cx, cy + 0.12 * s), (cx + 0.88 * s, cy - 0.52 * s)], rgb("#a05a2c"), 4)
    g.circle(cx, cy + 0.1 * s, s * 0.2, fill=rgb("#e8484f"), outline=rgb("#7a1018"), width=2)
    g.text(cx, cy + 0.08 * s, "!", size=max(10, s * 0.45), anchor="mm")


def icon_gear(g, cx, cy, sz):
    s = sz / 2
    for i in range(8):
        a = i * math.pi / 4
        g.line([(cx + 0.55 * s * math.cos(a), cy + 0.55 * s * math.sin(a)),
                (cx + 0.92 * s * math.cos(a), cy + 0.92 * s * math.sin(a))], rgb("#b9c8e8"), s * 0.34)
    g.circle(cx, cy, s * 0.62, fill=rgb("#d7e2f7"), outline=rgb("#3d4c6e"), width=3)
    g.circle(cx, cy, s * 0.27, fill=rgb("#28344f"))


def icon_shield(g, cx, cy, sz, fill="#5aa6ff"):
    s = sz / 2
    g.polygon([(cx, cy - 0.9 * s), (cx + 0.75 * s, cy - 0.55 * s), (cx + 0.6 * s, cy + 0.25 * s), (cx, cy + 0.95 * s),
               (cx - 0.6 * s, cy + 0.25 * s), (cx - 0.75 * s, cy - 0.55 * s)], fill=rgb(fill),
              outline=rgb("#dcecff"), width=3)
    g.polygon([(cx, cy - 0.7 * s), (cx + 0.5 * s, cy - 0.45 * s), (cx, cy + 0.65 * s), (cx - 0.5 * s, cy - 0.45 * s)],
              fill=rgb("#dcecff", 110))
    icon_star(g, cx, cy - 0.05 * s, s * 0.26)


def icon_lock(g, cx, cy, sz):
    s = sz / 2
    g.d.arc([p(cx - 0.45 * s), p(cy - 0.9 * s), p(cx + 0.45 * s), p(cy + 0.1 * s)], 180, 360, fill=rgb("#c7d4ee"),
            width=max(3, p(s * 0.18)))
    g.grad_rrect((cx - 0.65 * s, cy - 0.25 * s, cx + 0.65 * s, cy + 0.8 * s), s * 0.18, rgb("#f4c14e"), rgb("#a86a16"),
                 outline=rgb("#4d2a06"), width=3)
    g.circle(cx, cy + 0.2 * s, s * 0.14, fill=rgb("#4d2a06"))
    g.line([(cx, cy + 0.25 * s), (cx, cy + 0.5 * s)], rgb("#4d2a06"), s * 0.13)


def icon_heart(g, cx, cy, sz, fill="#ff5a88"):
    s = sz / 2
    g.circle(cx - 0.32 * s, cy - 0.18 * s, 0.48 * s, fill=rgb(fill))
    g.circle(cx + 0.32 * s, cy - 0.18 * s, 0.48 * s, fill=rgb(fill))
    g.polygon([(cx - 0.77 * s, cy + 0.04 * s), (cx + 0.77 * s, cy + 0.04 * s), (cx, cy + 0.88 * s)], fill=rgb(fill),
              outline=rgb("#7a1638"), width=2)
    g.ellipse((cx - 0.5 * s, cy - 0.42 * s, cx - 0.2 * s, cy - 0.18 * s), fill=(255, 255, 255, 140))


def icon_progress(g, x, y, w, h, ratio, c1="#62e3a0", c2="#1fa96a", bg=(8, 16, 34, 230)):
    g.rrect((x, y, x + w, y + h), h / 2, fill=bg, outline=(130, 170, 240, 120), width=1.5)
    if ratio > 0.02:
        g.rrect((x + 3, y + 3, x + 3 + (w - 6) * ratio, y + h - 3), (h - 6) / 2, fill=rgb(c1), outline=rgb(c2), width=1.5)
        g.rrect((x + 8, y + 5, x + 3 + (w - 6) * ratio - 5, y + h * 0.45), h * 0.2, fill=(255, 255, 255, 55))
