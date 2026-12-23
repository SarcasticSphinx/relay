"""Draws mac/Resources/AppIcon.icns: the same picture as android/res/drawable/icon_front.xml. Needs Pillow."""
import os, subprocess, tempfile
from PIL import Image, ImageDraw

def draw(size):
    k = 4; n = size * k; f = n * 0.8047 / 72; o = n * 0.0977
    im = Image.new("RGBA", (n, n), (0, 0, 0, 0)); d = ImageDraw.Draw(im)
    blue, white = (31, 94, 255, 255), (255, 255, 255, 255)
    d.rounded_rectangle([o, o, n - o, n - o], n * 0.181, fill=blue)
    def box(x0, y0, x1, y1, r, **kw):
        d.rounded_rectangle([o + (x0 - 18.5) * f, o + (y0 - 19.5) * f, o + (x1 - 18.5) * f, o + (y1 - 19.5) * f], r * f, **kw)
    box(33, 37, 71, 65, 5.5, outline=white, width=round(5 * f))
    box(57, 44, 79, 77, 6.5, fill=blue)
    box(60, 47, 76, 74, 4, fill=white)
    return im.resize((size, size), Image.LANCZOS)

here = os.path.dirname(os.path.abspath(__file__))
with tempfile.TemporaryDirectory() as t:
    s = os.path.join(t, "AppIcon.iconset"); os.mkdir(s)
    for p in (16, 32, 128, 256, 512):
        draw(p).save(f"{s}/icon_{p}x{p}.png"); draw(p * 2).save(f"{s}/icon_{p}x{p}@2x.png")
    subprocess.run(["iconutil", "-c", "icns", s, "-o", os.path.join(here, "Resources/AppIcon.icns")], check=True)
