"""Renders the PhoneNix mark: every Android launcher icon size, docs/logo.png, and the geometry file the app paints from.

The mark: a phoenix rising, drawn as a mesh (nodes = phones, lines = links), with a crest, a beak and a flame tail.
Redrawn by hand as coordinates from an AI-generated concept sketch (see docs/AI_DISCLOSURE.md); this file is the only
source of the shape. It writes app/lib/ui/logo_geometry.dart, so the in-app logo is the same drawing as the icon.

Run from the repo root:   python tools/make_icon.py            (writes icons + Dart geometry)
Preview only:             python tools/make_icon.py --preview out.png
Needs Pillow. Output is committed (the build doesn't run this).
"""
import math
import sys
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "app/android/app/src/main/res"
DART = ROOT / "app/lib/ui/logo_geometry.dart"

GRAPHITE = (27, 31, 36, 255)  # #1B1F24
ORANGE = (255, 122, 26, 255)  # #FF7A1A, the app's primary
EMBER = (255, 193, 153, 255)  # #FFC199: the eye

# ---- Geometry. Drawn on a 910-unit grid (x centred on 627, y from 190), then scaled to a 0..1 square.


def n(x, y):
    return (round((x - 627) / 910 + 0.5, 4), round((y - 190) / 910, 4))


def mirror(p):
    return (round(1 - p[0], 4), p[1])


# Nodes: name -> (point, radius as a fraction of the glyph size).
R_NODE, R_HUB, R_EYE = 0.029, 0.037, 0.033
_left = {
    "wtip": (258, 213), "w2": (207, 367), "w3": (368, 373), "w4": (290, 510), "w5": (485, 467), "w6": (403, 606),
    "hip": (538, 657), "flame": (492, 795), "tail1": (541, 870), "tail2": (563, 992),
}
NODES = {}
for k, (x, y) in _left.items():
    NODES["L" + k] = (n(x, y), R_NODE)
    NODES["R" + k] = (mirror(n(x, y)), R_NODE)
NODES.update({
    "hub": (n(627, 548), R_HUB),
    "mid": (n(627, 715), R_NODE),
    "tc": (n(627, 930), R_NODE),
    "bot": (n(627, 1095), R_NODE),
})
EYE = (n(678, 318), R_EYE)

# Lines: (from, to) straight, or (from, to, control point) as a quadratic curve. Left side; mirrored below.
_left_lines = [
    ("Lwtip", "Lw2"), ("Lwtip", "Lw3"), ("Lw2", "Lw3"), ("Lw2", "Lw4"), ("Lw3", "Lw4"), ("Lw3", "Lw5"),
    ("Lw4", "Lw5"), ("Lw4", "Lw6"), ("Lw5", "Lw6"), ("hub", "Lw5"), ("hub", "Lw6"), ("Lw6", "Lhip"),
    ("hub", "Lhip"), ("Lhip", "mid", (580, 700)), ("mid", "Lflame"), ("mid", "Ltail1", (585, 790)),
    ("Ltail1", "Ltail2", (548, 940)), ("Ltail2", "bot"),
]
LINES = []
for ln in _left_lines:
    LINES.append(ln)
    a, b = (s.replace("L", "R", 1) if s.startswith("L") else s for s in ln[:2])
    if (a, b) != ln[:2] or len(ln) == 3:
        ctrl = (2 * 627 - ln[2][0], ln[2][1]) if len(ln) == 3 else None
        LINES.append((a, b, ctrl) if ctrl else (a, b))
LINES += [("hub", "mid"), ("mid", "tc"), ("tc", "bot")]
# Neck: two curves from the chest up to the head.
NECK = [((627, 548), (640, 332), (548, 440)), ((627, 548), (668, 338), (700, 445))]


def feather(base, tip, bend):
    """A crescent: two curves from base to tip bulging the same way, [bend] = how far (grid units), sign = side."""
    mx, my = (base[0] + tip[0]) / 2, (base[1] + tip[1]) / 2
    dx, dy = tip[0] - base[0], tip[1] - base[1]
    ln = math.hypot(dx, dy)
    nx, ny = -dy / ln, dx / ln
    c1 = (mx + nx * bend, my + ny * bend)
    c2 = (mx + nx * bend * 0.2, my + ny * bend * 0.2)
    return base, c1, tip, c2


# Filled shapes: crest (3 feathers), beak, and the two outer tail flames.
FEATHERS = [
    feather((664, 312), (540, 236), -50),
    feather((660, 320), (496, 280), -44),
    feather((660, 330), (508, 346), -30),
    feather((684, 312), (764, 392), -54),  # beak
    feather((492, 795), (458, 975), 64),  # left flame
    feather((762, 795), (796, 975), -64),  # right flame
]

LINE_W = 0.023  # fraction of the glyph size


def _pts():
    out = {k: v[0] for k, v in NODES.items()}
    return out


def _quad(p0, c, p1, steps=24):
    return [((1 - t) ** 2 * p0[0] + 2 * (1 - t) * t * c[0] + t * t * p1[0],
             (1 - t) ** 2 * p0[1] + 2 * (1 - t) * t * c[1] + t * t * p1[1]) for t in (i / steps for i in range(steps + 1))]


def shapes():
    """Everything in unit coordinates: (lines as (p0, ctrl, p1)), feathers as (p0, c1, p1, c2), nodes, eye."""
    p = _pts()
    lines = []
    for ln in LINES:
        a, b = p[ln[0]], p[ln[1]]
        c = n(*ln[2]) if len(ln) == 3 else ((a[0] + b[0]) / 2, (a[1] + b[1]) / 2)
        lines.append((a, c, b))
    for s, e, c in NECK:
        lines.append((n(*s), n(*c), n(*e)))
    feathers = [tuple(n(*q) for q in f) for f in FEATHERS]
    nodes = [(pt, r) for pt, r in NODES.values()]
    return lines, feathers, nodes, EYE


def glyph(draw, box, color=ORANGE, eye=EMBER):
    x0, y0, s = box
    P = lambda q: (x0 + q[0] * s, y0 + q[1] * s)
    lines, feathers, nodes, (eye_pt, eye_r) = shapes()
    w = max(1, round(LINE_W * s))
    for a, c, b in lines:
        pts = [P(q) for q in _quad(a, c, b)]
        draw.line(pts, fill=color, width=w)
        for q in pts:  # round joins and caps (Pillow's own joins leave notches on tight curves)
            draw.ellipse([q[0] - w / 2, q[1] - w / 2, q[0] + w / 2, q[1] + w / 2], fill=color)
    for p0, c1, p1, c2 in feathers:
        poly = [P(q) for q in _quad(p0, c1, p1) + _quad(p1, c2, p0)[1:]]
        draw.polygon(poly, fill=color)
    for pt, r in nodes:
        x, y = P(pt)
        draw.ellipse([x - r * s, y - r * s, x + r * s, y + r * s], fill=color)
    x, y = P(eye_pt)
    draw.ellipse([x - eye_r * s, y - eye_r * s, x + eye_r * s, y + eye_r * s], fill=eye)


GLYPH_LEGACY = 0.74  # share of a legacy (rounded square) icon
GLYPH_ADAPTIVE = 0.45  # adaptive: the wing tips (0.67 from the centre) stay inside the 66 dp safe circle of the 108 dp layer


def render(size, *, background=True, rounded=True, glyph_frac=GLYPH_LEGACY, mono=False):
    """One icon at [size] px, drawn 4x larger then scaled down (smooth edges)."""
    big = size * 4
    img = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    layer = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    if background:
        radius = big * 0.22 if rounded else big / 2
        ImageDraw.Draw(img).rounded_rectangle([0, 0, big - 1, big - 1], radius=radius, fill=GRAPHITE)
    g = big * glyph_frac
    off = (big - g) / 2
    white = (255, 255, 255, 255)
    glyph(d, (off, off, g), *((white, white) if mono else ()))
    img.alpha_composite(layer)
    return img.resize((size, size), Image.LANCZOS)


def write_dart():
    lines, feathers, nodes, (eye_pt, eye_r) = shapes()
    f = lambda q: f"Offset({q[0]:.4f}, {q[1]:.4f})"
    out = [
        "// GENERATED by tools/make_icon.py - do not edit by hand. The PhoneNix mark in a 0..1 square, y down.",
        "// The launcher icon is rendered from the same numbers, so the in-app logo matches it.",
        "import 'dart:ui';",
        "",
        f"const logoLineWidth = {LINE_W};",
        "",
        "/// Links: start, control point (quadratic curve; the midpoint for a straight line), end.",
        "const logoLines = <(Offset, Offset, Offset)>[",
        *[f"  ({f(a)}, {f(c)}, {f(b)})," for a, c, b in lines],
        "];",
        "",
        "/// Filled crescents (crest, beak, tail flames): start, control 1, tip, control 2 (back to start).",
        "const logoFeathers = <(Offset, Offset, Offset, Offset)>[",
        *[f"  ({f(a)}, {f(b)}, {f(c)}, {f(d)})," for a, b, c, d in feathers],
        "];",
        "",
        "/// Nodes (phones): centre and radius.",
        "const logoNodes = <(Offset, double)>[",
        *[f"  ({f(p)}, {r})," for p, r in nodes],
        "];",
        "",
        f"const logoEye = ({f(eye_pt)}, {eye_r});",
        "",
    ]
    DART.write_text("\n".join(out), encoding="utf-8")


DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}


def main():
    if len(sys.argv) > 2 and sys.argv[1] == "--preview":
        render(512).save(sys.argv[2])
        return
    for name, k in DENSITIES.items():
        d = RES / f"mipmap-{name}"
        d.mkdir(exist_ok=True)
        render(round(48 * k)).save(d / "ic_launcher.png")
        render(round(48 * k), rounded=False).save(d / "ic_launcher_round.png")
        fg = round(108 * k)
        render(fg, background=False, glyph_frac=GLYPH_ADAPTIVE).save(d / "ic_launcher_foreground.png")
        render(fg, background=False, glyph_frac=GLYPH_ADAPTIVE, mono=True).save(d / "ic_launcher_monochrome.png")
    render(512).save(ROOT / "docs/logo.png")
    write_dart()
    print("icons + logo_geometry.dart written")


if __name__ == "__main__":
    main()
