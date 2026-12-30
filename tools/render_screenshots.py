#!/usr/bin/env python3
"""Faithful mock renders of Share GX6 v1.1 (no emulator available).

Draws the exact GX design tokens/layout used by MainActivity.kt with
Pillow. The QR code is the real matrix from the app's own Qr encoder
(/tmp/qrgen/matrix.txt when present). Original artwork only.
Copyright (c) 2026 GeniusX6 (Adhip Pandey).
"""
import os
from PIL import Image, ImageDraw, ImageFont

S = 2  # render scale; logical size 540x1200
W, H = 540 * S, 1200 * S
OUT = os.path.join(os.path.dirname(__file__), "..", "screenshots-v1.1")
os.makedirs(OUT, exist_ok=True)

REG = "/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf"
MED = "/usr/share/fonts/truetype/noto/NotoSans-Medium.ttf"
BOLD = "/usr/share/fonts/truetype/noto/NotoSans-Bold.ttf"


def font(size, bold=False, medium=False):
    return ImageFont.truetype(BOLD if bold else MED if medium else REG, int(size * S))


DARK = dict(bg=(11, 15, 22), surface=(21, 29, 42), surface2=(29, 40, 57),
            border=(42, 56, 80), text=(238, 242, 247), muted=(169, 186, 205),
            primary=(45, 212, 191), on_primary=(5, 46, 41), soft=(18, 59, 54),
            danger=(255, 138, 143), danger_soft=(61, 29, 34),
            ok=(111, 227, 165), ok_soft=(20, 51, 37), dark=True)
LIGHT = dict(bg=(244, 247, 250), surface=(255, 255, 255), surface2=(234, 240, 245),
             border=(205, 216, 228), text=(20, 32, 46), muted=(74, 94, 117),
             primary=(11, 110, 99), on_primary=(255, 255, 255), soft=(221, 242, 238),
             danger=(190, 24, 34), danger_soft=(253, 232, 233),
             ok=(18, 107, 57), ok_soft=(226, 244, 232), dark=False)
RED = (232, 38, 45)


def rr(d, box, radius, fill=None, outline=None, width=1):
    d.rounded_rectangle([c * S for c in box], radius=radius * S, fill=fill,
                        outline=outline, width=max(1, int(width * S)))


def txt(d, x, y, s, size=15, color=(0, 0, 0), bold=False, medium=False,
        anchor="la", spacing=6):
    d.multiline_text((x * S, y * S), s, font=font(size, bold, medium),
                     fill=color, anchor=anchor, spacing=spacing * S)


def wrap(d, s, size, max_w, bold=False):
    words, lines, cur = s.split(), [], ""
    for w in words:
        t = (cur + " " + w).strip()
        if d.textlength(t, font=font(size, bold)) / S > max_w and cur:
            lines.append(cur); cur = w
        else:
            cur = t
    if cur:
        lines.append(cur)
    return lines


def para(d, x, y, s, size, color, max_w, bold=False, lh=1.35, align="left"):
    for line in wrap(d, s, size, max_w, bold):
        if align == "center":
            txt(d, x + max_w / 2, y, line, size, color, bold, anchor="ma")
        else:
            txt(d, x, y, line, size, color, bold)
        y += size * lh
    return y


def icon(d, kind, cx, cy, size, color):
    """Same original line icons as GxIcon in MainActivity.kt."""
    u = size / 2
    wdt = max(2, int(size * 0.09 * S))

    def L(x1, y1, x2, y2):
        d.line([(cx + (x1 - .5) * size) * S, (cy + (y1 - .5) * size) * S,
                (cx + (x2 - .5) * size) * S, (cy + (y2 - .5) * size) * S],
               fill=color, width=wdt)

    def C(x, y, r):
        d.ellipse([(cx + (x - .5) * size - r * size) * S, (cy + (y - .5) * size - r * size) * S,
                   (cx + (x - .5) * size + r * size) * S, (cy + (y - .5) * size + r * size) * S],
                  outline=color, width=wdt)

    if kind == "download":
        L(.5, .12, .5, .58); L(.3, .4, .5, .6); L(.7, .4, .5, .6)
        L(.16, .72, .16, .86); L(.16, .86, .84, .86); L(.84, .86, .84, .72)
    elif kind == "upload":
        L(.5, .6, .5, .14); L(.3, .34, .5, .14); L(.7, .34, .5, .14)
        L(.16, .72, .16, .86); L(.16, .86, .84, .86); L(.84, .86, .84, .72)
    elif kind == "history":
        C(.5, .5, .36); L(.5, .5, .5, .3); L(.5, .5, .66, .58)
    elif kind == "settings":
        L(.14, .3, .86, .3); C(.64, .3, .1)
        L(.14, .55, .86, .55); C(.34, .55, .1)
        L(.14, .8, .86, .8); C(.56, .8, .1)
    elif kind == "file":
        rr(d, [cx - .26 * size, cy - .4 * size, cx + .26 * size, cy + .4 * size],
           4, outline=color, width=2)
        L(.38, .38, .62, .38); L(.38, .55, .62, .55); L(.38, .72, .54, .72)
    elif kind == "share":
        C(.26, .5, .11); C(.74, .24, .11); C(.74, .76, .11)
        L(.36, .44, .64, .3); L(.36, .56, .64, .7)
    elif kind == "search":
        C(.44, .44, .28); L(.65, .65, .86, .86)
    elif kind == "copy":
        rr(d, [cx - .16 * size, cy - .16 * size, cx + .36 * size, cy + .36 * size],
           4, outline=color, width=2)
        L(.66, .34, .66, .16); L(.66, .16, .16, .16); L(.16, .16, .16, .66); L(.16, .66, .34, .66)
    elif kind == "x":
        L(.28, .28, .72, .72); L(.72, .28, .28, .72)
    elif kind == "chevron":
        L(.38, .24, .64, .5); L(.64, .5, .38, .76)
    elif kind == "check":
        L(.2, .54, .42, .74); L(.42, .74, .8, .28)
    elif kind == "info":
        C(.5, .5, .36); L(.5, .46, .5, .68)
        d.ellipse([(cx - 2) * S, (cy - .17 * size - 2) * S, (cx + 2) * S,
                   (cy - .17 * size + 2) * S], fill=color)


def scaffold(pal, tab):
    img = Image.new("RGB", (W, H), pal["bg"])
    d = ImageDraw.Draw(img)
    txt(d, 24, 14, "11:48", 14, pal["text"], bold=True)
    txt(d, 516, 14, "5G  ▰▰▰▱", 12, pal["muted"], anchor="ra")
    # app bar
    rr(d, [20, 52, 64, 96], 14, fill=RED)
    txt(d, 42, 60, "6", 22, (255, 255, 255), bold=True, anchor="ma")
    txt(d, 76, 52, "Share GX6", 22, pal["text"], bold=True)
    txt(d, 76, 82, "Files on your Wi-Fi · no account · no cloud", 12.5, pal["muted"])
    rr(d, [472, 58, 520, 84], 10, fill=pal["surface2"], outline=pal["border"])
    txt(d, 496, 62, "v1.1", 12, pal["muted"], bold=True, anchor="ma")
    # bottom nav
    d.rectangle([0, 1118 * S, W, H], fill=pal["surface"])
    d.line([0, 1118 * S, W, 1118 * S], fill=pal["border"], width=S)
    tabs = [("receive", "Receive", "download"), ("send", "Send", "upload"),
            ("history", "History", "history"), ("settings", "Settings", "settings")]
    for i, (tid, name, ic) in enumerate(tabs):
        cx = 67 + i * 135
        sel = tid == tab
        if sel:
            rr(d, [cx - 58, 1126, cx + 58, 1190], 14, fill=pal["soft"])
        icon(d, ic, cx, 1148, 26, pal["primary"] if sel else pal["muted"])
        txt(d, cx, 1166, name, 12, pal["primary"] if sel else pal["muted"],
            bold=sel, anchor="ma")
    return img, d


def card(d, pal, y, h):
    rr(d, [16, y, 524, y + h], 20, fill=pal["surface"], outline=pal["border"])
    return y


def button(d, pal, x, y, w, label, kind="primary"):
    if kind == "primary":
        rr(d, [x, y, x + w, y + 52], 14, fill=pal["primary"])
        col = pal["on_primary"]
    elif kind == "danger":
        rr(d, [x, y, x + w, y + 52], 14, fill=pal["danger_soft"], outline=pal["border"])
        col = pal["danger"]
    else:
        rr(d, [x, y, x + w, y + 52], 14, fill=pal["surface2"], outline=pal["border"])
        col = pal["text"]
    txt(d, x + w / 2, y + 13, label, 15, col, bold=True, anchor="ma")
    return y + 52


def switch(d, pal, x, y, on):
    rr(d, [x, y, x + 52, y + 32], 16, fill=pal["primary"] if on else pal["surface2"],
       outline=pal["border"])
    kx = x + 36 if on else x + 16
    d.ellipse([(kx - 12) * S, (y + 4) * S, (kx + 12) * S, (y + 28) * S],
              fill=(255, 255, 255) if not pal["dark"] or not on else pal["on_primary"])


def tip(d, pal, y, title, msg):
    h = 132
    rr(d, [16, y, 524, y + h], 16, fill=pal["soft"], outline=pal["border"])
    rr(d, [32, y + 16, 76, y + 40], 8, fill=pal["surface"])
    txt(d, 54, y + 19, "TIP", 11, pal["primary"], bold=True, anchor="ma")
    txt(d, 86, y + 17, title, 15, pal["text"], bold=True)
    para(d, 32, y + 48, msg, 14, pal["text"], 476)
    txt(d, 392, y + 94, "Show next time", 14, pal["muted"], anchor="ma")
    rr(d, [452, y + 84, 512, y + 122], 12, fill=pal["surface"])
    txt(d, 482, y + 93, "Got it", 14, pal["primary"], bold=True, anchor="ma")
    return y + h + 16


def field(d, pal, y, label, value, hint=False):
    txt(d, 36, y, label, 14, pal["text"], bold=True)
    rr(d, [36, y + 24, 504, y + 80], 14, fill=pal["bg"], outline=pal["border"])
    txt(d, 50, y + 40, value, 16, pal["muted"] if hint else pal["text"])
    return y + 80


def empty(d, pal, y, ic, title, msg, action=None):
    d.ellipse([242 * S, y * S, 298 * S, (y + 56) * S], fill=pal["soft"])
    icon(d, ic, 270, y + 28, 30, pal["primary"])
    txt(d, 270, y + 68, title, 16, pal["text"], bold=True, anchor="ma")
    yy = para(d, 70, y + 94, msg, 13, pal["muted"], 400, align="center")
    if action:
        w = d.textlength(action, font=font(14, True)) / S + 36
        rr(d, [270 - w / 2, yy + 10, 270 + w / 2, yy + 56], 12, fill=pal["soft"])
        txt(d, 270, yy + 22, action, 14, pal["primary"], bold=True, anchor="ma")
        return yy + 66
    return yy + 8


def save(img, name):
    path = os.path.join(OUT, name)
    img.save(path)
    print(path)


# 1 — Receive off, dark, tip visible
pal = DARK
img, d = scaffold(pal, "receive")
y = tip(d, pal, 116, "iPhone and PC need no app",
        "Tap Start receiving, then scan the QR code with the other device's "
        "camera. It opens in their browser — nothing to install there.")
card(d, pal, y, 236)
d.ellipse([36 * S, (y + 24) * S, 48 * S, (y + 36) * S], fill=pal["muted"])
txt(d, 58, y + 18, "Receiving is off", 20, pal["text"], bold=True)
para(d, 36, y + 52, "Let devices on your home Wi-Fi send photos, files and "
     "text to Galaxy S26 Ultra.", 14, pal["muted"], 468)
button(d, pal, 36, y + 104, 468, "Start receiving")
d.line([36 * S, (y + 172) * S, 504 * S, (y + 172) * S], fill=pal["border"], width=S)
txt(d, 36, y + 184, "Auto-accept files", 15, pal["text"], bold=True)
txt(d, 36, y + 206, "Save incoming files without an approval tap. Off is safer.",
    12.5, pal["muted"])
switch(d, pal, 440, y + 188, False)
y += 252
card(d, pal, y, 300)
txt(d, 36, y + 18, "Share for download", 17, pal["text"], bold=True)
txt(d, 36, y + 46, "Connected devices can download these from the web page.",
    13, pal["muted"])
empty(d, pal, y + 76, "share", "Nothing shared yet",
      "Pick files and they appear on the web page for download.")
button(d, pal, 36, y + 232, 468, "Pick files to share", "secondary")
save(img, "01-receive-off-dark.png")

# 2 — Receive on, dark, QR + PIN
img, d = scaffold(pal, "receive")
y = 116
card(d, pal, y, 812)
d.ellipse([36 * S, (y + 24) * S, 48 * S, (y + 36) * S], fill=pal["ok"])
txt(d, 58, y + 18, "Receiving is on", 20, pal["text"], bold=True)
para(d, 36, y + 52, "Devices on your home Wi-Fi can send photos, files and "
     "text to Galaxy S26 Ultra.", 14, pal["muted"], 468)
button(d, pal, 36, y + 104, 468, "Stop receiving", "secondary")
txt(d, 270, y + 176, "Scan with the other device's camera", 15, pal["text"],
    bold=True, anchor="ma")
rr(d, [128, y + 206, 412, y + 490], 20, fill=(255, 255, 255), outline=pal["border"])
matrix_path = "/tmp/qrgen/matrix.txt"
rows = []
if os.path.exists(matrix_path):
    rows = [r.strip() for r in open(matrix_path) if r.strip()]
if rows:
    n = len(rows)
    cell = 228 / (n + 4)
    for j, row in enumerate(rows):
        for i, ch in enumerate(row):
            if ch == "1":
                x0 = 156 + (i + 2) * cell
                y0 = y + 234 + (j + 2) * cell
                d.rectangle([x0 * S, y0 * S, (x0 + cell + .5) * S, (y0 + cell + .5) * S],
                            fill=(0, 0, 0))
txt(d, 270, y + 506, "…or open this address in their browser:", 13, pal["muted"], anchor="ma")
txt(d, 252, y + 532, "http://192.168.1.46:49316/", 16, pal["text"], bold=True, anchor="ma")
icon(d, "copy", 452, y + 546, 24, pal["muted"])
txt(d, 270, y + 574, "PIN, if asked:", 13, pal["muted"], anchor="ma")
txt(d, 252, y + 598, "482  913", 36, pal["text"], bold=True, anchor="ma")
icon(d, "copy", 420, y + 622, 24, pal["muted"])
para(d, 70, y + 656, "Session lasts 30 minutes. Keep Share GX6 open while "
     "receiving. Trusted home Wi-Fi only — never public Wi-Fi.",
     13, pal["muted"], 400, align="center")
d.line([36 * S, (y + 716) * S, 504 * S, (y + 716) * S], fill=pal["border"], width=S)
txt(d, 36, y + 730, "Auto-accept files", 15, pal["text"], bold=True)
txt(d, 36, y + 752, "Save incoming files without an approval tap. Off is safer.",
    12.5, pal["muted"])
switch(d, pal, 440, y + 734, False)
save(img, "02-receive-on-qr-pin-dark.png")

# 3 — Send, dark, files + device found
img, d = scaffold(pal, "send")
y = tip(d, pal, 116, "Same Wi-Fi, PIN from the other phone",
        "Open Share GX6 on the receiving phone, tap Start receiving, then "
        "type its 6-digit PIN here. Sends are SHA-256 verified.")
card(d, pal, y, 404)
txt(d, 36, y + 18, "What are you sending?", 18, pal["text"], bold=True)
for i, (name, size) in enumerate([("IMG_5818.MOV", "248 MB"), ("holiday-photo.jpg", "4.2 MB")]):
    ry = y + 58 + i * 66
    rr(d, [36, ry, 80, ry + 44], 12, fill=pal["surface2"])
    icon(d, "file", 58, ry + 22, 24, pal["primary"])
    txt(d, 92, ry + 2, name, 15, pal["text"], bold=True)
    txt(d, 92, ry + 24, size, 13, pal["muted"])
    icon(d, "x", 480, ry + 22, 22, pal["muted"])
button(d, pal, 36, y + 196, 468, "Pick photos / files")
field(d, pal, y + 262, "Text to send (optional)", "…or type text to send", hint=True)
y += 420
card(d, pal, y, 330)
txt(d, 36, y + 18, "Devices on your Wi-Fi", 17, pal["text"], bold=True)
rr(d, [36, y + 56, 84, y + 104], 14, fill=pal["soft"])
icon(d, "download", 60, y + 80, 26, pal["primary"])
txt(d, 96, y + 58, "Example Phone", 16, pal["text"], bold=True)
txt(d, 96, y + 82, "192.168.1.52", 13, pal["muted"])
rr(d, [420, y + 56, 504, y + 104], 12, fill=pal["soft"])
txt(d, 462, y + 68, "Send", 14, pal["primary"], bold=True, anchor="ma")
button(d, pal, 36, y + 118, 468, "Search again", "secondary")
field(d, pal, y + 184, "PIN", "482913")
txt(d, 36, y + 272, "Shown under the QR code on the other phone.", 13, pal["muted"])
save(img, "03-send-dark.png")

# 4 — History, light
pal = LIGHT
img, d = scaffold(pal, "history")
y = 116
card(d, pal, y, 470)
txt(d, 36, y + 18, "Transfer history", 18, pal["text"], bold=True)
entries = [
    ("download", True, "Received from Example Phone", "IMG_2041.jpg · 3.8 MB · 30 Dec, 11:32 am"),
    ("upload", True, "Sent to Galaxy Tab", "report.pdf · 1.1 MB · 30 Dec, 10:05 am"),
    ("download", False, "Received from PC browser", "backup.zip · 96 MB · 29 Dec, 9:41 pm"),
    ("upload", True, "Sent to Example Phone", "Text message · 42 B · 29 Dec, 8:17 pm"),
]
for i, (ic, ok, title, meta) in enumerate(entries):
    ry = y + 62 + i * 82
    if i:
        d.line([36 * S, (ry - 8) * S, 504 * S, (ry - 8) * S], fill=pal["border"], width=S)
    rr(d, [36, ry, 80, ry + 44], 14, fill=pal["ok_soft"] if ok else pal["danger_soft"])
    icon(d, ic, 58, ry + 22, 24, pal["ok"] if ok else pal["danger"])
    txt(d, 92, ry, title, 15, pal["text"], bold=True)
    txt(d, 92, ry + 24, meta, 12.5, pal["muted"])
    label = "Done" if ok else "Failed"
    w = d.textlength(label, font=font(12, True)) / S + 20
    rr(d, [504 - w, ry + 4, 504, ry + 32], 9,
       fill=pal["ok_soft"] if ok else pal["danger_soft"])
    txt(d, 504 - w / 2, ry + 8, label, 12, pal["ok"] if ok else pal["danger"],
        bold=True, anchor="ma")
button(d, pal, 36, y + 398, 468, "Clear history", "danger")
save(img, "04-history-light.png")

# 5 — Settings, light
img, d = scaffold(pal, "settings")
y = 116
card(d, pal, y, 168)
txt(d, 36, y + 18, "Appearance", 17, pal["text"], bold=True)
txt(d, 36, y + 46, "Follow your phone, or pick a theme for Share GX6.", 13, pal["muted"])
rr(d, [36, y + 78, 504, y + 140], 14, fill=pal["surface2"], outline=pal["border"])
for i, label in enumerate(["System", "Light", "Dark"]):
    x = 40 + i * 154
    if label == "Light":
        rr(d, [x, y + 82, x + 150, y + 136], 11, fill=pal["primary"])
        col = pal["on_primary"]
    else:
        col = pal["muted"]
    txt(d, x + 75, y + 96, label, 14, col, bold=True, anchor="ma")
y += 184
card(d, pal, y, 430)
txt(d, 36, y + 18, "This device", 17, pal["text"], bold=True)
field(d, pal, y + 52, "Device name", "Galaxy S26 Ultra")
txt(d, 36, y + 140, "Other devices see this name when they connect.", 13, pal["muted"])
button(d, pal, 36, y + 168, 468, "Save name", "secondary")
d.line([36 * S, (y + 236) * S, 504 * S, (y + 236) * S], fill=pal["border"], width=S)
txt(d, 36, y + 250, "Auto-accept files", 15, pal["text"], bold=True)
txt(d, 36, y + 272, "Save incoming files without an approval tap. Off is safer.",
    12.5, pal["muted"])
switch(d, pal, 440, y + 254, False)
d.line([36 * S, (y + 306) * S, 504 * S, (y + 306) * S], fill=pal["border"], width=S)
txt(d, 36, y + 318, "New PIN", 15, pal["text"], bold=True)
txt(d, 36, y + 340, "Ends current sessions and makes a fresh PIN", 13, pal["muted"])
icon(d, "chevron", 484, y + 336, 22, pal["muted"])
txt(d, 36, y + 374, "Show tips again", 15, pal["text"], bold=True)
txt(d, 36, y + 396, "Bring back the one-time tips", 13, pal["muted"])
icon(d, "chevron", 484, y + 392, 22, pal["muted"])
y += 446
card(d, pal, y, 210)
txt(d, 36, y + 18, "Updates", 17, pal["text"], bold=True)
txt(d, 36, y + 46, "Share GX6 version 1.1 · free and unlimited", 13, pal["muted"])
button(d, pal, 36, y + 74, 468, "Check for updates")
button(d, pal, 36, y + 138, 468, "What's new in 1.1", "secondary")
save(img, "05-settings-light.png")

# 6 — Send empty + offline warning, light
img, d = scaffold(pal, "send")
y = 116
rr(d, [16, y, 524, y + 118], 16, fill=(255, 243, 214))
icon(d, "info", 48, y + 32, 24, (122, 82, 0))
txt(d, 72, y + 20, "No Wi-Fi connection found", 15, (122, 82, 0), bold=True)
para(d, 72, y + 46, "Join the same home Wi-Fi as the receiving device, "
     "then search again.", 14, pal["text"], 420)
rr(d, [72, y + 84, 168, y + 112], 10, fill=pal["soft"])
txt(d, 120, y + 89, "Try again", 13, pal["primary"], bold=True, anchor="ma")
y += 134
card(d, pal, y, 372)
txt(d, 36, y + 18, "What are you sending?", 18, pal["text"], bold=True)
empty(d, pal, y + 56, "file", "No files picked yet",
      "Original quality, no compression. Interrupted sends restart "
      "from the beginning.")
button(d, pal, 36, y + 244, 468, "Pick photos / files")
field(d, pal, y + 308, "Text to send (optional)", "…or type text to send", hint=True)
y += 388
card(d, pal, y, 300)
txt(d, 36, y + 18, "Devices on your Wi-Fi", 17, pal["text"], bold=True)
empty(d, pal, y + 52, "search", "No devices found yet",
      "On the other Android phone, open Share GX6 and tap Start receiving. "
      "For iPhone or PC, use the Receive tab QR instead.", "Search again")
save(img, "06-send-empty-offline-light.png")

# 7 — Browser page other devices see, light
img = Image.new("RGB", (W, H), LIGHT["bg"])
d = ImageDraw.Draw(img)
pal = LIGHT
txt(d, 24, 14, "11:48", 14, pal["text"], bold=True)
rr(d, [16, 52, 524, 1080], 20, fill=pal["surface"], outline=pal["border"])
rr(d, [38, 78, 72, 112], 9, fill=RED)
txt(d, 55, 82, "6", 19, (255, 255, 255), bold=True, anchor="ma")
txt(d, 82, 78, "Share GX6", 24, pal["text"], bold=True)
para(d, 38, 124, "Connected to Galaxy S26 Ultra — original quality, "
     "no compression.", 15, pal["muted"], 464)
txt(d, 38, 196, "Send photos or files to the phone", 16, pal["text"], bold=True)
field(d, pal, 228, "Your name (optional)", "So the phone knows who sent it", hint=True)
field(d, pal, 340, "Photos or files", "Choose files…", hint=True)
button(d, pal, 38, 448, 464, "Send")
txt(d, 38, 512, "The phone may ask its owner to approve before saving.",
    13, pal["muted"])
txt(d, 38, 556, "Send text", 16, pal["text"], bold=True)
field(d, pal, 588, "Text", "Type or paste text", hint=True)
button(d, pal, 38, 696, 464, "Send text")
txt(d, 38, 784, "Download from the phone", 16, pal["text"], bold=True)
for i, (name, size) in enumerate([("family-photo.jpg", "3.8 MB"), ("notes.pdf", "210 KB")]):
    ry = 822 + i * 64
    d.line([38 * S, ry * S, 502 * S, ry * S], fill=pal["border"], width=S)
    txt(d, 38, ry + 10, name, 15, pal["text"])
    txt(d, 38, ry + 32, size, 13, pal["muted"])
    txt(d, 502, ry + 16, "Download", 15, pal["primary"], bold=True, anchor="ra")
para(d, 38, 976, "Share GX6 by GeniusX6 (Adhip Pandey) — free and unlimited. "
     "Files travel directly on your local Wi-Fi. No account, no cloud. "
     "Plain HTTP on your home network: use trusted Wi-Fi only.",
     13, pal["muted"], 464)
save(img, "07-browser-page-light.png")
print("done")
