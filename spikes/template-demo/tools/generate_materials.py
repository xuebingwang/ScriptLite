#!/usr/bin/env python3
"""Build Spike 2 test materials: 12 2D-game-style 1080x1920 screens, 36 exact-crop
positive templates, 8 negative templates, boundary variants and ground_truth.json."""
import json
import shutil
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageChops, ImageDraw, ImageFilter

sys.path.insert(0, str(Path(__file__).parent))
from kit import *  # noqa
import scenes_a
import scenes_b

OUT = Path(__file__).resolve().parents[1] / "src/main/assets/materials"
REGION = [0, 0, 1080, 1200]
THRESHOLDS = [0.70, 0.75, 0.80, 0.85, 0.90, 0.95]
TOLERANCE = 3

SCENES = [
    ("scene_01", "主城", scenes_a.scene_01),
    ("scene_02", "英雄列表", scenes_a.scene_02),
    ("scene_03", "背包", scenes_a.scene_03),
    ("scene_04", "商店", scenes_a.scene_04),
    ("scene_05", "任务", scenes_a.scene_05),
    ("scene_06", "公会", scenes_a.scene_06),
    ("scene_07", "战斗准备", scenes_b.scene_07),
    ("scene_08", "战斗 HUD", scenes_b.scene_08),
    ("scene_09", "胜利弹窗", scenes_b.scene_09),
    ("scene_10", "设置弹窗", scenes_b.scene_10),
    ("scene_11", "限时活动", scenes_b.scene_11),
    ("scene_12", "邮件", scenes_b.scene_12),
]


def rrect_image(w, h, radius, top, bottom, outline=None, width=3):
    g = Game.__new__(Game)
    g.img = gradient_layer(w, h, top, bottom)
    g.d = ImageDraw.Draw(g.img, "RGBA")
    g.templates = []
    return g, (w, h, radius, outline, width)


def make_negative(name, w, h, draw_fn):
    ss = 2
    im = Image.new("RGBA", (w * ss, h * ss), (0, 0, 0, 0))
    d = ImageDraw.Draw(im, "RGBA")

    def q(v):
        return int(round(v * ss))

    draw_fn(im, d, q, ss)
    out = im.resize((w, h), Image.Resampling.LANCZOS).convert("RGB")
    out.save(OUT / "templates" / "negative" / f"{name}.png")
    return f"templates/negative/{name}.png"


def neg_tile_base(d, q, w, h, c1, c2, radius=22):
    for y in range(h * 2):
        t = y / (h * 2 - 1)
        col = lerp(c1, c2, t)
        d.rectangle([0, y, w * 2, y + 1], fill=col + (255,))
    # rounded corners mask
    return


def rounded_mask(im, q, radius):
    mask = Image.new("L", im.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, im.size[0] - 1, im.size[1] - 1], radius=q(radius), fill=255)
    out = Image.new("RGBA", im.size, (0, 0, 0, 0))
    out.paste(im, (0, 0), mask)
    return out


def build_negatives():
    paths = []

    def fox(im, d, q, ss):
        r = q(24)
        d.rounded_rectangle([0, 0, q(112), q(112)], radius=r, fill=rgb("#25355f"))
        d.ellipse([q(16), q(18), q(96), q(98)], fill=rgb("#ff8a3d"))
        d.polygon([(q(22), q(34)), (q(34), q(6)), (q(48), q(28))], fill=rgb("#ff8a3d"))
        d.polygon([(q(90), q(34)), (q(78), q(6)), (q(64), q(28))], fill=rgb("#ff8a3d"))
        d.ellipse([q(30), q(42), q(82), q(92)], fill=rgb("#fff1df"))
        d.ellipse([q(38), q(56), q(48), q(66)], fill=rgb("#2b1a12"))
        d.ellipse([q(64), q(56), q(74), q(66)], fill=rgb("#2b1a12"))
        d.polygon([(q(56), q(74)), (q(48), q(64)), (q(64), q(64))], fill=rgb("#3a1f16"))
        im2 = rounded_mask(im, q, 24)
        im.paste(im2, (0, 0))

    paths.append(make_negative("neg_01_fox", 112, 112, fox))

    def green_potion(im, d, q, ss):
        d.rounded_rectangle([0, 0, q(104), q(120)], radius=q(20), fill=rgb("#173f4b"))
        d.rounded_rectangle([q(38), q(12), q(66), q(34)], radius=q(6), fill=rgb("#c9b898"), outline=rgb("#3d2c1a"), width=q(3))
        d.rounded_rectangle([q(32), q(8), q(72), q(20)], radius=q(4), fill=rgb("#7a4b22"))
        d.ellipse([q(12), q(30), q(92), q(110)], fill=rgb("#d5f5e8"), outline=rgb("#3d2c1a"), width=q(4))
        d.ellipse([q(20), q(60), q(84), q(102)], fill=rgb("#3ddc84"))
        d.ellipse([q(30), q(40), q(44), q(54)], fill=(255, 255, 255, 150))

    paths.append(make_negative("neg_02_green_potion", 104, 120, green_potion))

    def pack_button(im, d, q, ss):
        for y in range(128):
            t = y / 127
            d.rectangle([0, y, 300, y + 1], fill=lerp(rgb("#ff6a6a"), rgb("#a9163a"), t)[:3])
        mask = Image.new("L", im.size, 0)
        ImageDraw.Draw(mask).rounded_rectangle([0, 0, 299, 127], radius=q(32), fill=255)
        layer = Image.new("RGBA", im.size, (0, 0, 0, 0))
        layer.paste(im, (0, 0), mask)
        d.rounded_rectangle([q(3), q(3), q(147), q(61)], radius=q(29), outline=rgb("#ffd7c8"), width=q(3))
        d.rounded_rectangle([q(12), q(8), q(138), q(28)], radius=q(12), fill=(255, 255, 255, 55))
        im.paste(layer, (0, 0))
        d.text((q(75), q(32)), "限时礼包", font=font(27), fill=(255, 255, 255, 255), anchor="mm", stroke_width=q(2))

    paths.append(make_negative("neg_03_pack_button", 150, 64, pack_button))

    def snow(im, d, q, ss):
        d.rounded_rectangle([0, 0, q(120), q(120)], radius=q(26), fill=rgb("#123a5c"))
        for a in range(6):
            ang = a * math.pi / 3
            x2, y2 = 60 + 42 * math.cos(ang), 60 + 42 * math.sin(ang)
            d.line([(q(60), q(60)), (q(x2), q(y2))], fill=rgb("#9ef0ff"), width=q(6))
            for sign in (-1, 1):
                bx, by = 60 + 28 * math.cos(ang), 60 + 28 * math.sin(ang)
                a2 = ang + sign * 0.9
                d.line([(q(bx), q(by)), (q(bx + 15 * math.cos(a2)), q(by + 15 * math.sin(a2)))], fill=rgb("#e0fbff"), width=q(5))
        d.ellipse([q(48), q(48), q(72), q(72)], fill=rgb("#e8fcff"))

    paths.append(make_negative("neg_04_snowflake", 120, 120, snow))

    def ssr(im, d, q, ss):
        mask = Image.new("L", im.size, 0)
        ImageDraw.Draw(mask).rounded_rectangle([0, 0, 287, 143], radius=q(20), fill=255)
        grad = Image.new("RGBA", im.size)
        gd = ImageDraw.Draw(grad)
        for y in range(144):
            gd.rectangle([0, y, 288, y + 1], fill=lerp(rgb("#d68bff"), rgb("#5e1db8"), y / 143))
        im.paste(grad, (0, 0), mask)
        for i in range(3):
            d.regular_polygon((q(64 + i * 60), q(72), q(22)), 4, rotation=45, fill=rgb("#ffe27a"), outline=rgb("#7a3b00"), width=q(2))
        d.text((q(144), q(68)), "SSR", font=font(62, "Black"), fill=rgb("#fff3b8"), anchor="mm", stroke_width=q(3))
        d.rounded_rectangle([q(3), q(3), q(141), q(69)], radius=q(17), outline=rgb("#ffe8a8"), width=q(3))

    paths.append(make_negative("neg_05_ssr_banner", 144, 72, ssr))

    def heart(im, d, q, ss):
        d.rounded_rectangle([0, 0, q(120), q(120)], radius=q(24), fill=rgb("#3f1d47"))
        d.ellipse([q(18), q(26), q(68), q(78)], fill=rgb("#ff4f8b"))
        d.ellipse([q(52), q(26), q(102), q(78)], fill=rgb("#ff4f8b"))
        d.polygon([(q(22), q(58)), (q(98), q(58)), (q(60), q(104))], fill=rgb("#ff4f8b"))
        d.ellipse([q(32), q(38), q(52), q(54)], fill=(255, 255, 255, 150))
        d.ellipse([q(30), q(44), q(90), q(96)], fill=None, outline=rgb("#7a1638"), width=q(2))

    paths.append(make_negative("neg_06_heart_gem", 120, 120, heart))

    def lock(im, d, q, ss):
        d.rounded_rectangle([0, 0, q(112), q(112)], radius=q(24), fill=rgb("#1c2f66"))
        d.arc([q(34), q(18), q(78), q(66)], 180, 360, fill=rgb("#d6e4ff"), width=q(8))
        d.rounded_rectangle([q(24), q(46), q(88), q(94)], radius=q(10), fill=rgb("#ffd35a"), outline=rgb("#5a2c08"), width=q(3))
        d.ellipse([q(50), q(60), q(62), q(72)], fill=rgb("#4d2a06"))
        d.rectangle([q(54), q(66), q(58), q(82)], fill=rgb("#4d2a06"))

    paths.append(make_negative("neg_07_lock", 112, 112, lock))

    def crown(im, d, q, ss):
        d.rounded_rectangle([0, 0, q(128), q(112)], radius=q(24), fill=rgb("#4c1424"))
        pts = [(20, 82), (16, 38), (42, 58), (64, 22), (86, 58), (112, 38), (108, 82)]
        d.polygon([(q(x), q(y)) for x, y in pts], fill=rgb("#ffd35a"), outline=rgb("#7a3b00"), width=q(3))
        d.rectangle([q(20), q(78), q(108), q(92)], fill=rgb("#ffb02e"), outline=rgb("#7a3b00"), width=q(2))
        for x, y, col in [(16, 36, "#ff5a6e"), (64, 20, "#5ad8ff"), (112, 36, "#7dff8a")]:
            d.ellipse([q(x - 7), q(y - 7), q(x + 7), q(y + 7)], fill=rgb(col), outline=rgb("#4a1e00"), width=q(2))

    paths.append(make_negative("neg_08_crown", 128, 112, crown))
    return paths


def main():
    if OUT.exists():
        shutil.rmtree(OUT)
    for sub in ("screenshots", "templates/positive", "templates/negative", "variants"):
        (OUT / sub).mkdir(parents=True, exist_ok=True)

    meta = {"version": 1, "resolution": [W, H], "region": REGION, "tolerancePx": TOLERANCE,
            "thresholds": THRESHOLDS, "screenshots": [], "positiveTemplates": [], "negativeTemplates": [],
            "boundarySuites": []}
    bases = {}
    for sid, label, fn in SCENES:
        g = fn()
        img = g.render()
        rel = f"screenshots/{sid}.png"
        img.save(OUT / rel, optimize=False)
        bases[sid] = {"img": img, "templates": []}
        meta["screenshots"].append({"file": rel, "scene": label})
        for name, (x, y, w, h), kind in g.templates:
            if not (20 <= w <= 150 and 20 <= h <= 150):
                raise SystemExit(f"template {name} size {w}x{h} out of range")
            if x < 0 or y < 0 or x + w > REGION[2] or y + h > REGION[3]:
                raise SystemExit(f"template {name} outside search region: {(x, y, w, h)}")
            crop = img.crop((x, y, x + w, y + h))
            tfile = f"templates/positive/{name}.png"
            crop.save(OUT / tfile)
            tags = [t.strip() for t in kind.split(",") if t.strip()]
            entry = {"template": tfile, "name": name, "screenshot": rel, "x": x, "y": y, "w": w, "h": h, "tags": tags}
            meta["positiveTemplates"].append(entry)
            bases[sid]["templates"].append(entry)

    meta["negativeTemplates"] = build_negatives()

    # ---------- boundary variants ----------
    def load(sid):
        return bases[sid]["img"].copy()

    def save_variant(img, name):
        rel = f"variants/{name}.png"
        img.save(OUT / rel)
        return rel

    def add_suite(name, desc, cases):
        meta["boundarySuites"].append({"name": name, "description": desc, "cases": cases})

    # 1) brightness gain: linear gain 0.85 / 1.15
    bright_cases = []
    for sid in ("scene_01", "scene_02", "scene_04", "scene_05", "scene_07", "scene_11"):
        arr = np.asarray(load(sid), dtype=np.float32)
        for factor in (0.85, 1.15):
            v = np.clip(arr * factor, 0, 255).astype(np.uint8)
            rel = save_variant(Image.fromarray(v, "RGB"), f"bright_{sid}_{int(factor * 100)}")
            for t in bases[sid]["templates"][:2]:
                bright_cases.append({"screenshot": rel, "template": t["template"], "x": t["x"], "y": t["y"],
                                     "tag": f"bright_{int(factor * 100)}",
                                     "label": f"亮度 x{factor:.2f}"})
    add_suite("brightness", "截图线性亮度变化（x0.85 / x1.15），模板与坐标不变", bright_cases)

    # 2) smooth gradient gain across the screenshot
    grad_cases = []
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    gain = 0.86 + 0.26 * (0.55 * xx / (W - 1) + 0.45 * yy / (H - 1))
    for sid in ("scene_03", "scene_06", "scene_09", "scene_10"):
        arr = np.asarray(load(sid), dtype=np.float32)
        v = np.clip(arr * gain[:, :, None], 0, 255).astype(np.uint8)
        rel = save_variant(Image.fromarray(v, "RGB"), f"gradient_{sid}")
        for t in bases[sid]["templates"][:2]:
            grad_cases.append({"screenshot": rel, "template": t["template"], "x": t["x"], "y": t["y"],
                               "tag": "gradient_gain", "label": "平滑渐变光照 0.86→1.12"})
    add_suite("gradient", "截图平滑渐变光照变化，模板与坐标不变", grad_cases)

    # 3) translucent white/dark veil on one template's neighborhood
    alpha_cases = []
    for sid in ("scene_01", "scene_04", "scene_09", "scene_11"):
        t = bases[sid]["templates"][1]
        for alpha, tint in ((0.30, (235, 240, 255)), (0.55, (20, 26, 44))):
            arr = np.asarray(load(sid), dtype=np.float32).copy()
            x0, y0 = max(0, t["x"] - 14), max(0, t["y"] - 14)
            x1, y1 = min(W, t["x"] + t["w"] + 14), min(H, t["y"] + t["h"] + 14)
            tint_arr = np.array(tint, dtype=np.float32)[None, None, :]
            # rounded-ish alpha falloff at the border (feather 8px)
            mask = np.ones((y1 - y0, x1 - x0), dtype=np.float32) * alpha
            arr[y0:y1, x0:x1] = arr[y0:y1, x0:x1] * (1 - mask[:, :, None]) + tint_arr * mask[:, :, None]
            rel = save_variant(Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8), "RGB"),
                               f"translucent_{sid}_{int(alpha * 100)}")
            alpha_cases.append({"screenshot": rel, "template": t["template"], "x": t["x"], "y": t["y"],
                                "tag": f"translucent_{int(alpha * 100)}",
                                "label": f"半透明覆盖 alpha={alpha:.2f} tint={tint}"})
    add_suite("translucent", "模板邻域叠加半透明遮罩（模拟弹窗/高光/半透明层变化）", alpha_cases)

    # 4) motion echo: 3px shift blended 40% + soft glow, simulating pulsing animation
    motion_cases = []
    for sid in ("scene_02", "scene_08", "scene_09", "scene_12"):
        t = bases[sid]["templates"][0]
        img = load(sid)
        pad = 10
        x0, y0 = t["x"] - pad, t["y"] - pad
        x1, y1 = t["x"] + t["w"] + pad, t["y"] + t["h"] + pad
        patch = img.crop((x0, y0, x1, y1))
        shifted = ImageChops.offset(patch, 3, 2)
        blended = Image.blend(patch, shifted, 0.40)
        glow = Image.new("RGBA", blended.size, (0, 0, 0, 0))
        gd = ImageDraw.Draw(glow)
        cx, cy = (x1 - x0) // 2, (y1 - y0) // 2
        gd.ellipse([cx - t["w"] // 2, cy - t["h"] // 2, cx + t["w"] // 2, cy + t["h"] // 2], fill=(255, 236, 170, 46))
        glow = glow.filter(ImageFilter.GaussianBlur(8))
        blended = Image.alpha_composite(blended.convert("RGBA"), glow).convert("RGB")
        img.paste(blended, (x0, y0))
        rel = save_variant(img, f"motion_{sid}")
        motion_cases.append({"screenshot": rel, "template": t["template"], "x": t["x"], "y": t["y"],
                             "tag": "motion_echo", "label": "动画脉动：3px 叠影 + 柔光"})
    add_suite("animation", "模拟元素动画/发光脉动（3px 叠影 40% + 柔光）", motion_cases)

    (OUT / "ground_truth.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2) + "\n")
    pos = len(meta["positiveTemplates"])
    neg = len(meta["negativeTemplates"])
    b = sum(len(s["cases"]) for s in meta["boundarySuites"])
    print(f"generated: {len(meta['screenshots'])} screenshots, {pos} positive templates, {neg} negative templates, {b} boundary cases")
    for s in meta["boundarySuites"]:
        print(f"  suite {s['name']}: {len(s['cases'])} cases")


if __name__ == "__main__":
    main()
