#!/usr/bin/env python3
"""
Android-On-Screen launcher icon, TV banner, and Play Store graphics generator.

Draws the app icons, Android TV Leanback banner (320x180), and Google Play
Store graphics (512x512 icon, 1024x500 feature graphic, 1280x720 TV banner)
programmatically with Pillow. Design: a rounded "screen" outline in dark indigo
with a teal Wi-Fi-style connection glyph inside — evokes remote-controlling a
phone screen from another device.

Usage (from repo root):  python3 tools/make-icons.py

GPL-2.0-only, see the COPYING file at the repository root.
"""

import os

from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
RES = os.path.join(ROOT, "app", "src", "main", "res")
FASTLANE_IMAGES = os.path.join(
    ROOT, "fastlane", "metadata", "android", "en-US", "images"
)

BG = (255, 255, 255, 255)          # matches @color/ic_launcher_background
INDIGO = (55, 0, 179, 255)         # colorPrimaryDark
INDIGO_DARK = (26, 0, 92)          # deep indigo gradient start
INDIGO_MID = (55, 0, 179)          # colorPrimaryDark gradient mid
INDIGO_LIGHT = (98, 0, 238)        # colorPrimary gradient end
TEAL = (3, 218, 197, 255)          # colorAccent
TEAL_SOFT = (158, 245, 236, 255)   # soft teal accent text
WHITE = (255, 255, 255, 255)
OFF_WHITE = (232, 226, 255, 255)

SS = 4  # supersampling factor for smooth edges

# Preferred sans-serif fonts on Linux hosts (Ubuntu -> Liberation -> DejaVu)
FONT_BOLD_CANDIDATES = [
    "/usr/share/fonts/truetype/ubuntu/Ubuntu-B.ttf",
    "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
]
FONT_MEDIUM_CANDIDATES = [
    "/usr/share/fonts/truetype/ubuntu/Ubuntu-M.ttf",
    "/usr/share/fonts/truetype/ubuntu/Ubuntu-R.ttf",
    "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
]

# Legacy icon densities (px)
LEGACY = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
# Adaptive-icon foreground densities (108 dp base)
FOREGROUND = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}


def load_font(candidates, size, variation=None):
    """Load the first available TrueType font and apply variable weight if supported."""
    for path in candidates:
        if os.path.isfile(path):
            font = ImageFont.truetype(path, size)
            if variation:
                try:
                    font.set_variation_by_name(variation)
                except (OSError, ValueError, AttributeError):
                    pass
            return font
    return ImageFont.load_default()


def make_gradient_bg(w, h):
    """Create a smooth diagonal indigo gradient RGBA canvas."""
    # Build a small gradient image and smoothly scale it up for speed & zero banding
    gw, gh = 256, 128
    grad = Image.new("RGB", (gw, gh))
    px = grad.load()
    for y in range(gh):
        ny = y / (gh - 1)
        for x in range(gw):
            nx = x / (gw - 1)
            t = min(1.0, max(0.0, 0.72 * nx + 0.28 * ny))
            if t < 0.55:
                u = t / 0.55
                c0, c1 = INDIGO_DARK, INDIGO_MID
            else:
                u = (t - 0.55) / 0.45
                c0, c1 = INDIGO_MID, INDIGO_LIGHT
            r = int(c0[0] + (c1[0] - c0[0]) * u)
            g = int(c0[1] + (c1[1] - c0[1]) * u)
            b = int(c0[2] + (c1[2] - c0[2]) * u)
            px[x, y] = (r, g, b)
    return grad.resize((w, h), Image.BICUBIC).convert("RGBA")


def draw_watermark_arcs(canvas, cx, cy, radii, stroke):
    """Overlay subtle concentric teal arcs bleeding cleanly off the bottom-right edges."""
    overlay = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(overlay)
    for idx, r in enumerate(radii):
        alpha = max(14, 34 - idx * 5)
        bbox = [int(cx - r), int(cy - r), int(cx + r), int(cy + r)]
        d.arc(bbox, start=170, end=275, fill=(3, 218, 197, alpha), width=stroke)
    return Image.alpha_composite(canvas, overlay)


def draw_icon_card(canvas, x, y, size, radius):
    """Draw a crisp white rounded-square badge with subtle shadow and app glyph."""
    overlay = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    od = ImageDraw.Draw(overlay)
    sh_off = max(4, size // 32)
    od.rounded_rectangle(
        [x + sh_off, y + sh_off * 2, x + size + sh_off, y + size + sh_off * 2],
        radius=radius,
        fill=(10, 0, 40, 90),
    )
    canvas = Image.alpha_composite(canvas, overlay)

    d = ImageDraw.Draw(canvas)
    d.rounded_rectangle([x, y, x + size, y + size], radius=radius, fill=WHITE)
    glyph_px = int(size * 0.86)
    glyph = draw_glyph(glyph_px, transparent_bg=True)
    off = (size - glyph_px) // 2
    canvas.alpha_composite(glyph, (x + off, y + off))
    return canvas


def draw_tv_banner(w=1280, h=720):
    """Render Android TV banner at (w, h) RGB — crisp at both 1280x720 and 320x180."""
    img = make_gradient_bg(w, h)
    img = draw_watermark_arcs(
        img,
        cx=int(w * 1.06),
        cy=int(h * 1.04),
        radii=[int(h * f) for f in (0.45, 0.67, 0.89, 1.11)],
        stroke=max(4, h // 42),
    )

    # Left icon card (respecting >=10% TV overscan safe margin)
    card_size = int(h * 0.50)  # 360px at 720p -> 90px at 180p
    card_x = int(w * 0.095)
    card_y = (h - card_size) // 2
    img = draw_icon_card(img, card_x, card_y, card_size, radius=int(card_size * 0.22))

    d = ImageDraw.Draw(img)
    text_x = card_x + card_size + int(w * 0.055)

    # Stacked 2-line title so it reads effortlessly from 10 feet away on TV
    font_title_1 = load_font(FONT_BOLD_CANDIDATES, int(h * 0.165), variation="Bold")
    font_title_2 = load_font(FONT_BOLD_CANDIDATES, int(h * 0.165), variation="Bold")
    font_sub = load_font(FONT_MEDIUM_CANDIDATES, int(h * 0.066), variation="Medium")

    line1 = "Android"
    line2 = "On-Screen"
    sub = "LAN Browser Remote"

    # Measure vertical block to center alongside the icon card
    b1 = d.textbbox((0, 0), line1, font=font_title_1)
    b2 = d.textbbox((0, 0), line2, font=font_title_2)
    bs = d.textbbox((0, 0), sub, font=font_sub)
    h1 = b1[3] - b1[1]
    h2 = b2[3] - b2[1]
    hs = bs[3] - bs[1]
    gap1 = int(h * 0.025)
    rule_h = max(4, int(h * 0.012))
    gap_rule = int(h * 0.048)
    gap_sub = int(h * 0.036)
    total_h = h1 + gap1 + h2 + gap_rule + rule_h + gap_sub + hs

    cur_y = (h - total_h) // 2
    d.text((text_x, cur_y - b1[1]), line1, font=font_title_1, fill=WHITE)
    cur_y += h1 + gap1
    d.text((text_x, cur_y - b2[1]), line2, font=font_title_2, fill=TEAL)
    cur_y += h2 + gap_rule

    # Accent divider bar
    rule_w = int(w * 0.14)
    d.rounded_rectangle(
        [text_x, cur_y, text_x + rule_w, cur_y + rule_h],
        radius=rule_h // 2,
        fill=TEAL,
    )
    cur_y += rule_h + gap_sub
    d.text((text_x, cur_y - bs[1]), sub, font=font_sub, fill=OFF_WHITE)

    return img.convert("RGB")


def draw_feature_graphic(w=1024, h=500):
    """Render Google Play feature graphic (1024x500 RGB, 2x supersampled)."""
    sw, sh = w * 2, h * 2
    img = make_gradient_bg(sw, sh)
    img = draw_watermark_arcs(
        img,
        cx=int(sw * 1.05),
        cy=int(sh * 1.04),
        radii=[int(sh * f) for f in (0.45, 0.67, 0.89, 1.11, 1.33)],
        stroke=max(6, sh // 55),
    )

    # Safe margins: keep core icon and text comfortably inside outer ~10%
    card_size = int(sh * 0.46)  # 460px at 2x -> 230px final
    card_x = int(sw * 0.085)
    card_y = (sh - card_size) // 2
    img = draw_icon_card(img, card_x, card_y, card_size, radius=int(card_size * 0.22))

    d = ImageDraw.Draw(img)
    text_x = card_x + card_size + int(sw * 0.048)

    font_title = load_font(FONT_BOLD_CANDIDATES, int(sh * 0.118), variation="Bold")
    font_sub = load_font(FONT_MEDIUM_CANDIDATES, int(sh * 0.054), variation="Medium")
    font_pill = load_font(FONT_BOLD_CANDIDATES, int(sh * 0.035), variation="Medium")
    font_domain = load_font(FONT_MEDIUM_CANDIDATES, int(sh * 0.042), variation="Medium")

    title = "Android-On-Screen"
    subtitle = "Control Android from any web browser"
    pills = ["LAN-Only WiFi", "No Client App", "Open Source"]
    domain = "androidonscreen.com"

    bt = d.textbbox((0, 0), title, font=font_title)
    bs = d.textbbox((0, 0), subtitle, font=font_sub)
    bp = d.textbbox((0, 0), "Ag", font=font_pill)
    bd = d.textbbox((0, 0), domain, font=font_domain)

    ht = bt[3] - bt[1]
    hs = bs[3] - bs[1]
    pill_h = (bp[3] - bp[1]) + int(sh * 0.042)
    hd = bd[3] - bd[1]

    gap_ts = int(sh * 0.038)
    gap_sp = int(sh * 0.068)
    gap_pd = int(sh * 0.064)
    total_h = ht + gap_ts + hs + gap_sp + pill_h + gap_pd + hd
    cur_y = (sh - total_h) // 2

    # Main title
    d.text((text_x, cur_y - bt[1]), title, font=font_title, fill=WHITE)
    cur_y += ht + gap_ts

    # Subtitle
    d.text((text_x, cur_y - bs[1]), subtitle, font=font_sub, fill=OFF_WHITE)
    cur_y += hs + gap_sp

    # Feature pills (translucent dark-indigo fill + teal outline)
    pill_overlay = Image.new("RGBA", img.size, (0, 0, 0, 0))
    pd = ImageDraw.Draw(pill_overlay)
    px = text_x
    pad_x = int(sw * 0.018)
    pill_gap = int(sw * 0.015)
    for label in pills:
        lb = pd.textbbox((0, 0), label, font=font_pill)
        lw = lb[2] - lb[0]
        lh = lb[3] - lb[1]
        pw = lw + pad_x * 2
        pd.rounded_rectangle(
            [px, cur_y, px + pw, cur_y + pill_h],
            radius=pill_h // 2,
            fill=(15, 0, 58, 120),
            outline=(3, 218, 197, 210),
            width=max(2, sh // 250),
        )
        pd.text(
            (px + pad_x - lb[0], cur_y + (pill_h - lh) // 2 - lb[1]),
            label,
            font=font_pill,
            fill=WHITE,
        )
        px += pw + pill_gap
    img = Image.alpha_composite(img, pill_overlay)

    # Domain footer
    d = ImageDraw.Draw(img)
    cur_y += pill_h + gap_pd
    d.text((text_x, cur_y - bd[1]), domain, font=font_domain, fill=TEAL_SOFT)

    return img.convert("RGB").resize((w, h), Image.LANCZOS)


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

    # Android TV Leanback banner (in-APK 320x180 + Play Console 1280x720)
    os.makedirs(FASTLANE_IMAGES, exist_ok=True)
    tv_banner_hd = draw_tv_banner(1280, 720)
    tv_banner_hd.save(os.path.join(FASTLANE_IMAGES, "tvBanner.png"))
    print("fastlane: tvBanner.png (1280x720)")

    banner_path = os.path.join(RES, "mipmap-xhdpi", "banner.png")
    tv_banner_hd.resize((320, 180), Image.LANCZOS).save(banner_path)
    print("mipmap-xhdpi: banner.png (320x180)")

    # Google Play Store high-res app icon (512x512, 32-bit PNG, opaque white bg)
    draw_glyph(512).save(os.path.join(FASTLANE_IMAGES, "icon.png"))
    print("fastlane: icon.png (512x512)")

    # Google Play Store feature graphic (1024x500 RGB PNG)
    draw_feature_graphic(1024, 500).save(
        os.path.join(FASTLANE_IMAGES, "featureGraphic.png")
    )
    print("fastlane: featureGraphic.png (1024x500)")


if __name__ == "__main__":
    main()