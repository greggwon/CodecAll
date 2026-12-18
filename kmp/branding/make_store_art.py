#!/usr/bin/env python3
"""Store artwork from icon-1024.png, into kmp/branding/store/:

  play-icon-512.png        Google Play app icon (512x512, full bleed; Play rounds it)
  play-feature-1024x500.png Google Play feature graphic
  ms-store-logo-1080.png   Microsoft Store 1:1 logo (1080x1080)
  ms-store-logo-300.png    Microsoft Store 1:1 logo (300x300)

Rerun after replacing icon-1024.png with real artwork."""
import os
from PIL import Image, ImageDraw, ImageFont

here = os.path.dirname(os.path.abspath(__file__))
out = os.path.join(here, "store")
os.makedirs(out, exist_ok=True)
icon = Image.open(os.path.join(here, "icon-1024.png")).convert("RGB")

icon.resize((512, 512), Image.LANCZOS).save(os.path.join(out, "play-icon-512.png"))
icon.resize((1080, 1080), Image.LANCZOS).save(os.path.join(out, "ms-store-logo-1080.png"))
icon.resize((300, 300), Image.LANCZOS).save(os.path.join(out, "ms-store-logo-300.png"))


def font(size, bold):
    for path in [
        "/System/Library/Fonts/Supplemental/Arial Bold.ttf" if bold else "/System/Library/Fonts/Supplemental/Arial.ttf",
        "/Library/Fonts/Arial Bold.ttf" if bold else "/Library/Fonts/Arial.ttf",
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf" if bold else "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    ]:
        if os.path.exists(path):
            return ImageFont.truetype(path, size)
    return ImageFont.load_default()


# Feature graphic: the icon's own gradient across the banner, the waves mark
# at the left, the name and what it does at the right.
W, H = 1024, 500
c0, c1 = (0x1E, 0x23, 0x4E), (0x0F, 0x8C, 0x80)  # the icon's corners
fg = Image.new("RGB", (W, H))
px = fg.load()
for y in range(H):
    for x in range(W):
        t = (x / (W - 1)) * 0.7 + (y / (H - 1)) * 0.3
        px[x, y] = tuple(round(a + (b - a) * t) for a, b in zip(c0, c1))
# The mark: the middle of the full-bleed icon, without its own background
# edges, faded into the banner.
mark = icon.crop((60, 190, 964, 834)).resize((380, 271), Image.LANCZOS)
mask = Image.new("L", mark.size, 0)
mpx = mask.load()
for y in range(mark.size[1]):
    for x in range(mark.size[0]):
        r, g, b = mark.getpixel((x, y))
        mpx[x, y] = max(0, min(255, (min(r, g, b) - 90) * 2))  # only the light waves
fg.paste((255, 255, 255), (40, (H - mark.size[1]) // 2), mask)
d = ImageDraw.Draw(fg)
d.text((440, 150), "Omnivox", font=font(96, True), fill=(255, 255, 255))
d.text((444, 268), "DMR · P25 · YSF · NXDN", font=font(34, False), fill=(225, 240, 238))
d.text((444, 314), "D-STAR · EchoLink", font=font(34, False), fill=(225, 240, 238))
d.text((444, 372), "Amateur digital voice, no radio needed", font=font(26, False), fill=(200, 225, 222))
fg.save(os.path.join(out, "play-feature-1024x500.png"))
print("wrote", out)
