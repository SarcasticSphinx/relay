"""Makes the icon and the banner for Google Play, and the picture for links to GitHub, from Relay's logo, the README's picture and social.html: python3 store/pictures.py. Needs rsvg-convert and Swift."""
import base64
import re
import shutil
import subprocess
from pathlib import Path

here = Path(__file__).resolve().parent
logo = (here / "../docs/images/logo.svg").read_text()
inside = re.search(r"<g .*</g>", logo).group(0)
apps = base64.b64encode((here / "../docs/images/apps-dark.png").read_bytes()).decode()


def render(svg, name, *options):
    subprocess.run(["rsvg-convert", *options, "-o", str(here / name)], input=svg.encode(), check=True)


# Google rounds the corners itself. It wants a picture with an alpha channel, which an entirely solid one would not get.
render(f'<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="0 0 72 72"><rect width="72" height="72" fill="#1F5EFF" fill-opacity="0.995"/>{inside}</svg>', "icon.png")


def cut(name, x, y, w, h, r, left, top, scale):
    """A part of the README's picture with round corners."""
    return (f'<clipPath id="{name}"><rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{r}"/></clipPath>'
            f'<g transform="translate({left} {top}) scale({scale}) translate({-x} {-y})"><use href="#apps" clip-path="url(#{name})"/></g>')


font = "font-family=\"'SF Pro Display','Helvetica Neue',sans-serif\""


def banner(name, width, high):
    """The phone ends above what only the edition on GitHub has."""
    render(f'''<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="{width}" height="{width * high // 1024}" viewBox="0 0 1024 {high}">
<defs><image id="apps" width="1960" height="1180" xlink:href="data:image/png;base64,{apps}"/></defs>
<rect width="1024" height="{high}" fill="#EEF2FB"/>
<g transform="translate(64 {high - 412})"><rect width="60" height="60" rx="13.3" fill="#1F5EFF"/><g transform="scale({60 / 72})">{inside}</g></g>
<text x="140" y="{high - 370}" {font} font-weight="600" font-size="34" fill="#16181D">Relay</text>
<text x="62" y="{high - 270}" {font} font-weight="700" font-size="46" fill="#16181D">Phone &amp; Laptop,</text>
<text x="62" y="{high - 212}" {font} font-weight="700" font-size="46" fill="#16181D">Fused</text>
<text x="64" y="{high - 156}" {font} font-size="21" fill="#3A3F4B">What you start on one</text>
<text x="64" y="{high - 128}" {font} font-size="21" fill="#3A3F4B">is ready on the other.</text>
{cut("mac", 73, 291, 578, 546, 34, 468, high - 340, 0.46)}
{cut("phone", 703, 112, 502, 904, 78, 668, high - 406, 0.66)}
</svg>''', name)


banner("banner.png", 1024, 500)
social = here / "../docs/images/social.png"
subprocess.run(["swift", str(here / "snap.swift"), str(here / "social.html"), str(social)], check=True)
shutil.copy(social, here / "../website/public/social.png")
# No transparency in the one for Google Play.
subprocess.run(["sips", "-s", "format", "jpeg", "-s", "formatOptions", "95", str(here / "banner.png"), "--out", str(here / "banner.jpg")], check=True, capture_output=True)
(here / "banner.png").unlink()
