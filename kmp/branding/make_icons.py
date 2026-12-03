"""Omnivox placeholder icon: radio waves around a dot on an indigo-to-teal tile.
Writes icon-1024.png (full bleed, for iOS), icon-rounded-1024.png (macOS/Windows/
Linux/Android shape), Omnivox.icns, Omnivox.ico, Omnivox.png and Android mipmaps."""
import os, subprocess, sys
from PIL import Image, ImageDraw, ImageFilter

S = 1024
here = os.path.dirname(os.path.abspath(__file__))

def tile(size):
    g = Image.new("RGB", (size, size))
    a, b = (30, 27, 75), (13, 148, 136)   # indigo-950 -> teal-600
    px = g.load()
    for y in range(size):
        for x in range(size):
            t = (x + y) / (2 * (size - 1))
            px[x, y] = tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))
    return g

def waves(img):
    d = ImageDraw.Draw(img)
    c = S / 2
    w = int(S * 0.045)
    for i, r in enumerate((0.17, 0.27, 0.37)):
        rr = S * r
        box = (c - rr, c - rr, c + rr, c + rr)
        alpha = 255 - i * 55
        col = (255, 255, 255, alpha)
        d.arc(box, 135, 225, fill=col, width=w)   # left
        d.arc(box, -45, 45, fill=col, width=w)    # right
    rd = S * 0.085
    d.ellipse((c - rd, c - rd, c + rd, c + rd), fill=(255, 255, 255, 255))
    return img

base = tile(S).convert("RGBA")
art = waves(Image.new("RGBA", (S, S), (0, 0, 0, 0)))
full = Image.alpha_composite(base, art).convert("RGB")
full.save(os.path.join(here, "icon-1024.png"))

# Rounded tile with the macOS margin (824 of 1024).
inner = 824
m = Image.new("L", (S * 4, S * 4), 0)
o = (S - inner) // 2
ImageDraw.Draw(m).rounded_rectangle((o * 4, o * 4, (o + inner) * 4, (o + inner) * 4), radius=int(inner * 0.225 * 4), fill=255)
m = m.resize((S, S), Image.LANCZOS)
shadow = Image.new("RGBA", (S, S), (0, 0, 0, 0))
shadow.putalpha(m.filter(ImageFilter.GaussianBlur(12)).point(lambda v: int(v * 0.35)))
small = full.resize((inner, inner), Image.LANCZOS)
placed = Image.new("RGBA", (S, S), (0, 0, 0, 0))
placed.paste(small, (o, o))
placed.putalpha(m)
rounded = Image.alpha_composite(shadow, placed)
rounded.save(os.path.join(here, "icon-rounded-1024.png"))
rounded.resize((512, 512), Image.LANCZOS).save(os.path.join(here, "Omnivox.png"))
rounded.save(os.path.join(here, "Omnivox.ico"), sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])

iconset = os.path.join(here, "Omnivox.iconset")
os.makedirs(iconset, exist_ok=True)
for s in (16, 32, 128, 256, 512):
    rounded.resize((s, s), Image.LANCZOS).save(os.path.join(iconset, f"icon_{s}x{s}.png"))
    rounded.resize((s * 2, s * 2), Image.LANCZOS).save(os.path.join(iconset, f"icon_{s}x{s}@2x.png"))
if sys.platform == "darwin":
    subprocess.run(["iconutil", "-c", "icns", iconset, "-o", os.path.join(here, "Omnivox.icns")], check=True)

# Android legacy launcher icons.
res = os.path.join(here, "..", "androidApp", "src", "main", "res")
for name, s in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)):
    d = os.path.join(res, f"mipmap-{name}")
    os.makedirs(d, exist_ok=True)
    rounded.resize((s, s), Image.LANCZOS).save(os.path.join(d, "ic_launcher.png"))
print("icons written")
