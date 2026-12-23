"""Draws mac/Resources/AppIcon.icns: the same picture as android/res/drawable/icon_front.xml. Needs Pillow."""
import os, subprocess, tempfile
from PIL import Image, ImageDraw

def draw(size):
    k = 4; n = size * k; f = n * 0.8047 / 72; o = n * 0.0977
    im = Image.new("RGBA", (n, n), (0, 0, 0, 0)); d = ImageDraw.Draw(im)
    blue = (31, 94, 255, 255)
    d.rounded_rectangle([o, o, n - o, n - o], n * 0.181, fill=blue)
    def disc(x, y, r, fill):
        x, y, r = o + (x - 18) * f, o + (y - 18) * f, r * f
        d.ellipse([x - r, y - r, x + r, y + r], fill=fill)
    disc(37.8, 65.4, 8.5, (116, 155, 255, 255))
    disc(47.6, 58.5, 15.3, blue); disc(47.6, 58.5, 12.5, (188, 207, 255, 255))
    disc(62, 48.4, 19.3, blue); disc(62, 48.4, 16.5, (255, 255, 255, 255))
    return im.resize((size, size), Image.LANCZOS)

here = os.path.dirname(os.path.abspath(__file__))
with tempfile.TemporaryDirectory() as t:
    s = os.path.join(t, "AppIcon.iconset"); os.mkdir(s)
    # No 16 and 32: macOS puts a grey frame around those, but not when it makes them from the larger ones.
    for p in (128, 256, 512):
        draw(p).save(f"{s}/icon_{p}x{p}.png"); draw(p * 2).save(f"{s}/icon_{p}x{p}@2x.png")
    subprocess.run(["iconutil", "-c", "icns", s, "-o", os.path.join(here, "Resources/AppIcon.icns")], check=True)
