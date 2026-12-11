"""Generate the A相册 (Agallary) Luminous Prism Bloom adaptive icon.

Single source of geometry: emits Android VectorDrawables (Light, Dark, Monochrome),
matching SVGs, and high-resolution preview PNGs from the exact same node lists.

Outputs:
  - app/src/main/res/drawable/ic_launcher_background.xml       (Light mode)
  - app/src/main/res/drawable/ic_launcher_foreground.xml       (Light mode)
  - app/src/main/res/drawable/ic_launcher_monochrome.xml       (Themed monochrome)
  - app/src/main/res/drawable-night/ic_launcher_background.xml (Dark mode)
  - app/src/main/res/drawable-night/ic_launcher_foreground.xml (Dark mode)
  - tools/icon/*.svg and preview_*.png

Dependencies: Pillow + numpy (resvg-py optional; built-in analytical numpy/PIL
supersampled renderer produces crisp previews with zero extra binaries).
"""
import io
import math
import os

import numpy as np
from PIL import Image, ImageDraw

try:
    import resvg_py
except ImportError:
    resvg_py = None

OUT = os.path.dirname(os.path.abspath(__file__))
RES_ROOT = os.path.normpath(os.path.join(OUT, "..", "..", "app", "src", "main", "res"))
RES_DRAWABLE = os.path.join(RES_ROOT, "drawable")
RES_DRAWABLE_NIGHT = os.path.join(RES_ROOT, "drawable-night")

CX, CY = 54.0, 54.0
K_CIRCLE = 4.0 * (math.sqrt(2.0) - 1.0) / 3.0  # 0.5522847...


# ---------------------------------------------------------------- color math
def fmt(v):
    s = f"{v:.2f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def hex_to_rgb(h):
    h = h.lstrip("#")
    return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16))


def rgb_to_hex(rgb):
    r, g, b = (max(0, min(255, int(round(c)))) for c in rgb)
    return f"#{r:02X}{g:02X}{b:02X}"


def mix_hex(c1, c2, t):
    r1, g1, b1 = hex_to_rgb(c1)
    r2, g2, b2 = hex_to_rgb(c2)
    return rgb_to_hex((r1 + (r2 - r1) * t, g1 + (g2 - g1) * t, b1 + (b2 - b1) * t))


def optical_multiply(c1, c2, lift=0.14, sat_boost=1.18):
    """Simulate stained-glass subtractive multiply blend on bright porcelain canvas.

    Uses a balanced blend of true multiply and chromatic average so dark-blue/red
    overlaps stay jewel-clear and never turn murky.
    """
    r1, g1, b1 = [c / 255.0 for c in hex_to_rgb(c1)]
    r2, g2, b2 = [c / 255.0 for c in hex_to_rgb(c2)]
    # 78% optical multiply + 22% translucent average keeps high-chroma pairs luminous
    rm, gm, bm = r1 * r2, g1 * g2, b1 * b2
    ra, ga, ba = 0.5 * (r1 + r2), 0.5 * (g1 + g2), 0.5 * (b1 + b2)
    r = 0.78 * rm + 0.22 * ra
    g = 0.78 * gm + 0.22 * ga
    b = 0.78 * bm + 0.22 * ba
    # Gentle luminance lift for crystal clarity
    r = r + (1.0 - r) * lift
    g = g + (1.0 - g) * lift
    b = b + (1.0 - b) * lift
    # Saturation boost around perceptual luma
    luma = 0.299 * r + 0.587 * g + 0.114 * b
    r = luma + (r - luma) * sat_boost
    g = luma + (g - luma) * sat_boost
    b = luma + (b - luma) * sat_boost
    return rgb_to_hex((r * 255.0, g * 255.0, b * 255.0))


def optical_screen_jewel(c1, c2, glow=0.38):
    """Simulate backlit translucent crystal overlap on dark obsidian canvas."""
    r1, g1, b1 = [c / 255.0 for c in hex_to_rgb(c1)]
    r2, g2, b2 = [c / 255.0 for c in hex_to_rgb(c2)]
    ra, ga, ba = 0.5 * (r1 + r2), 0.5 * (g1 + g2), 0.5 * (b1 + b2)
    rs = 1.0 - (1.0 - r1) * (1.0 - r2)
    gs = 1.0 - (1.0 - g1) * (1.0 - g2)
    bs = 1.0 - (1.0 - b1) * (1.0 - b2)
    r = ra * (1.0 - glow) + rs * glow
    g = ga * (1.0 - glow) + gs * glow
    b = ba * (1.0 - glow) + bs * glow
    luma = 0.299 * r + 0.587 * g + 0.114 * b
    r = luma + (r - luma) * 1.12
    g = luma + (g - luma) * 1.12
    b = luma + (b - luma) * 1.12
    return rgb_to_hex((r * 255.0, g * 255.0, b * 255.0))


# ---------------------------------------------------------------- path builder
class P:
    """Absolute SVG/VectorDrawable path builder with exact curve sampling."""

    def __init__(self):
        self.cmds = []

    def M(self, x, y):
        self.cmds.append(("M", [(x, y)]))
        return self

    def L(self, x, y):
        self.cmds.append(("L", [(x, y)]))
        return self

    def Q(self, x1, y1, x, y):
        self.cmds.append(("Q", [(x1, y1), (x, y)]))
        return self

    def C(self, x1, y1, x2, y2, x, y):
        self.cmds.append(("C", [(x1, y1), (x2, y2), (x, y)]))
        return self

    def Z(self):
        self.cmds.append(("Z", []))
        return self

    def d(self):
        out = []
        for c, pts in self.cmds:
            if c == "Z":
                out.append("Z")
            else:
                out.append(c + " ".join(f"{fmt(x)},{fmt(y)}" for x, y in pts))
        return " ".join(out)

    def rings(self, n=28):
        rings, cur, last = [], [], (0.0, 0.0)
        for c, pts in self.cmds:
            if c == "M":
                if cur:
                    rings.append(cur)
                cur = [pts[0]]
                last = pts[0]
            elif c == "L":
                cur.append(pts[0])
                last = pts[0]
            elif c == "Q":
                (x1, y1), (x, y) = pts
                for i in range(1, n + 1):
                    t = i / n
                    u = 1.0 - t
                    cur.append((
                        u * u * last[0] + 2 * u * t * x1 + t * t * x,
                        u * u * last[1] + 2 * u * t * y1 + t * t * y,
                    ))
                last = (x, y)
            elif c == "C":
                (x1, y1), (x2, y2), (x, y) = pts
                for i in range(1, n + 1):
                    t = i / n
                    u = 1.0 - t
                    cur.append((
                        u**3 * last[0] + 3 * u * u * t * x1 + 3 * u * t * t * x2 + t**3 * x,
                        u**3 * last[1] + 3 * u * u * t * y1 + 3 * u * t * t * y2 + t**3 * y,
                    ))
                last = (x, y)
            elif c == "Z":
                if cur:
                    rings.append(cur)
                cur = []
        if cur:
            rings.append(cur)
        return rings


def rot(pt, ang_deg, cx=CX, cy=CY):
    a = math.radians(ang_deg)
    ca, sa = math.cos(a), math.sin(a)
    x, y = pt
    return (cx + x * ca - y * sa, cy + x * sa + y * ca)


def append_arc_cubic(p, cx, cy, r, a0, a1, tf):
    """Append circular arc from a0 to a1 (radians) using exact cubic segments."""
    span = a1 - a0
    segs = max(1, int(math.ceil(abs(span) / (math.pi / 2.0))))
    da = span / segs
    k = (4.0 / 3.0) * math.tan(da / 4.0)
    for i in range(segs):
        t0 = a0 + i * da
        t1 = t0 + da
        c0, s0 = math.cos(t0), math.sin(t0)
        c1, s1 = math.cos(t1), math.sin(t1)
        p1 = (cx + r * (c0 - k * s0), cy + r * (s0 + k * c0))
        p2 = (cx + r * (c1 + k * s1), cy + r * (s1 - k * c1))
        pe = (cx + r * c1, cy + r * s1)
        p.C(*tf(p1), *tf(p2), *tf(pe))


def circle_path(cx, cy, r):
    p = P().M(cx + r, cy)
    p.C(cx + r, cy + K_CIRCLE * r, cx + K_CIRCLE * r, cy + r, cx, cy + r)
    p.C(cx - K_CIRCLE * r, cy + r, cx - r, cy + K_CIRCLE * r, cx - r, cy)
    p.C(cx - r, cy - K_CIRCLE * r, cx - K_CIRCLE * r, cy - r, cx, cy - r)
    p.C(cx + K_CIRCLE * r, cy - r, cx + r, cy - K_CIRCLE * r, cx + r, cy)
    return p.Z()


def petal_path(ang_deg, d1, r1, d2, r2, grow=0.0, dx=0.0, dy=0.0):
    """Exact G1-smooth sculpted capsule-petal (convex hull of two circles).

    Local centerline points along +x from inner circle (d1, 0, r1)
    to outer circle (d2, 0, r2), then rotated by ang_deg around (CX+dx, CY+dy).
    """
    rr1 = max(0.2, r1 + grow)
    rr2 = max(0.2, r2 + grow)
    dist = d2 - d1
    s = max(-0.98, min(0.98, (rr2 - rr1) / dist))
    phi = math.asin(s)
    alpha = math.pi / 2.0 + phi

    tf = lambda pt: rot(pt, ang_deg, CX + dx, CY + dy)

    start_pt = (d2 + rr2 * math.cos(-alpha), rr2 * math.sin(-alpha))
    p = P().M(*tf(start_pt))
    append_arc_cubic(p, d2, 0.0, rr2, -alpha, alpha, tf)
    inner_top = (d1 + rr1 * math.cos(alpha), rr1 * math.sin(alpha))
    p.L(*tf(inner_top))
    append_arc_cubic(p, d1, 0.0, rr1, alpha, 2.0 * math.pi - alpha, tf)
    p.Z()
    return p


def petal_lens_path(ang1_deg, ang2_deg, d1, r1, d2, r2):
    """Exact analytical intersection lens of two adjacent identical petals."""
    half_angle = math.radians((ang2_deg - ang1_deg) / 2.0)  # 22.5 deg
    ang_mid = 0.5 * (ang1_deg + ang2_deg)
    ux, uy = math.cos(half_angle), math.sin(half_angle)

    dist = d2 - d1
    phi = math.asin((r2 - r1) / dist)
    alpha = math.pi / 2.0 + phi
    nx, ny = math.cos(alpha), math.sin(alpha)

    def ray_circle(dc, rc):
        b = dc * ux
        disc = b * b - (dc * dc - rc * rc)
        if disc < 0:
            return []
        sq = math.sqrt(disc)
        return [b - sq, b + sq]

    t_c1 = ray_circle(d1, r1)
    assert len(t_c1) == 2, "Adjacent petals must overlap at inner circle"
    t_in = t_c1[0]
    p_in = (t_in * ux, t_in * uy)
    ang_in_c1 = math.atan2(p_in[1], p_in[0] - d1)

    denom = ux * nx + uy * ny
    t_line = (r1 + d1 * nx) / denom
    p_line = (t_line * ux, t_line * uy)

    t1_pt = (d1 + r1 * nx, r1 * ny)
    t2_pt = (d2 + r2 * nx, r2 * ny)
    seg_dx, seg_dy = t2_pt[0] - t1_pt[0], t2_pt[1] - t1_pt[1]
    seg_len2 = seg_dx * seg_dx + seg_dy * seg_dy
    s_line = ((p_line[0] - t1_pt[0]) * seg_dx + (p_line[1] - t1_pt[1]) * seg_dy) / seg_len2

    tf1 = lambda pt: rot(pt, ang1_deg)

    def tf_mirror(pt):
        x, y = pt
        dot = x * ux + y * uy
        mx = 2.0 * dot * ux - x
        my = 2.0 * dot * uy - y
        return rot((mx, my), ang1_deg)

    p = P().M(*tf1(p_in))

    if 0.0 <= s_line <= 1.0:
        append_arc_cubic(p, d1, 0.0, r1, ang_in_c1, alpha, tf1)
        p.L(*tf1(p_line))
        p.L(*tf_mirror(t1_pt))
        append_arc_cubic(p, d1, 0.0, r1, alpha, ang_in_c1, tf_mirror)
        t_out = t_line
    else:
        t_c2 = ray_circle(d2, r2)
        if len(t_c2) == 2 and s_line > 1.0:
            t_out = t_c2[1]
            p_out = (t_out * ux, t_out * uy)
            ang_out_c2 = math.atan2(p_out[1], p_out[0] - d2)
            append_arc_cubic(p, d1, 0.0, r1, ang_in_c1, alpha, tf1)
            p.L(*tf1(t2_pt))
            append_arc_cubic(p, d2, 0.0, r2, alpha, ang_out_c2, tf1)
            append_arc_cubic(p, d2, 0.0, r2, ang_out_c2, alpha, tf_mirror)
            p.L(*tf_mirror(t1_pt))
            append_arc_cubic(p, d1, 0.0, r1, alpha, ang_in_c1, tf_mirror)
        else:
            t_out = t_c1[1]
            p_out = (t_out * ux, t_out * uy)
            ang_out_c1 = math.atan2(p_out[1], p_out[0] - d1)
            append_arc_cubic(p, d1, 0.0, r1, ang_in_c1, ang_out_c1, tf1)
            append_arc_cubic(p, d1, 0.0, r1, ang_out_c1, ang_in_c1, tf_mirror)

    p.Z()
    return p, (t_in, t_out), ang_mid


# ---------------------------------------------------------------- paint specs
def solid(color, alpha=1.0):
    return {"kind": "solid", "color": color, "alpha": alpha}


def lin(x1, y1, x2, y2, stops):
    return {"kind": "linear", "p": (x1, y1, x2, y2), "stops": stops}


def rad(cx, cy, r, stops):
    return {"kind": "radial", "p": (cx, cy, r), "stops": stops}


# ---------------------------------------------------------------- design geometry & palettes
# Lush 8-petal bloom proportions:
#   Inner breathing aperture radius = D1 - R1 = 9.7 - 5.75 = 3.95dp (diameter 7.9dp)
#   Outer petal crown radius       = D2 + R2 = 20.5 + 7.05 = 27.55dp (diameter 55.1dp = 76.5% of 72dp)
#   Distance to 45° non-adjacent line at D1 = 9.7 * 0.7071 = 6.86 > 5.75 -> zero 3-way collision!
D1, R1 = 9.7, 5.75
D2, R2 = 20.5, 7.05
PETAL_ANGLES = [-90.0 + i * 45.0 for i in range(8)]

# Light Mode: Perceptually balanced, jewel-clear crystal spectrum on porcelain glass
# Pairs: (outer_crown_color, inner_core_color)
LIGHT_PETALS = [
    ("#FF8618", "#FFB942"),  # 12:00 Sunburst Tangerine
    ("#FFCC12", "#FFEB66"),  # 01:30 Warm Golden Honey
    ("#30C858", "#6EEB8B"),  # 03:00 Fresh Spring Emerald
    ("#0EC2B4", "#56ECE0"),  # 04:30 Crystal Aqua Teal
    ("#297CFF", "#6DB2FF"),  # 06:00 Luminous Sapphire Azure
    ("#744DFF", "#A78BFF"),  # 07:30 Velvety Iris Violet
    ("#C642F2", "#E882FF"),  # 09:00 Radiant Orchid Purple
    ("#FF3B5C", "#FF758F"),  # 10:30 Vivid Ruby Coral
]

# Dark Mode: Luminous neon-crystal stained glass on obsidian midnight slate
DARK_PETALS = [
    ("#FF8E29", "#FFC661"),  # 12:00 Glowing Amber
    ("#FFD629", "#FFF17A"),  # 01:30 Sunlit Neon Gold
    ("#38E068", "#7BF59E"),  # 03:00 Luminous Emerald
    ("#16D9CA", "#69F5EA"),  # 04:30 Crystal Neon Aqua
    ("#3D91FF", "#85C0FF"),  # 06:00 Electric Azure
    ("#8B63FF", "#BC9EFF"),  # 07:30 Radiant Iris Violet
    ("#DA54FA", "#F499FF"),  # 09:00 Neon Orchid
    ("#FF4A6E", "#FF87A0"),  # 10:30 Glowing Ruby Rose
]


def build_background_light():
    full = P().M(0, 0).L(108, 0).L(108, 108).L(0, 108).Z()
    return [
        # Silky porcelain pearlescent white tile (never flat stark #FFF)
        {"path": full, "fill": lin(16, 12, 92, 98, [
            (0.0, "#FFFFFF", 1.0),
            (0.55, "#F8FAFD", 1.0),
            (1.0, "#EAEFF7", 1.0),
        ])},
        # Pure studio light lift from top-left
        {"path": full, "fill": rad(34, 28, 56, [
            (0.0, "#FFFFFF", 0.92),
            (0.6, "#FFFFFF", 0.30),
            (1.0, "#FFFFFF", 0.0),
        ])},
        # Clean bright cradle directly behind the flower
        {"path": full, "fill": rad(54, 54, 40, [
            (0.0, "#FFFFFF", 0.78),
            (0.75, "#F5F8FD", 0.18),
            (1.0, "#EAEFF7", 0.0),
        ])},
    ]


def build_background_dark():
    full = P().M(0, 0).L(108, 0).L(108, 108).L(0, 108).Z()
    return [
        # Deep obsidian sapphire-slate glass (clearly distinguished even on black OLED wallpapers)
        {"path": full, "fill": lin(14, 10, 94, 98, [
            (0.0, "#232939", 1.0),
            (0.48, "#151923", 1.0),
            (1.0, "#0C0F16", 1.0),
        ])},
        # Soft top-left obsidian glass sheen
        {"path": full, "fill": rad(28, 22, 60, [
            (0.0, "#5B70A3", 0.24),
            (0.5, "#2C3754", 0.09),
            (1.0, "#151923", 0.0),
        ])},
        # Subtle central dark-indigo ambient depth behind bloom
        {"path": full, "fill": rad(54, 54, 42, [
            (0.0, "#2D3650", 0.36),
            (0.65, "#191E2D", 0.14),
            (1.0, "#0E1118", 0.0),
        ])},
    ]


def build_foreground_light():
    nodes = []

    # 1. Soft airy floating shadow under the bloom (strictly inside 33dp safe zone)
    # Max radius = 27.55 + 1.2 + 1.2 = 29.95dp < 33dp
    for grow, dy, a in ((1.2, 1.2, 0.022), (0.6, 0.9, 0.028), (0.1, 0.6, 0.032)):
        for ang in PETAL_ANGLES:
            nodes.append({
                "path": petal_path(ang, D1, R1, D2, R2, grow=grow, dy=dy),
                "fill": solid("#1D2840", a),
            })

    # 2. Luminous pure-white crystal diffuser under the petals so shadow never tints colors
    for ang in PETAL_ANGLES:
        nodes.append({
            "path": petal_path(ang, D1, R1, D2, R2),
            "fill": solid("#FFFFFF", 0.72),
        })

    # 3. 8 silky crystal gradient petals (full-bleed, gentle top-to-core luminosity)
    for i, ang in enumerate(PETAL_ANGLES):
        c_out, c_in = LIGHT_PETALS[i]
        c_hi = mix_hex(c_out, "#FFFFFF", 0.14)
        p_out = rot((D2 + R2, 0.0), ang)
        p_in = rot((D1 - R1, 0.0), ang)
        nodes.append({
            "path": petal_path(ang, D1, R1, D2, R2),
            "fill": lin(p_out[0], p_out[1], p_in[0], p_in[1], [
                (0.0, c_hi, 0.95),
                (0.22, c_out, 0.94),
                (0.65, mix_hex(c_out, c_in, 0.52), 0.92),
                (1.0, c_in, 0.89),
            ]),
        })

    # 4. 8 exact analytical optical-multiply intersection lenses (100% symmetric, zero seam bleed!)
    for i in range(8):
        j = (i + 1) % 8
        a1 = PETAL_ANGLES[i]
        a2 = PETAL_ANGLES[i] + 45.0
        lens, (t_in, t_out), ang_mid = petal_lens_path(a1, a2, D1, R1, D2, R2)

        c1_out, c1_in = LIGHT_PETALS[i]
        c2_out, c2_in = LIGHT_PETALS[j]
        l_out = optical_multiply(c1_out, c2_out, lift=0.07, sat_boost=1.22)
        l_mid = optical_multiply(mix_hex(c1_out, c1_in, 0.45), mix_hex(c2_out, c2_in, 0.45), lift=0.11, sat_boost=1.18)
        l_in = optical_multiply(c1_in, c2_in, lift=0.15, sat_boost=1.15)

        q_out = rot((t_out, 0.0), ang_mid)
        q_in = rot((t_in, 0.0), ang_mid)
        nodes.append({
            "path": lens,
            "fill": lin(q_out[0], q_out[1], q_in[0], q_in[1], [
                (0.0, l_out, 1.0),
                (0.5, l_mid, 1.0),
                (1.0, l_in, 1.0),
            ]),
        })

    return nodes


def build_foreground_dark():
    nodes = []

    # 1. Soft multi-hue ambient neon aura radiating onto the obsidian glass (strictly inside 33dp!)
    # Center at D2 - 2.2 = 18.3, radius 12.8 -> max radius = 31.1dp < 33dp
    for i, ang in enumerate(PETAL_ANGLES):
        c_out, _ = DARK_PETALS[i]
        gx, gy = rot((D2 - 2.2, 0.0), ang)
        nodes.append({
            "path": circle_path(gx, gy, 12.8),
            "fill": rad(gx, gy, 12.8, [
                (0.0, c_out, 0.30),
                (0.52, c_out, 0.12),
                (1.0, c_out, 0.0),
            ]),
        })

    # 2. Deep glass base behind petals for crisp obsidian contrast
    for ang in PETAL_ANGLES:
        nodes.append({
            "path": petal_path(ang, D1, R1, D2, R2),
            "fill": solid("#0B0E16", 0.52),
        })

    # 3. 8 luminous translucent neon-stained glass petals (seamless edge-to-edge radiance)
    for i, ang in enumerate(PETAL_ANGLES):
        c_out, c_in = DARK_PETALS[i]
        c_hi = mix_hex(c_out, "#FFFFFF", 0.14)
        p_out = rot((D2 + R2, 0.0), ang)
        p_in = rot((D1 - R1, 0.0), ang)
        nodes.append({
            "path": petal_path(ang, D1, R1, D2, R2),
            "fill": lin(p_out[0], p_out[1], p_in[0], p_in[1], [
                (0.0, c_hi, 0.96),
                (0.22, c_out, 0.95),
                (0.62, mix_hex(c_out, c_in, 0.50), 0.93),
                (1.0, c_in, 0.90),
            ]),
        })

    # 4. 8 exact analytical backlit prism intersection lenses (100% symmetric glowing crystal!)
    for i in range(8):
        j = (i + 1) % 8
        a1 = PETAL_ANGLES[i]
        a2 = PETAL_ANGLES[i] + 45.0
        lens, (t_in, t_out), ang_mid = petal_lens_path(a1, a2, D1, R1, D2, R2)

        c1_out, c1_in = DARK_PETALS[i]
        c2_out, c2_in = DARK_PETALS[j]
        l_out = optical_screen_jewel(c1_out, c2_out, glow=0.34)
        l_mid = optical_screen_jewel(mix_hex(c1_out, c1_in, 0.48), mix_hex(c2_out, c2_in, 0.48), glow=0.44)
        l_in = optical_screen_jewel(c1_in, c2_in, glow=0.54)

        q_out = rot((t_out, 0.0), ang_mid)
        q_in = rot((t_in, 0.0), ang_mid)
        nodes.append({
            "path": lens,
            "fill": lin(q_out[0], q_out[1], q_in[0], q_in[1], [
                (0.0, l_out, 1.0),
                (0.5, l_mid, 1.0),
                (1.0, l_in, 1.0),
            ]),
        })

    return nodes


def build_monochrome():
    """Android 13+ Material You themed icon layer.

    8 plump, sculpted, cleanly separated petals matching the color bloom silhouette.
    Zero overlap so system Material You tinting stays crisp at 24px-512px.
    Max radius = 19.6 + 5.75 = 25.35dp (comfortably inside 30dp mono safe zone).
    """
    m_d1, m_r1 = 10.3, 3.45
    m_d2, m_r2 = 19.6, 5.75
    nodes = []
    for i, ang in enumerate(PETAL_ANGLES):
        alpha = 1.0 if i % 2 == 0 else 0.72
        nodes.append({
            "path": petal_path(ang, m_d1, m_r1, m_d2, m_r2),
            "fill": solid("#FFFFFF", alpha),
        })
    return nodes


# ---------------------------------------------------------------- SVG & VD emitters
def svg_doc(layers, viewbox="0 0 108 108", size=None):
    defs, body, idc = [], [], [0]

    def nid(prefix):
        idc[0] += 1
        return f"{prefix}{idc[0]}"

    def paint(spec):
        if spec["kind"] == "solid":
            return spec["color"], spec["alpha"]
        gid = nid("g")
        stops = "".join(
            f'<stop offset="{fmt(o)}" stop-color="{c}" stop-opacity="{fmt(a)}"/>'
            for o, c, a in spec["stops"]
        )
        if spec["kind"] == "linear":
            x1, y1, x2, y2 = spec["p"]
            defs.append(
                f'<linearGradient id="{gid}" gradientUnits="userSpaceOnUse" '
                f'x1="{fmt(x1)}" y1="{fmt(y1)}" x2="{fmt(x2)}" y2="{fmt(y2)}">{stops}</linearGradient>'
            )
        else:
            cx, cy, r = spec["p"]
            defs.append(
                f'<radialGradient id="{gid}" gradientUnits="userSpaceOnUse" '
                f'cx="{fmt(cx)}" cy="{fmt(cy)}" r="{fmt(r)}">{stops}</radialGradient>'
            )
        return f"url(#{gid})", 1.0

    def emit(n, out):
        if "clip" in n:
            cid = nid("c")
            defs.append(f'<clipPath id="{cid}"><path d="{n["clip"].d()}"/></clipPath>')
            sub = []
            for ch in n["children"]:
                emit(ch, sub)
            out.append(f'<g clip-path="url(#{cid})">' + "".join(sub) + "</g>")
            return
        attrs = f'd="{n["path"].d()}"'
        if "fill" in n:
            col, a = paint(n["fill"])
            attrs += f' fill="{col}"' + (f' fill-opacity="{fmt(a)}"' if a != 1.0 else "")
        else:
            attrs += ' fill="none"'
        if "stroke" in n:
            col, a = paint(n["stroke"])
            attrs += f' stroke="{col}" stroke-width="{fmt(n["sw"])}"' + (
                f' stroke-opacity="{fmt(a)}"' if a != 1.0 else ""
            )
        out.append(f"<path {attrs}/>")

    for layer in layers:
        for n in layer:
            emit(n, body)
    sz = f' width="{size}" height="{size}"' if size else ""
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{viewbox}"{sz}>'
        f'<defs>{"".join(defs)}</defs>' + "\n".join(body) + "</svg>"
    )


def vd_color(c, a):
    return "#%02X%s" % (max(0, min(255, round(a * 255))), c.lstrip("#").upper())


def vd_doc(nodes, comment):
    lines = []

    def paint_attr(name, spec, ind):
        if spec["kind"] == "solid":
            return None
        stops = "".join(
            f'\n{ind}      <item android:offset="{fmt(o)}" android:color="{vd_color(c, a)}"/>'
            for o, c, a in spec["stops"]
        )
        if spec["kind"] == "linear":
            x1, y1, x2, y2 = spec["p"]
            g = (
                f'android:type="linear" android:startX="{fmt(x1)}" android:startY="{fmt(y1)}" '
                f'android:endX="{fmt(x2)}" android:endY="{fmt(y2)}"'
            )
        else:
            cx, cy, r = spec["p"]
            g = (
                f'android:type="radial" android:centerX="{fmt(cx)}" android:centerY="{fmt(cy)}" '
                f'android:gradientRadius="{fmt(r)}"'
            )
        return (
            f'{ind}  <aapt:attr name="android:{name}">\n'
            f'{ind}    <gradient {g}>{stops}\n'
            f'{ind}    </gradient>\n'
            f'{ind}  </aapt:attr>'
        )

    def emit(n, ind):
        if "clip" in n:
            lines.append(f"{ind}<group>")
            lines.append(f'{ind}  <clip-path android:pathData="{n["clip"].d()}"/>')
            for ch in n["children"]:
                emit(ch, ind + "  ")
            lines.append(f"{ind}</group>")
            return
        attrs = [f'android:pathData="{n["path"].d()}"']
        kids = []
        if "fill" in n:
            f = n["fill"]
            if f["kind"] == "solid":
                attrs.append(f'android:fillColor="{vd_color(f["color"], f["alpha"])}"')
            else:
                kids.append(paint_attr("fillColor", f, ind))
        if "stroke" in n:
            s = n["stroke"]
            attrs.append(f'android:strokeWidth="{fmt(n["sw"])}"')
            if s["kind"] == "solid":
                attrs.append(f'android:strokeColor="{vd_color(s["color"], s["alpha"])}"')
            else:
                kids.append(paint_attr("strokeColor", s, ind))
        a = ("\n" + ind + "    ").join(attrs)
        if kids:
            lines.append(f"{ind}<path\n{ind}    {a}>\n" + "\n".join(kids) + f"\n{ind}</path>")
        else:
            lines.append(f"{ind}<path\n{ind}    {a}/>")

    for n in nodes:
        emit(n, "  ")
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        f"<!-- {comment} -->\n"
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    xmlns:aapt="http://schemas.android.com/aapt"\n'
        '    android:width="108dp"\n    android:height="108dp"\n'
        '    android:viewportWidth="108"\n    android:viewportHeight="108">\n'
        + "\n".join(lines)
        + "\n</vector>\n"
    )


# ---------------------------------------------------------------- built-in supersampled renderer
def _eval_paint(spec, xs, ys):
    out = np.empty(xs.shape + (4,), dtype=np.float32)
    if spec["kind"] == "solid":
        r, g, b = hex_to_rgb(spec["color"])
        out[..., 0] = r / 255.0
        out[..., 1] = g / 255.0
        out[..., 2] = b / 255.0
        out[..., 3] = float(spec["alpha"])
        return out

    if spec["kind"] == "linear":
        x1, y1, x2, y2 = spec["p"]
        dx, dy = x2 - x1, y2 - y1
        denom = dx * dx + dy * dy
        t = np.zeros_like(xs, dtype=np.float32) if denom < 1e-9 else ((xs - x1) * dx + (ys - y1) * dy) / denom
    else:
        cx, cy, r = spec["p"]
        t = np.hypot(xs - cx, ys - cy) / max(r, 1e-6)
    t = np.clip(t, 0.0, 1.0)

    stops = spec["stops"]
    offs = np.array([s[0] for s in stops], dtype=np.float32)
    cols = np.array([(*hex_to_rgb(s[1]), s[2] * 255.0) for s in stops], dtype=np.float32) / 255.0
    for ch in range(4):
        out[..., ch] = np.interp(t, offs, cols[:, ch])
    return out


def _composite(dst, src_rgba, cov):
    sa = src_rgba[..., 3] * cov
    inv_sa = 1.0 - sa
    da = dst[..., 3]
    out_a = sa + da * inv_sa
    safe_a = np.where(out_a > 1e-6, out_a, 1.0)
    for ch in range(3):
        dst[..., ch] = (src_rgba[..., ch] * sa + dst[..., ch] * da * inv_sa) / safe_a
    dst[..., 3] = out_a


def render_layers(layers, px, viewbox=(0.0, 0.0, 108.0, 108.0), ss=2):
    if resvg_py is not None:
        vb_str = " ".join(fmt(v) for v in viewbox)
        svg = svg_doc(layers, viewbox=vb_str)
        data = resvg_py.svg_to_bytes(svg_string=svg, width=px, height=px)
        return Image.open(io.BytesIO(bytes(data))).convert("RGBA")

    vx, vy, vw, vh = viewbox
    W = px * ss
    H = px * ss
    sx = W / vw
    sy = H / vh

    canvas = np.zeros((H, W, 4), dtype=np.float32)

    def draw_node(n):
        if "clip" in n:
            for ch in n["children"]:
                draw_node(ch)
            return

        rings = n["path"].rings(n=32)
        if not rings:
            return

        if "fill" in n:
            mask_img = Image.new("L", (W, H), 0)
            draw = ImageDraw.Draw(mask_img)
            x0, y0, x1, y1 = W, H, 0, 0
            for ring in rings:
                pts = [((x - vx) * sx, (y - vy) * sy) for x, y in ring]
                if len(pts) >= 3:
                    draw.polygon(pts, fill=255)
                    xs_p = [q[0] for q in pts]
                    ys_p = [q[1] for q in pts]
                    x0 = min(x0, int(math.floor(min(xs_p))) - 1)
                    y0 = min(y0, int(math.floor(min(ys_p))) - 1)
                    x1 = max(x1, int(math.ceil(max(xs_p))) + 1)
                    y1 = max(y1, int(math.ceil(max(ys_p))) + 1)
            x0, y0 = max(0, x0), max(0, y0)
            x1, y1 = min(W, x1), min(H, y1)
            if x1 > x0 and y1 > y0:
                cov = np.asarray(mask_img.crop((x0, y0, x1, y1)), dtype=np.float32) / 255.0
                gx = vx + (np.arange(x0, x1, dtype=np.float32) + 0.5) / sx
                gy = vy + (np.arange(y0, y1, dtype=np.float32) + 0.5) / sy
                xx, yy = np.meshgrid(gx, gy)
                src = _eval_paint(n["fill"], xx, yy)
                _composite(canvas[y0:y1, x0:x1], src, cov)

        if "stroke" in n:
            sw_px = max(1, int(round(n["sw"] * sx)))
            mask_img = Image.new("L", (W, H), 0)
            draw = ImageDraw.Draw(mask_img)
            x0, y0, x1, y1 = W, H, 0, 0
            for ring in rings:
                pts = [((x - vx) * sx, (y - vy) * sy) for x, y in ring]
                if len(pts) >= 2:
                    pts_closed = pts + [pts[0]]
                    draw.line(pts_closed, fill=255, width=sw_px, joint="curve")
                    xs_p = [q[0] for q in pts]
                    ys_p = [q[1] for q in pts]
                    pad = sw_px + 2
                    x0 = min(x0, int(math.floor(min(xs_p))) - pad)
                    y0 = min(y0, int(math.floor(min(ys_p))) - pad)
                    x1 = max(x1, int(math.ceil(max(xs_p))) + pad)
                    y1 = max(y1, int(math.ceil(max(ys_p))) + pad)
            x0, y0 = max(0, x0), max(0, y0)
            x1, y1 = min(W, x1), min(H, y1)
            if x1 > x0 and y1 > y0:
                cov = np.asarray(mask_img.crop((x0, y0, x1, y1)), dtype=np.float32) / 255.0
                gx = vx + (np.arange(x0, x1, dtype=np.float32) + 0.5) / sx
                gy = vy + (np.arange(y0, y1, dtype=np.float32) + 0.5) / sy
                xx, yy = np.meshgrid(gx, gy)
                src = _eval_paint(n["stroke"], xx, yy)
                _composite(canvas[y0:y1, x0:x1], src, cov)

    for layer in layers:
        for n in layer:
            draw_node(n)

    img = Image.fromarray(np.clip(canvas * 255.0 + 0.5, 0, 255).astype(np.uint8), "RGBA")
    if ss > 1:
        img = img.resize((px, px), Image.LANCZOS)
    return img


def mask_shape(img, kind):
    n = img.size[0]
    ss = 4
    N = n * ss
    m = Image.new("L", (N, N), 0)
    d = ImageDraw.Draw(m)
    if kind == "circle":
        d.ellipse([0, 0, N - 1, N - 1], fill=255)
    elif kind == "squircle":
        pts, e = [], 4.8
        for i in range(720):
            t = 2.0 * math.pi * i / 720.0
            c, s = math.cos(t), math.sin(t)
            x = math.copysign(abs(c) ** (2.0 / e), c)
            y = math.copysign(abs(s) ** (2.0 / e), s)
            pts.append(((x + 1.0) / 2.0 * (N - 1), (y + 1.0) / 2.0 * (N - 1)))
        d.polygon(pts, fill=255)
    elif kind == "rounded":
        r = int(N * 0.225)
        d.rounded_rectangle([0, 0, N - 1, N - 1], radius=r, fill=255)
    m = m.resize((n, n), Image.LANCZOS)
    out = Image.new("RGBA", img.size, (0, 0, 0, 0))
    out.paste(img, (0, 0), m)
    return out


def max_radius(nodes, cx=CX, cy=CY):
    r_max = 0.0
    for n in nodes:
        if "clip" in n:
            rings = n["clip"].rings(n=36)
            pad = 0.0
        else:
            rings = n["path"].rings(n=36)
            pad = n.get("sw", 0.0) / 2.0
        for ring in rings:
            for x, y in ring:
                r_max = max(r_max, math.hypot(x - cx, y - cy) + pad)
    return r_max


def main():
    bg_light = build_background_light()
    fg_light = build_foreground_light()
    bg_dark = build_background_dark()
    fg_dark = build_foreground_dark()
    mono = build_monochrome()

    r_fg_l = max_radius(fg_light)
    r_fg_d = max_radius(fg_dark)
    r_mono = max_radius(mono)
    print(
        f"max radius -> light fg: {r_fg_l:.2f}dp (<=33), "
        f"dark fg: {r_fg_d:.2f}dp (<=33), mono: {r_mono:.2f}dp (<=30)"
    )
    assert r_fg_l <= 33.0, f"Light foreground exceeds safe zone: {r_fg_l:.2f}"
    assert r_fg_d <= 33.0, f"Dark foreground exceeds safe zone: {r_fg_d:.2f}"
    assert r_mono <= 30.0, f"Monochrome exceeds safe zone: {r_mono:.2f}"

    gen = "generated by tools/icon/build_icon.py, do not edit by hand"
    light_vds = {
        "ic_launcher_background.xml": vd_doc(
            bg_light, f"A相册 Luminous Prism Bloom: adaptive icon background (light porcelain); {gen}"
        ),
        "ic_launcher_foreground.xml": vd_doc(
            fg_light, f"A相册 Luminous Prism Bloom: adaptive icon foreground (light crystal petals inside 66dp safe zone); {gen}"
        ),
        "ic_launcher_monochrome.xml": vd_doc(
            mono, f"A相册 Luminous Prism Bloom: themed-icon monochrome layer (alpha only; system tints it); {gen}"
        ),
    }
    dark_vds = {
        "ic_launcher_background.xml": vd_doc(
            bg_dark, f"A相册 Luminous Prism Bloom: adaptive icon background (dark obsidian glass); {gen}"
        ),
        "ic_launcher_foreground.xml": vd_doc(
            fg_dark, f"A相册 Luminous Prism Bloom: adaptive icon foreground (dark neon-crystal petals inside 66dp safe zone); {gen}"
        ),
    }

    os.makedirs(RES_DRAWABLE, exist_ok=True)
    os.makedirs(RES_DRAWABLE_NIGHT, exist_ok=True)
    for name, text in light_vds.items():
        with open(os.path.join(RES_DRAWABLE, name), "w", encoding="utf-8", newline="\n") as f:
            f.write(text)
        with open(os.path.join(OUT, name), "w", encoding="utf-8", newline="\n") as f:
            f.write(text)
    for name, text in dark_vds.items():
        with open(os.path.join(RES_DRAWABLE_NIGHT, name), "w", encoding="utf-8", newline="\n") as f:
            f.write(text)
        with open(os.path.join(OUT, name.replace(".xml", "_night.xml")), "w", encoding="utf-8", newline="\n") as f:
            f.write(text)

    for fname, layers in (
        ("icon.svg", [bg_light, fg_light]),
        ("icon_light.svg", [bg_light, fg_light]),
        ("icon_dark.svg", [bg_dark, fg_dark]),
        ("icon_monochrome.svg", [mono]),
    ):
        with open(os.path.join(OUT, fname), "w", encoding="utf-8", newline="\n") as f:
            f.write(svg_doc(layers))

    vb_vis = (18.0, 18.0, 72.0, 72.0)
    sq_light = render_layers([bg_light, fg_light], 512, viewbox=vb_vis, ss=2)
    sq_dark = render_layers([bg_dark, fg_dark], 512, viewbox=vb_vis, ss=2)

    sq_light.save(os.path.join(OUT, "preview_square_512.png"))
    sq_light.save(os.path.join(OUT, "preview_light_square_512.png"))
    mask_shape(sq_light, "circle").save(os.path.join(OUT, "preview_circle_512.png"))
    mask_shape(sq_light, "circle").save(os.path.join(OUT, "preview_light_circle_512.png"))
    mask_shape(sq_light, "squircle").save(os.path.join(OUT, "preview_squircle_512.png"))
    mask_shape(sq_light, "squircle").save(os.path.join(OUT, "preview_light_squircle_512.png"))

    sq_dark.save(os.path.join(OUT, "preview_dark_square_512.png"))
    mask_shape(sq_dark, "circle").save(os.path.join(OUT, "preview_dark_circle_512.png"))
    mask_shape(sq_dark, "squircle").save(os.path.join(OUT, "preview_dark_squircle_512.png"))

    small_l = mask_shape(render_layers([bg_light, fg_light], 192, viewbox=vb_vis, ss=2), "circle").resize((48, 48), Image.LANCZOS)
    small_l.save(os.path.join(OUT, "preview_48.png"))

    for tag, layers, box_col in (
        ("light", [bg_light, fg_light], (40, 50, 70, 150)),
        ("dark", [bg_dark, fg_dark], (255, 255, 255, 130)),
    ):
        canvas = render_layers(layers, 512, viewbox=(0.0, 0.0, 108.0, 108.0), ss=2)
        d = ImageDraw.Draw(canvas)
        s = 512.0 / 108.0
        d.ellipse([(54 - 33) * s, (54 - 33) * s, (54 + 33) * s, (54 + 33) * s], outline=(245, 70, 70, 210), width=2)
        d.rectangle([18 * s, 18 * s, 90 * s, 90 * s], outline=box_col, width=2)
        canvas.save(os.path.join(OUT, f"preview_canvas_safezone_{tag}_512.png"))
        if tag == "light":
            canvas.save(os.path.join(OUT, "preview_canvas_safezone_512.png"))

    m_raw = render_layers([mono], 512, viewbox=vb_vis, ss=2)
    alpha = m_raw.split()[3]

    tile_md = Image.new("RGBA", (512, 512), (28, 34, 48, 255))
    tile_md.paste(Image.new("RGBA", (512, 512), (206, 224, 255, 255)), (0, 0), alpha)
    mono_dark = mask_shape(tile_md, "circle")
    mono_dark.save(os.path.join(OUT, "preview_monochrome_512.png"))
    mono_dark.save(os.path.join(OUT, "preview_monochrome_dark_512.png"))

    tile_ml = Image.new("RGBA", (512, 512), (222, 232, 250, 255))
    tile_ml.paste(Image.new("RGBA", (512, 512), (38, 66, 122, 255)), (0, 0), alpha)
    mono_light = mask_shape(tile_ml, "circle")
    mono_light.save(os.path.join(OUT, "preview_monochrome_light_512.png"))

    # Contact sheet: Row 1 Light (Squircle / Circle / Rounded), Row 2 Dark (Squircle / Circle / Rounded),
    # Row 3 Monochrome Light, Monochrome Dark, Home-screen sizes (96/64/48/36/24px Light & Dark)
    pad = 28
    cell = 420
    W_sheet = cell * 3 + pad * 4
    H_sheet = cell * 3 + pad * 4
    sheet = Image.new("RGBA", (W_sheet, H_sheet), (242, 244, 248, 255))
    draw = ImageDraw.Draw(sheet)

    row1_y = pad
    draw.rounded_rectangle([pad - 10, row1_y - 10, W_sheet - pad + 10, row1_y + cell + 10], radius=24, fill=(230, 234, 242, 255))
    for idx, kind in enumerate(("squircle", "circle", "rounded")):
        im = mask_shape(sq_light, kind).resize((340, 340), Image.LANCZOS)
        x = pad + idx * (cell + pad) + (cell - 340) // 2
        y = row1_y + (cell - 340) // 2
        sheet.alpha_composite(im, (x, y))

    row2_y = pad * 2 + cell
    draw.rounded_rectangle([pad - 10, row2_y - 10, W_sheet - pad + 10, row2_y + cell + 10], radius=24, fill=(14, 16, 22, 255))
    for idx, kind in enumerate(("squircle", "circle", "rounded")):
        im = mask_shape(sq_dark, kind).resize((340, 340), Image.LANCZOS)
        x = pad + idx * (cell + pad) + (cell - 340) // 2
        y = row2_y + (cell - 340) // 2
        sheet.alpha_composite(im, (x, y))

    row3_y = pad * 3 + cell * 2
    draw.rounded_rectangle([pad - 10, row3_y - 10, pad + cell + 10, row3_y + cell + 10], radius=24, fill=(234, 237, 244, 255))
    sheet.alpha_composite(mono_light.resize((320, 320), Image.LANCZOS), (pad + (cell - 320) // 2, row3_y + (cell - 320) // 2))

    c2_x = pad * 2 + cell
    draw.rounded_rectangle([c2_x - 10, row3_y - 10, c2_x + cell + 10, row3_y + cell + 10], radius=24, fill=(16, 19, 26, 255))
    sheet.alpha_composite(mono_dark.resize((320, 320), Image.LANCZOS), (c2_x + (cell - 320) // 2, row3_y + (cell - 320) // 2))

    c3_x = pad * 3 + cell * 2
    draw.rounded_rectangle([c3_x - 10, row3_y - 10, c3_x + cell + 10, row3_y + cell // 2 - 6], radius=20, fill=(234, 238, 245, 255))
    draw.rounded_rectangle([c3_x - 10, row3_y + cell // 2 + 6, c3_x + cell + 10, row3_y + cell + 10], radius=20, fill=(16, 18, 24, 255))
    sizes = (96, 64, 48, 36, 24)
    sx_pos = c3_x + 18
    for sz in sizes:
        im_l = mask_shape(sq_light, "squircle").resize((sz, sz), Image.LANCZOS)
        im_d = mask_shape(sq_dark, "squircle").resize((sz, sz), Image.LANCZOS)
        sheet.alpha_composite(im_l, (sx_pos, row3_y + (cell // 2 - sz) // 2 - 4))
        sheet.alpha_composite(im_d, (sx_pos, row3_y + cell // 2 + (cell // 2 - sz) // 2 + 6))
        sx_pos += sz + 22

    sheet.save(os.path.join(OUT, "preview_sheet.png"))
    print("Generated all VectorDrawables, SVGs and preview PNGs successfully.")


if __name__ == "__main__":
    main()
