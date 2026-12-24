"""Makes the icon and the banner for Google Play, and the picture for links to GitHub, from Relay's logo and social.html: python3 store/pictures.py. Needs rsvg-convert and Swift."""
import re
import shutil
import subprocess
from pathlib import Path

here = Path(__file__).resolve().parent
logo = (here / "../docs/images/logo.svg").read_text()
inside = re.search(r"<g .*</g>", logo).group(0)


def render(svg, name, *options):
    subprocess.run(["rsvg-convert", *options, "-o", str(here / name)], input=svg.encode(), check=True)


# Google rounds the corners itself. It wants a picture with an alpha channel, which an entirely solid one would not get.
render(f'<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="0 0 72 72"><rect width="72" height="72" fill="#1F5EFF" fill-opacity="0.995"/>{inside}</svg>', "icon.png")


social = here / "../docs/images/social.png"
subprocess.run(["swift", str(here / "snap.swift"), str(here / "social.html"), str(social)], check=True)
shutil.copy(social, here / "../website/public/social.png")
# Google Play's banner is the same picture, 1024 x 500 and without transparency.
subprocess.run(["sips", "-Z", "1024", str(social), "--out", str(here / "banner.png")], check=True, capture_output=True)
subprocess.run(["sips", "-c", "500", "1024", "-s", "format", "jpeg", "-s", "formatOptions", "95", str(here / "banner.png"), "--out", str(here / "banner.jpg")], check=True, capture_output=True)
(here / "banner.png").unlink()
