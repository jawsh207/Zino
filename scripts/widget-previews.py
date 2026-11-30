#!/usr/bin/env python3
"""Draws the widget previews shown in the launcher's widget list on Android 8 to 11.

Android 12 and later draw previews from the layouts in res/layout/widget_*_preview.xml instead,
in the phone's own colours. This script draws the same sample content as pictures, in the light
colours from res/values/widget_colors.xml, so the two look alike. Each preview is written as SVG
and turned into a PNG with rsvg-convert, at 3x (xxhdpi), into res/drawable-nodpi/.

Run it again after changing a widget's look:  python3 scripts/widget-previews.py
"""
import base64
import pathlib
import subprocess
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
RES = ROOT / "app/src/main/res"
OUT = RES / "drawable-nodpi"
SCALE = 3

# Light widget colours, as in res/values/widget_colors.xml.
BG, ON, MUTED, ACCENT, ON_ACCENT, STRONG, DIVIDER = (
    "#F7F2FA", "#1D1B20", "#49454F", "#E8DEF8", "#1D192B", "#5012B0", "#1D1B20")
LOGO_BG = "#5012B0"  # res/values/ic_launcher_background.xml

# Material icon paths, as in res/drawable/ic_widget_*.xml.
EDIT = ("M3,17.25V21h3.75L17.81,9.94l-3.75,-3.75L3,17.25zM20.71,7.04c0.39,-0.39 0.39,-1.02 0,-1.41"
        "l-2.34,-2.34c-0.39,-0.39 -1.02,-0.39 -1.41,0l-1.83,1.83 3.75,3.75 1.83,-1.83z")
WALLET = ("M21,18v1c0,1.1 -0.9,2 -2,2H5c-1.11,0 -2,-0.9 -2,-2V5c0,-1.1 0.89,-2 2,-2h14c1.1,0 2,0.9 2,2v1"
          "h-9c-1.11,0 -2,0.9 -2,2v8c0,1.1 0.89,2 2,2h9zM12,16h10V8H12v8zM16,13.5c-0.83,0 -1.5,-0.67 "
          "-1.5,-1.5s0.67,-1.5 1.5,-1.5 1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5z")
EYE = ("M12,4.5C7,4.5 2.73,7.61 1,12c1.73,4.39 6,7.5 11,7.5s9.27,-3.11 11,-7.5c-1.73,-4.39 -6,-7.5 "
       "-11,-7.5zM12,17c-2.76,0 -5,-2.24 -5,-5s2.24,-5 5,-5 5,2.24 5,5 -2.24,5 -5,5zM12,9c-1.66,0 -3,1.34 "
       "-3,3s1.34,3 3,3 3,-1.34 3,-3 -1.34,-3 -3,-3z")

# The sample posts, as in widget_feed_preview.xml: name, time, initial, avatar colour, lines.
POSTS = [
    ("Mika", "5m", "M", "#7D5260", ["Morning walk by the harbour. The fog", "is finally lifting."]),
    ("River", "18m", "R", "#386A20", ["Anyone running a relay on a small", "home server? Looking for tips."]),
    ("Ada", "1h", "A", "#5012B0", ["Notes from tonight's meetup are up.", "Thanks to everyone who came!"]),
]


def icon(path, x, y, size, color):
    """A 24-unit Material icon drawn [size] across with its top left at x, y."""
    return f'<path transform="translate({x},{y}) scale({size / 24})" fill="{color}" d="{path}"/>'


def text(x, y, value, size, color, bold=False, anchor="start"):
    """One line of Roboto text with its baseline at y."""
    weight = 700 if bold else 400
    value = value.replace("&", "&amp;").replace("<", "&lt;")
    return (f'<text x="{x}" y="{y}" font-family="Roboto" font-size="{size}" font-weight="{weight}" '
            f'fill="{color}" text-anchor="{anchor}">{value}</text>')


def logo(cx, cy, r):
    """Zino's round launcher icon: the adaptive foreground over the brand colour, cut to a circle."""
    png = (RES / "mipmap-xxxhdpi/ic_launcher_foreground.png").read_bytes()
    data = base64.b64encode(png).decode()
    # The foreground is 108 units with the visible part in the middle 72.
    full = 2 * r * 108 / 72
    return (f'<clipPath id="logo"><circle cx="{cx}" cy="{cy}" r="{r}"/></clipPath>'
            f'<g clip-path="url(#logo)"><circle cx="{cx}" cy="{cy}" r="{r}" fill="{LOGO_BG}"/>'
            f'<image x="{cx - full / 2}" y="{cy - full / 2}" width="{full}" height="{full}" '
            f'href="data:image/png;base64,{data}"/></g>')


def compose():
    """The Write a post widget: the pill alone, on nothing."""
    w, h = 250, 56
    body = [f'<rect x="4" y="4" width="{w - 8}" height="{h - 8}" rx="24" fill="{ACCENT}"/>',
            logo(4 + 8 + 16, h / 2, 16),
            text(56, h / 2 + 5, "What's on your mind?", 15, ON_ACCENT),
            icon(EDIT, w - 4 - 16 - 20, h / 2 - 10, 20, ON_ACCENT)]
    return w, h, body


def wallet():
    """The wallet widget with a sample balance."""
    w, h = 170, 100
    body = [f'<rect width="{w}" height="{h}" rx="24" fill="{BG}"/>',
            icon(WALLET, 16, 17, 18, STRONG),
            text(42, 30.5, "Wallet", 13, MUTED),
            icon(EYE, w - 8 - 36 + 8, 16, 20, MUTED),
            text(16, 70, "21,000 sats", 22, ON, bold=True),
            text(16, 88, "As of 10:15 AM", 12, MUTED)]
    return w, h, body


def feed():
    """The Following widget with three sample posts."""
    w, row = 320, 78
    top = 56
    h = top + row * len(POSTS)
    body = [f'<rect width="{w}" height="{h}" rx="24" fill="{BG}"/>',
            text(16, 34, "Following", 16, ON, bold=True),
            f'<circle cx="{w - 8 - 20}" cy="28" r="20" fill="{ACCENT}"/>',
            icon(EDIT, w - 8 - 30, 18, 20, ON_ACCENT)]
    for i, (name, time, initial, color, lines) in enumerate(POSTS):
        y = top + i * row
        if i:
            body.append(f'<rect x="0" y="{y}" width="{w}" height="1" fill="{DIVIDER}" fill-opacity="0.12"/>')
        body += [f'<circle cx="34" cy="{y + 28}" r="18" fill="{color}"/>',
                 text(34, y + 33, initial, 15, "#FFFFFF", bold=True, anchor="middle"),
                 text(64, y + 24, name, 14, ON, bold=True),
                 text(w - 16, y + 24, time, 12, MUTED, anchor="end")]
        body += [text(64, y + 44 + 18 * n, line, 14, ON) for n, line in enumerate(lines)]
    return w, h, body


def main():
    """Draws every preview."""
    OUT.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        for name, draw in [("compose", compose), ("wallet", wallet), ("feed", feed)]:
            w, h, body = draw()
            svg = (f'<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" '
                   f'viewBox="0 0 {w} {h}">{"".join(body)}</svg>')
            source = pathlib.Path(tmp) / f"{name}.svg"
            source.write_text(svg)
            target = OUT / f"widget_preview_{name}.png"
            subprocess.run(["rsvg-convert", "-z", str(SCALE), "-o", str(target), str(source)], check=True)
            print(target.relative_to(ROOT))


if __name__ == "__main__":
    main()
