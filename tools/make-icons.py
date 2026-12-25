#!/usr/bin/env python3
"""
Android-On-Screen launcher icon generator (M4 rebrand).

Draws the app icon programmatically with Pillow and writes it into the
standard Android mipmap density folders. Design: a rounded "screen"
outline in dark indigo with a teal Wi-Fi-style connection glyph inside —
evokes remote-controlling a phone screen from another device.

Usage (from repo root):  python3 tools/make-icons.py

GPL-2.0-only, see the COPYING file at the repository root.
"""

import math
import os

from PIL import Image, ImageDraw

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
RES = os.path.join(ROOT, "app", "src", "main", "res")

BG = (255, 255, 255, 255)          # matches @color/ic_launcher_background
INDIGO = (55, 0, 179, 255)         # colorPrimaryDark
TEAL = (3, 218, 197, 255)          # colorAccent

SS = 4  # supersampling factor for smooth edges

# Legacy icon densities (px)
LEGACY = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
# Adaptive-icon foreground densities (108 dp base)
FOREGROUND = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}


def draw_glyph(size, transparent_bg=False, round_clip=False):
    """Render the icon at `size` px (supersampled), return RGBA Image."""
    s = size * SS
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0) if transparent_bg else BG)
    d = ImageDraw.Draw(img)

    if round_clip:
        d.ellipse([0, 0, s - 1, s - 1], fill=BG)

    # --- geometry (fractions of the canvas) ---
    # rounded-rectangle "phone screen", centered, portrait-ish
    sw, sh = s * 0.46, s * 0.72
    x0, y0 = (s - sw) / 2, (s - sh) / 2
    rad = s * 0.07
    stroke = max(2, int(s * 0.045))

    # NOTE: Pillow >=10 rounded_rectangle/ellipse misbehave with float coords,
    # so every coordinate below is int-cast (supersampling keeps edges smooth).
    d.rounded_rectangle([int(x0), int(y0), int(x0 + sw), int(y0 + sh)],
                        radius=int(rad), outline=INDIGO, width=stroke)

    # speaker slit at top of the "screen"
    slit_w = sw * 0.3
    slit_y = int(y0 + sh * 0.075)
    d.rounded_rectangle([int((s - slit_w) / 2), slit_y,
                         int((s + slit_w) / 2), slit_y + stroke],
                        radius=stroke // 2, fill=INDIGO)

    # home dot at bottom
    dot_r = s * 0.022
    cy = y0 + sh * 0.925
    d.ellipse([int(s / 2 - dot_r), int(cy - dot_r), int(s / 2 + dot_r), int(cy + dot_r)], fill=INDIGO)

    # --- teal connection glyph inside the screen: 3 arcs + dot (wifi-ish,
    #     rotated to read as "signal from another device") ---
    gcx, gcy = s / 2, y0 + sh * 0.52
    max_r = sw * 0.34
    for i, frac in enumerate((0.45, 0.72, 1.0)):
        r = max_r * frac
        w = max(2, int(s * 0.038))
        # arc opening downward-right; drawn as partial ellipse ring
        bbox = [int(gcx - r), int(gcy - r), int(gcx + r), int(gcy + r)]
        d.arc(bbox, start=200, end=340, fill=TEAL, width=w)
    dot_r2 = s * 0.035
    d.ellipse([int(gcx - dot_r2), int(gcy - dot_r2), int(gcx + dot_r2), int(gcy + dot_r2)], fill=TEAL)

    return img.resize((size, size), Image.LANCZOS)


def main():
    for dens, px in LEGACY.items():
        out_dir = os.path.join(RES, f"mipmap-{dens}")
        os.makedirs(out_dir, exist_ok=True)
        draw_glyph(px).save(os.path.join(out_dir, "ic_launcher.png"))
        draw_glyph(px, round_clip=True).save(os.path.join(out_dir, "ic_launcher_round.png"))
        print(f"mipmap-{dens}: ic_launcher.png + ic_launcher_round.png ({px}px)")

    for dens, px in FOREGROUND.items():
        out_dir = os.path.join(RES, f"mipmap-{dens}")
        os.makedirs(out_dir, exist_ok=True)
        # adaptive foreground: transparent bg, glyph inside the 66% safe zone
        img = Image.new("RGBA", (px, px), (0, 0, 0, 0))
        glyph = draw_glyph(int(px * 0.72), transparent_bg=True)
        off = (px - glyph.width) // 2
        img.paste(glyph, (off, off), glyph)
        img.save(os.path.join(out_dir, "ic_launcher_foreground.png"))
        print(f"mipmap-{dens}: ic_launcher_foreground.png ({px}px)")


if __name__ == "__main__":
    main()