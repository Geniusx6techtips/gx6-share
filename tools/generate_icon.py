#!/usr/bin/env python3
"""GX6 Share icon — original geometric artwork drawn with code.
Created by GeniusX6 (Adhip Pandey). No copied logos, shapes or emoji.
Family style: gx-black tile, diagonal corner, red '6' chip.
Symbol: phone + screen with two exchange arrows, teal accent."""
import os
from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SS = 2
S = 1024 * SS
BLACK = (7, 10, 18, 255)
WHITE = (242, 245, 249, 255)
RED = (232, 38, 45, 255)
TEAL = (45, 212, 191, 255)
SLATE = (51, 65, 85, 255)

def sc(v): return v * SS
def box(x0, y0, x1, y1): return [sc(x0), sc(y0), sc(x1), sc(y1)]
def pts(p): return [(sc(x), sc(y)) for x, y in p]
def blend(c, a):
    return tuple(int(BLACK[i] * (1 - a) + c[i] * a) for i in range(3)) + (255,)

def chip(d):
    cx, cy, r = 822, 822, 108
    d.ellipse(box(cx - r, cy - r, cx + r, cy + r), fill=RED)
    d.ellipse(box(cx - r, cy - r, cx + r, cy + r), outline=BLACK, width=sc(10))
    d.ellipse(box(cx - 42, cy - 8, cx + 42, cy + 76), outline=WHITE, width=sc(30))
    d.arc(box(cx - 58, cy - 92, cx + 46, cy + 30), start=95, end=300, fill=WHITE, width=sc(30))

def symbol(d):
    # phone (left, teal outline)
    d.rounded_rectangle(box(150, 300, 400, 760), radius=sc(52), outline=TEAL, width=sc(40))
    d.ellipse(box(255, 672, 295, 712), fill=TEAL)
    # screen (right, white outline)
    d.rounded_rectangle(box(560, 240, 900, 560), radius=sc(44), outline=WHITE, width=sc(40))
    d.line(pts([(730, 560), (730, 640)]), fill=WHITE, width=sc(40))
    d.line(pts([(620, 648), (840, 648)]), fill=WHITE, width=sc(40))
    # exchange arrows between devices
    d.line(pts([(420, 430), (560, 430)]), fill=RED, width=sc(44))
    d.polygon(pts([(545, 382), (640, 430), (545, 478)]), fill=RED)
    d.line(pts([(560, 560), (420, 560)]), fill=TEAL, width=sc(44))
    d.polygon(pts([(435, 512), (340, 560), (435, 608)]), fill=TEAL)

def make(tile=True, round_=False, foreground=False):
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    if foreground:
        # adaptive foreground: symbol+chip scaled into safe zone
        layer = Image.new("RGBA", (S, S), (0, 0, 0, 0))
        ld = ImageDraw.Draw(layer)
        symbol(ld); chip(ld)
        layer = layer.resize((int(S * 0.72), int(S * 0.72)), Image.LANCZOS)
        img.alpha_composite(layer, (int(S * 0.14), int(S * 0.14)))
        return img
    if tile:
        if round_:
            d.ellipse(box(8, 8, 1016, 1016), fill=BLACK, outline=SLATE, width=sc(10))
        else:
            d.rounded_rectangle(box(8, 8, 1016, 1016), radius=sc(225), fill=BLACK, outline=SLATE, width=sc(10))
        tri = Image.new("RGBA", (S, S), (0, 0, 0, 0))
        ImageDraw.Draw(tri).polygon(pts([(660, 1016), (1016, 660), (1016, 1016)]), fill=blend(TEAL, 0.30))
        mask = Image.new("L", (S, S), 0)
        md = ImageDraw.Draw(mask)
        if round_:
            md.ellipse(box(8, 8, 1016, 1016), fill=255)
        else:
            md.rounded_rectangle(box(8, 8, 1016, 1016), radius=sc(225), fill=255)
        tri.putalpha(mask.point(lambda a: a))
        img.alpha_composite(Image.composite(tri, Image.new('RGBA', (S, S), (0,0,0,0)), mask))
        d = ImageDraw.Draw(img)
    symbol(d); chip(d)
    return img

def save(img, path, size):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.resize((size, size), Image.LANCZOS).save(path)
    print(path, size)

full = make()
rnd = make(round_=True)
fg = make(foreground=True)
bg = Image.new("RGBA", (S, S), BLACK)
ImageDraw.Draw(bg).polygon(pts([(660, 1024), (1024, 660), (1024, 1024)]), fill=blend(TEAL, 0.30))

dens = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
for name, px in dens.items():
    base = os.path.join(ROOT, "app/src/main/res", f"mipmap-{name}")
    save(full, os.path.join(base, "ic_launcher.png"), px)
    save(rnd, os.path.join(base, "ic_launcher_round.png"), px)
    save(fg, os.path.join(base, "ic_launcher_foreground.png"), int(px * 108 / 48))
    save(bg, os.path.join(base, "ic_launcher_background.png"), int(px * 108 / 48))
save(full, os.path.join(ROOT, "icon-512.png"), 512)
save(full, os.path.join(ROOT, "fdroid-metadata/com.geniusx6.gx6share/en-US/images/icon.png"), 512)
print("done")
