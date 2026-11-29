# Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
# SPDX-License-Identifier: LicenseRef-Proprietary

"""Console web icons from the Dahae logo (design/dahae-3d/out/appicon, see its render_all.py).

  python -I scripts/app_icons.py

The console ships only as a web app. The customer icons come from the same renders (U1).
"""
import pathlib

from PIL import Image, ImageDraw

REPO = pathlib.Path(__file__).resolve().parents[1]
SRC = REPO / "design" / "dahae-3d" / "out" / "appicon"
APPS = REPO / "app" / "apps"
LIGHT = "#EFF9FB"  # design/dahae-3d/scripts/post.py BG_LIGHT
LANCZOS = Image.Resampling.LANCZOS


def logo(name):
    im = Image.open(SRC / name).convert("RGBA")
    return im.crop(im.getbbox())


def placed(mark, px, box, bg=None, radius=0.0):
    """Mark scaled into a centred box (fraction of the canvas) on a transparent, square or rounded canvas."""
    k = box * px / max(mark.size)
    m = mark.resize((max(1, round(mark.width * k)), max(1, round(mark.height * k))), LANCZOS)
    canvas = Image.new("RGBA", (px, px), (0, 0, 0, 0))
    if bg:
        plate = Image.new("RGBA", (px, px), bg)
        mask = Image.new("L", (px, px), 0)
        ImageDraw.Draw(mask).rounded_rectangle((0, 0, px - 1, px - 1), radius=round(radius * px), fill=255)
        canvas.paste(plate, mask=mask)
    canvas.alpha_composite(m, ((px - m.width) // 2, (px - m.height) // 2))
    return canvas


def save(im, path):
    path.parent.mkdir(parents=True, exist_ok=True)
    im.save(path, optimize=True)


def console(flat):
    web = APPS / "console" / "web"
    save(placed(flat, 32, 0.86), web / "favicon.png")
    for px in (192, 512):
        save(placed(flat, px, 0.56, LIGHT).convert("RGB"), web / "icons" / f"Icon-{px}.png")
        # Maskable: keep the mark inside the 80% safe circle.
        save(placed(flat, px, 0.5, LIGHT).convert("RGB"), web / "icons" / f"Icon-maskable-{px}.png")


def main():
    console(logo("logo_flat_1024.png"))
    print("app icons: console written")


if __name__ == "__main__":
    main()
