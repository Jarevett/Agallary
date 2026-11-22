"""Generate the glass-stack adaptive icon: VectorDrawables, SVG and preview PNGs.

All geometry lives here once; SVG and VectorDrawable are emitted from the same
node list, so they match exactly. Needs resvg-py, Pillow and shapely:
  python tools/icon/build_icon.py
Writes the VectorDrawables, SVGs and previews next to this file and also copies the
three VectorDrawables into app/src/main/res/drawable/ (never hand-edit those).
"""
import io
import math
import os

from PIL import Image, ImageDraw
import resvg_py
from shapely.geometry import Polygon, Point
from shapely.ops import unary_union
from shapely import affinity

OUT = os.path.dirname(os.path.abspath(__file__))
RES_DRAWABLE = os.path.normpath(os.path.join(OUT, "..", "..", "app", "src", "main", "res", "drawable"))
K = 0.5523  # cubic quarter-circle constant

# ---------------------------------------------------------------- palette
INK0 = "#0B0D0F"
INK1 = "#0F1113"
INK2 = "#142420"
TEAL = "#7BD8B4"
TEAL_D = "#2F9C7E"
TEAL_DD = "#1B5E4D"
MINT = "#C8F6E3"
WHITE = "#FFFFFF"


# ---------------------------------------------------------------- path builder
class P:
    """Records path commands (absolute) and can sample them to a polyline."""

    def __init__(self):
        self.cmds = []

    def M(self, x, y):
        self.cmds.append(("M", [(x, y)])); return self

    def L(self, x, y):
        self.cmds.append(("L", [(x, y)])); return self

    def Q(self, x1, y1, x, y):
        self.cmds.append(("Q", [(x1, y1), (x, y)])); return self

    def C(self, x1, y1, x2, y2, x, y):
        self.cmds.append(("C", [(x1, y1), (x2, y2), (x, y)])); return self

    def Z(self):
        self.cmds.append(("Z", [])); return self

    def extend(self, other):
        self.cmds += other.cmds; return self

    def d(self):
        out = []
        for c, pts in self.cmds:
            if c == "Z":
                out.append("Z")
            else:
                out.append(c + " ".join(f"{fmt(x)},{fmt(y)}" for x, y in pts))
        return " ".join(out)

    def rings(self, n=12):
        rings, cur, last = [], [], (0, 0)
        for c, pts in self.cmds:
            if c == "M":
                if cur: rings.append(cur)
                cur = [pts[0]]; last = pts[0]
            elif c == "L":
                cur.append(pts[0]); last = pts[0]
            elif c == "Q":
                (x1, y1), (x, y) = pts
                for i in range(1, n + 1):
                    t = i / n
                    cur.append(((1-t)**2*last[0] + 2*(1-t)*t*x1 + t*t*x,
                                (1-t)**2*last[1] + 2*(1-t)*t*y1 + t*t*y))
                last = (x, y)
            elif c == "C":
                (x1, y1), (x2, y2), (x, y) = pts
                for i in range(1, n + 1):
                    t = i / n; u = 1 - t
                    cur.append((u**3*last[0] + 3*u*u*t*x1 + 3*u*t*t*x2 + t**3*x,
                                u**3*last[1] + 3*u*u*t*y1 + 3*u*t*t*y2 + t**3*y))
                last = (x, y)
            elif c == "Z":
                if cur: rings.append(cur)
                cur = []
        if cur: rings.append(cur)
        return rings

    def poly(self):
        return unary_union([Polygon(r).buffer(0) for r in self.rings() if len(r) > 2])


def fmt(v):
    s = f"{v:.2f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def xf(pt, cx, cy, ang):
    a = math.radians(ang)
    x, y = pt
    return (cx + x*math.cos(a) - y*math.sin(a), cy + x*math.sin(a) + y*math.cos(a))


def rrect(cx, cy, w, h, r, ang=0.0):
    """Rounded rect centred at cx,cy rotated by ang degrees, as cubic path."""
    hw, hh = w/2, h/2
    T = lambda x, y: xf((x, y), cx, cy, ang)
    p = P()
    p.M(*T(-hw + r, -hh))
    p.L(*T(hw - r, -hh))
    p.C(*T(hw - r + K*r, -hh), *T(hw, -hh + r - K*r), *T(hw, -hh + r))
    p.L(*T(hw, hh - r))
    p.C(*T(hw, hh - r + K*r), *T(hw - r + K*r, hh), *T(hw - r, hh))
    p.L(*T(-hw + r, hh))
    p.C(*T(-hw + r - K*r, hh), *T(-hw, hh - r + K*r), *T(-hw, hh - r))
    p.L(*T(-hw, -hh + r))
    p.C(*T(-hw, -hh + r - K*r), *T(-hw + r - K*r, -hh), *T(-hw + r, -hh))
    return p.Z()


def circle(cx, cy, r):
    p = P().M(cx + r, cy)
    p.C(cx + r, cy + K*r, cx + K*r, cy + r, cx, cy + r)
    p.C(cx - K*r, cy + r, cx - r, cy + K*r, cx - r, cy)
    p.C(cx - r, cy - K*r, cx - K*r, cy - r, cx, cy - r)
    p.C(cx + K*r, cy - r, cx + r, cy - K*r, cx + r, cy)
    return p.Z()


def local(cx, cy, ang):
    """Path builder whose coordinates are in a card's local frame."""
    class LP(P):
        def _t(self, pts):
            return [xf(q, cx, cy, ang) for q in pts]

        def M(self, x, y): return P.M(self, *xf((x, y), cx, cy, ang))
        def L(self, x, y): return P.L(self, *xf((x, y), cx, cy, ang))
        def Q(self, x1, y1, x, y):
            a, b = self._t([(x1, y1), (x, y)]); return P.Q(self, *a, *b)
        def C(self, x1, y1, x2, y2, x, y):
            a, b, c = self._t([(x1, y1), (x2, y2), (x, y)]); return P.C(self, *a, *b, *c)
    return LP()


# ---------------------------------------------------------------- paint specs
def solid(color, alpha=1.0):
    return {"kind": "solid", "color": color, "alpha": alpha}


def lin(x1, y1, x2, y2, stops):
    return {"kind": "linear", "p": (x1, y1, x2, y2), "stops": stops}


def rad(cx, cy, r, stops):
    return {"kind": "radial", "p": (cx, cy, r), "stops": stops}


def rot_pt(cx, cy, ang, x, y):
    return xf((x, y), cx, cy, ang)


# ---------------------------------------------------------------- geometry
CW, CH, CR = 34.0, 40.0, 7.0           # card size / corner radius (dp)
BACK = dict(cx=43.0, cy=54.0, ang=-17.0)
MID = dict(cx=62.6, cy=49.4, ang=12.5)
FRONT = dict(cx=54.0, cy=58.5, ang=0.0)
FW, FH, FR = 36.0, 40.0, 7.5


def card_path(c, w=CW, h=CH, r=CR, grow=0.0, dx=0.0, dy=0.0):
    return rrect(c["cx"] + dx, c["cy"] + dy, w + 2*grow, h + 2*grow, r + grow, c["ang"])


def front_path(grow=0.0, dx=0.0, dy=0.0):
    return rrect(FRONT["cx"] + dx, FRONT["cy"] + dy, FW + 2*grow, FH + 2*grow, FR + grow, 0)


def motif():
    """Sun + hills in the front card's frame (card spans x+-18, y+-20)."""
    cx, cy = FRONT["cx"], FRONT["cy"]
    sun = circle(cx + 7.4, cy - 8.6, 4.4)
    far = (local(cx, cy, 0).M(-18, 6.5)
           .C(-12, 1.5, -7.5, -3.6, -3.2, -3.6)
           .C(1.2, -3.6, 3.8, 1.2, 7.0, 3.6)
           .C(10.4, 6.0, 14.5, 5.2, 18, 3.0)
           .L(18, 20).L(-18, 20).Z())
    near = (local(cx, cy, 0).M(-18, 13.4)
            .C(-10.5, 7.2, -3.0, 6.0, 4.0, 8.4)
            .C(9.5, 10.3, 14.0, 12.0, 18, 11.0)
            .L(18, 20).L(-18, 20).Z())
    return sun, far, near


def card_fill(c, c0, c1, a0, a1):
    x1, y1 = rot_pt(c["cx"], c["cy"], c["ang"], -CW/2, -CH/2)
    x2, y2 = rot_pt(c["cx"], c["cy"], c["ang"], CW/2, CH/2)
    return lin(x1, y1, x2, y2, [(0, c0, a0), (1, c1, a1)])


def build_background():
    nodes = []
    full = P().M(0, 0).L(108, 0).L(108, 108).L(0, 108).Z()
    nodes.append({"path": full, "fill": lin(18, 14, 92, 100, [(0, INK2, 1), (0.55, INK1, 1), (1, INK0, 1)])})
    nodes.append({"path": full, "fill": rad(36, 30, 52, [(0, TEAL, 0.30), (0.45, TEAL, 0.09), (1, TEAL, 0.0)])})
    nodes.append({"path": full, "fill": rad(84, 92, 40, [(0, "#3A7FD8", 0.07), (1, "#3A7FD8", 0.0)])})
    return nodes


# v2: the outermost (3.2/3.6dp) copy is gone, so the larger 0.91 scale still keeps
# every shadow inside the 33dp safe zone with margin.
def shadow(pathfn, layers=((2.2, 0.09), (1.2, 0.12), (0.5, 0.15)), dy=2.4, fade=None):
    """Stacked low-alpha copies standing in for a blur.

    fade=(y_top, y_bottom, k): vertical gradient so the copy is only k x as dark at
    the top as at the bottom; used on the front card so the strip it casts sideways
    onto the back-right card stays soft while the card is still grounded below.
    """
    out = []
    for g, a in layers:
        if fade:
            y0, y1, k = fade
            fill = lin(0, y0, 0, y1, [(0, "#000000", a * k), (1, "#000000", a)])
        else:
            fill = solid("#000000", a)
        out.append({"path": pathfn(g, dy), "fill": fill})
    return out


def build_foreground():
    nodes = []
    # --- back card (deep teal) ------------------------------------------------
    nodes += shadow(lambda g, dy: card_path(BACK, grow=g, dy=dy))
    nodes.append({"path": card_path(BACK), "fill": card_fill(BACK, "#3FB592", TEAL_DD, 0.95, 0.95)})
    nodes.append({"path": card_path(BACK, grow=-0.5), "stroke": card_fill(BACK, MINT, TEAL, 0.55, 0.05), "sw": 0.9})
    # --- mid card (mint) -------------------------------------------------------
    nodes += shadow(lambda g, dy: card_path(MID, grow=g, dy=dy))
    nodes.append({"path": card_path(MID), "fill": card_fill(MID, MINT, TEAL_D, 0.97, 0.97)})
    nodes.append({"path": card_path(MID, grow=-0.5), "stroke": card_fill(MID, WHITE, TEAL, 0.75, 0.05), "sw": 0.9})
    # --- front glass card --------------------------------------------------------
    fx, fy = FRONT["cx"], FRONT["cy"]
    # v2: softer: five fine steps instead of three coarse ones, faded at the top -> no hard dark strip next to the mint card
    nodes += shadow(lambda g, dy: front_path(grow=g, dy=dy), layers=((2.4, 0.04), (1.9, 0.05), (1.4, 0.06), (0.9, 0.07), (0.4, 0.08)),
                    dy=3.0, fade=(fy - 20, fy + 22, 0.30))
    clip = front_path()
    inner = []
    # frosted base: tinted ink that softens what is behind
    inner.append({"path": front_path(grow=1), "fill": lin(fx, fy - 20, fx, fy + 20, [(0, "#2C6A5A", 0.50), (1, "#10261F", 0.62)])})
    # refracted, diffused ghosts of the back cards (offset like light bending)
    for dx, dy, a in ((1.6, 1.2, 0.16), (2.6, 2.0, 0.12), (3.6, 2.8, 0.09)):
        inner.append({"path": card_path(BACK, dx=dx, dy=dy), "fill": solid(TEAL, a)})
        inner.append({"path": card_path(MID, dx=-dx * 0.6, dy=dy), "fill": solid(MINT, a)})
    # milky glass layer
    inner.append({"path": front_path(grow=1), "fill": lin(fx - 18, fy - 20, fx + 18, fy + 20,
                                                          [(0, WHITE, 0.40), (0.5, WHITE, 0.20), (1, WHITE, 0.10)])})
    # diagonal sheen band
    sheen = P().M(fx - 30, fy - 6).L(fx - 2, fy - 34).L(fx + 7, fy - 34).L(fx - 21, fy - 6 + 9).Z()
    # v2: sheen opacity 0.20 -> 0.15 (-25%)
    inner.append({"path": sheen, "fill": lin(fx - 18, fy - 20, fx, fy, [(0, WHITE, 0.15), (1, WHITE, 0.0)])})
    # photo motif
    sun, far, near = motif()
    inner.append({"path": circle(fx + 7.4, fy - 8.6, 7.6), "fill": rad(fx + 7.4, fy - 8.6, 7.6, [(0, "#FFF6D8", 0.45), (1, "#FFF6D8", 0.0)])})
    inner.append({"path": sun, "fill": lin(fx + 4, fy - 12, fx + 11, fy - 5, [(0, "#FFFBEA", 1), (1, "#FFE3A6", 1)])})
    # v2: more value contrast against the frosted base: back hill darker and more
    # saturated, front hill lighter (near-white mint)
    inner.append({"path": far, "fill": lin(fx, fy - 4, fx, fy + 20, [(0, "#2BA581", 0.94), (1, "#16705A", 0.90)])})
    inner.append({"path": near, "fill": lin(fx - 10, fy + 6, fx + 12, fy + 20, [(0, "#EFFFF8", 1.0), (1, "#AEEBD3", 0.97)])})
    nodes.append({"clip": clip, "children": inner})
    # glass rim: bright top-left, fading bottom-right
    nodes.append({"path": front_path(grow=-0.45), "stroke": lin(fx - 18, fy - 20, fx + 14, fy + 22,
                                                                 [(0, WHITE, 0.95), (0.45, WHITE, 0.35), (1, WHITE, 0.12)]), "sw": 0.9})
    return nodes


def scale_path(p, s, o):
    q = P()
    for c, pts in p.cmds:
        q.cmds.append((c, [(o[0] + s*(x - o[0]), o[1] + s*(y - o[1])) for x, y in pts]))
    return q


def scale_paint(sp, s, o):
    if sp["kind"] == "solid":
        return sp
    sp = dict(sp)
    if sp["kind"] == "linear":
        x1, y1, x2, y2 = sp["p"]
        sp["p"] = (o[0] + s*(x1-o[0]), o[1] + s*(y1-o[1]), o[0] + s*(x2-o[0]), o[1] + s*(y2-o[1]))
    else:
        cx, cy, r = sp["p"]
        sp["p"] = (o[0] + s*(cx-o[0]), o[1] + s*(cy-o[1]), r*s)
    return sp


def scale_nodes(nodes, s, o=(54, 54)):
    out = []
    for n in nodes:
        n = dict(n)
        if "clip" in n:
            n["clip"] = scale_path(n["clip"], s, o)
            n["children"] = scale_nodes(n["children"], s, o)
        else:
            n["path"] = scale_path(n["path"], s, o)
            for k in ("fill", "stroke"):
                if k in n: n[k] = scale_paint(n[k], s, o)
            if "sw" in n: n["sw"] = n["sw"]*s
        out.append(n)
    return out


FG_SCALE, FG_ORIGIN = 0.91, (54, 55.5)   # v2: 0.86 -> 0.91


# ---------------------------------------------------------------- monochrome
MONO_SCALE = 0.84   # v2: 0.80 -> 0.84, still <= 30dp from centre
def poly_to_path(g):
    p = P()
    geoms = getattr(g, "geoms", [g])
    for poly in geoms:
        if poly.is_empty: continue
        poly = poly.simplify(0.04)
        for ring in [poly.exterior] + list(poly.interiors):
            pts = list(ring.coords)[:-1]
            p.M(*pts[0])
            for q in pts[1:]: p.L(*q)
            p.Z()
    return p


def build_mono():
    """Two tones of one colour: back stack at 50% alpha, front card solid.

    The front card is a solid tile with the sun and the hill ridge cut out,
    and a gap (2dp) separates it from the cards behind, so the themed icon
    reads as a stack without overlapping alpha.
    """
    S, C0 = MONO_SCALE, (54, 55.5)    # themed icons sit a bit smaller than the colour icon
    front = front_path().poly()
    back = unary_union([card_path(BACK).poly(), card_path(MID).poly()])
    back = back.difference(front.buffer(2.0, join_style=1))
    sun, far, near = motif()
    hole_sun = sun.poly().buffer(0.9)
    # hills cut as the band between the far ridge and an offset ridge
    hills = unary_union([far.poly(), near.poly()]).intersection(front)
    ridge = hills.difference(hills.buffer(-2.2)).intersection(front.buffer(-2.4))
    top_band = hills.buffer(0.0)
    # front tile: solid minus sun ring gap and ridge line, so sun+hills read
    tile = front.difference(sun.poly().buffer(1.8)).union(sun.poly())
    tile = tile.difference(ridge)
    sc = lambda g: affinity.scale(g, S, S, origin=C0)
    nodes = [
        {"path": poly_to_path(sc(back)), "fill": solid(WHITE, 0.55)},
        {"path": poly_to_path(sc(tile)), "fill": solid(WHITE, 1.0)},
    ]
    return nodes


# ---------------------------------------------------------------- emitters
def svg_color(c):
    return c


def svg_doc(layers, viewbox="0 0 108 108", size=None):
    defs, body, idc = [], [], [0]

    def nid(prefix):
        idc[0] += 1; return f"{prefix}{idc[0]}"

    def paint(spec):
        if spec["kind"] == "solid":
            return spec["color"], spec["alpha"]
        gid = nid("g")
        stops = "".join(f'<stop offset="{o}" stop-color="{c}" stop-opacity="{fmt(a)}"/>' for o, c, a in spec["stops"])
        if spec["kind"] == "linear":
            x1, y1, x2, y2 = spec["p"]
            defs.append(f'<linearGradient id="{gid}" gradientUnits="userSpaceOnUse" x1="{fmt(x1)}" y1="{fmt(y1)}" x2="{fmt(x2)}" y2="{fmt(y2)}">{stops}</linearGradient>')
        else:
            cx, cy, r = spec["p"]
            defs.append(f'<radialGradient id="{gid}" gradientUnits="userSpaceOnUse" cx="{fmt(cx)}" cy="{fmt(cy)}" r="{fmt(r)}">{stops}</radialGradient>')
        return f"url(#{gid})", 1.0

    def emit(n, out):
        if "clip" in n:
            cid = nid("c")
            defs.append(f'<clipPath id="{cid}"><path d="{n["clip"].d()}"/></clipPath>')
            sub = []
            for ch in n["children"]: emit(ch, sub)
            out.append(f'<g clip-path="url(#{cid})">' + "".join(sub) + "</g>")
            return
        attrs = f'd="{n["path"].d()}"'
        if "fill" in n:
            col, a = paint(n["fill"])
            attrs += f' fill="{col}"' + (f' fill-opacity="{fmt(a)}"' if a != 1 else "")
        else:
            attrs += ' fill="none"'
        if "stroke" in n:
            col, a = paint(n["stroke"])
            attrs += f' stroke="{col}" stroke-width="{fmt(n["sw"])}"' + (f' stroke-opacity="{fmt(a)}"' if a != 1 else "")
        out.append(f"<path {attrs}/>")

    for layer in layers:
        for n in layer: emit(n, body)
    sz = f' width="{size}" height="{size}"' if size else ""
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{viewbox}"{sz}>'
            f'<defs>{"".join(defs)}</defs>' + "\n".join(body) + "</svg>")


def vd_color(c, a):
    return "#%02X%s" % (round(a * 255), c.lstrip("#").upper())


def vd_doc(nodes, comment):
    lines = []

    def paint_attr(name, spec, ind):
        if spec["kind"] == "solid":
            return None
        stops = "".join(f'\n{ind}      <item android:offset="{o}" android:color="{vd_color(c, a)}"/>' for o, c, a in spec["stops"])
        if spec["kind"] == "linear":
            x1, y1, x2, y2 = spec["p"]
            g = (f'android:type="linear" android:startX="{fmt(x1)}" android:startY="{fmt(y1)}" '
                 f'android:endX="{fmt(x2)}" android:endY="{fmt(y2)}"')
        else:
            cx, cy, r = spec["p"]
            g = f'android:type="radial" android:centerX="{fmt(cx)}" android:centerY="{fmt(cy)}" android:gradientRadius="{fmt(r)}"'
        return (f'{ind}  <aapt:attr name="android:{name}">\n{ind}    <gradient {g}>{stops}\n'
                f'{ind}    </gradient>\n{ind}  </aapt:attr>')

    def emit(n, ind):
        if "clip" in n:
            lines.append(f"{ind}<group>")
            lines.append(f'{ind}  <clip-path android:pathData="{n["clip"].d()}"/>')
            for ch in n["children"]: emit(ch, ind + "  ")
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

    for n in nodes: emit(n, "  ")
    return ('<?xml version="1.0" encoding="utf-8"?>\n'
            f"<!-- {comment} -->\n"
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    xmlns:aapt="http://schemas.android.com/aapt"\n'
            '    android:width="108dp"\n    android:height="108dp"\n'
            '    android:viewportWidth="108"\n    android:viewportHeight="108">\n'
            + "\n".join(lines) + "\n</vector>\n")


# ---------------------------------------------------------------- rendering
def render(svg, px):
    data = resvg_py.svg_to_bytes(svg_string=svg, width=px, height=px)
    return Image.open(io.BytesIO(bytes(data))).convert("RGBA")


def mask(img, kind):
    n = img.size[0]
    ss = 4
    m = Image.new("L", (n*ss, n*ss), 0)
    d = ImageDraw.Draw(m)
    N = n*ss
    if kind == "circle":
        d.ellipse([0, 0, N - 1, N - 1], fill=255)
    elif kind == "squircle":
        pts, e = [], 5.0
        for i in range(720):
            t = 2*math.pi*i/720
            c, s = math.cos(t), math.sin(t)
            x = math.copysign(abs(c) ** (2/e), c); y = math.copysign(abs(s) ** (2/e), s)
            pts.append(((x + 1)/2*(N - 1), (y + 1)/2*(N - 1)))
        d.polygon(pts, fill=255)
    m = m.resize((n, n), Image.LANCZOS)
    out = Image.new("RGBA", img.size, (0, 0, 0, 0))
    out.paste(img, (0, 0), m)
    return out


def on_wall(img, wall=(232, 236, 234, 255), pad=0):
    bg = Image.new("RGBA", (img.size[0] + 2*pad, img.size[1] + 2*pad), wall)
    bg.alpha_composite(img, (pad, pad))
    return bg


def max_radius(nodes, c=(54, 54)):
    r = 0.0
    for n in nodes:
        g = n["clip"].poly() if "clip" in n else n["path"].poly()
        if "sw" in n and "clip" not in n:
            g = g.buffer(n["sw"] / 2)
        for p in getattr(g, "geoms", [g]):
            r = max(r, max(Point(c).distance(Point(q)) for q in p.exterior.coords))
    return r


def main():
    bgn, mono = build_background(), build_mono()
    fgn = scale_nodes(build_foreground(), FG_SCALE, FG_ORIGIN)
    gen = "generated by tools/icon/build_icon.py, do not edit by hand"
    vds = {
        "ic_launcher_background.xml": vd_doc(bgn, f"A相册 glass-stack: adaptive icon background (deep ink + teal glow); {gen}"),
        "ic_launcher_foreground.xml": vd_doc(fgn, f"A相册 glass-stack: adaptive icon foreground (frosted photo cards); content inside 66dp safe zone; {gen}"),
        "ic_launcher_monochrome.xml": vd_doc(mono, f"A相册 glass-stack: themed-icon monochrome layer (alpha only; system tints it); {gen}"),
    }
    for d in (OUT, RES_DRAWABLE):
        if not os.path.isdir(d): continue
        for name, text in vds.items():
            with open(os.path.join(d, name), "w", encoding="utf-8", newline="\n") as f:
                f.write(text)

    full_svg = svg_doc([bgn, fgn])
    with open(os.path.join(OUT, "icon.svg"), "w", encoding="utf-8") as f:
        f.write(full_svg)
    with open(os.path.join(OUT, "icon_monochrome.svg"), "w", encoding="utf-8") as f:
        f.write(svg_doc([mono]))

    # visible area of an adaptive icon = central 72dp of the 108dp canvas
    vis_svg = svg_doc([bgn, fgn], viewbox="18 18 72 72")
    sq = render(vis_svg, 512)
    sq.save(os.path.join(OUT, "preview_square_512.png"))
    mask(sq, "circle").save(os.path.join(OUT, "preview_circle_512.png"))
    mask(sq, "squircle").save(os.path.join(OUT, "preview_squircle_512.png"))
    small = mask(render(vis_svg, 192), "circle").resize((48, 48), Image.LANCZOS)
    small.save(os.path.join(OUT, "preview_48.png"))

    # full canvas with safe-zone guide
    canvas = render(full_svg, 512)
    d = ImageDraw.Draw(canvas)
    s = 512/108
    d.ellipse([(54-33)*s, (54-33)*s, (54+33)*s, (54+33)*s], outline=(255, 80, 80, 200), width=2)
    d.rectangle([18*s, 18*s, 90*s, 90*s], outline=(255, 255, 255, 120), width=1)
    canvas.save(os.path.join(OUT, "preview_canvas_safezone_512.png"))

    # monochrome preview: tinted like a Material You themed icon
    mono_vis = svg_doc([mono], viewbox="18 18 72 72")
    m = render(mono_vis, 512)
    tint_fg, tint_bg = (190, 238, 218), (22, 52, 44)
    alpha = m.split()[3]
    tile = Image.new("RGBA", (512, 512), tint_bg + (255,))
    fgc = Image.new("RGBA", (512, 512), tint_fg + (255,))
    tile.paste(fgc, (0, 0), alpha)
    mono_c = mask(tile, "circle")
    mono_c.save(os.path.join(OUT, "preview_monochrome_512.png"))
    # light-theme variant
    tile2 = Image.new("RGBA", (512, 512), (214, 240, 229, 255))
    tile2.paste(Image.new("RGBA", (512, 512), (16, 82, 64, 255)), (0, 0), alpha)
    mono_l = mask(tile2, "circle")

    # contact sheet for review
    sheet = Image.new("RGBA", (512*3 + 80, 512*2 + 60 + 160), (236, 239, 238, 255))
    sheet.alpha_composite(sq, (20, 20))
    sheet.alpha_composite(mask(sq, "circle"), (552, 20))
    sheet.alpha_composite(mask(sq, "squircle"), (1084, 20))
    sheet.alpha_composite(mono_c, (20, 552))
    sheet.alpha_composite(mono_l, (552, 552))
    dark = Image.new("RGBA", (512, 512), (24, 26, 28, 255))
    dark.alpha_composite(mask(sq, "squircle").resize((256, 256), Image.LANCZOS), (128, 128))
    sheet.alpha_composite(dark, (1084, 552))
    # small sizes row (true 48 and 36 px, on light and dark)
    x = 20
    for size in (48, 36, 24):
        im = mask(render(vis_svg, size*4), "circle").resize((size, size), Image.LANCZOS)
        for wall in ((236, 239, 238, 255), (24, 26, 28, 255)):
            box = Image.new("RGBA", (120, 120), wall)
            box.alpha_composite(im, ((120 - size)//2, (120 - size)//2))
            sheet.alpha_composite(box, (x, 1104)); x += 130
    sheet.save(os.path.join(OUT, "preview_sheet.png"))

    # sanity: every painted element (cards, strokes, every shadow copy; clipped
    # groups by their clip) must stay inside the 33dp safe zone; mono inside 30dp
    r_fg, r_mono = max_radius(fgn), max_radius(mono)
    print(f"max foreground radius = {r_fg:.2f}dp (limit 33); monochrome = {r_mono:.2f}dp (limit 30)")
    assert r_fg <= 33 and r_mono <= 30


if __name__ == "__main__":
    main()
