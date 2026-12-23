#!/usr/bin/env python3
"""Draws CVDrive's icon: Coyotes Vision's coyote at the wheel.

    python3 -m venv /tmp/icon && /tmp/icon/bin/pip install shapely svgelements
    /tmp/icon/bin/python design/icon/icon.py            # writes the app's icons
    /tmp/icon/bin/python design/icon/icon.py --sheet D  # writes every variant to D as SVG

The coyote is not redrawn: its head, collar and jacket are cut out of the mascot
(cv_logo_yote.svg, the same file CVapp keeps), and the arms, the wheel and the
pickup are drawn here in its colours and line. The status bar's sign is the
coyote CVapp shows there (status_coyote.path), with a wheel instead of the waves.

HOME and WAITING pick the launcher's two icons (LauncherIcon.kt shows one at a time).
Everything becomes plain polygons, which is all an Android vector needs.
"""
import math
import os
import re
import sys

from shapely import make_valid
from shapely.affinity import affine_transform
from shapely.geometry import LineString, Point, Polygon, box
from shapely.ops import unary_union
from svgelements import SVG, Circle, Close, Ellipse, Line, Move, Path, Rect

HOME, WAITING = "pickup-teal", "pickup-sand"  # every trip is at the house; trips wait on the phone

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "..", "..", "app", "src", "main", "res")
INK, BROWN, SAND, ORANGE, TEAL, TEAL2, NIGHT = "#1b1a02", "#5e3300", "#e7b049", "#c5700d", "#216a7d", "#538996", "#0b313d"
CREAM, GLASS, RUBBER, STEEL = "#f5d08a", "#bfd3d2", "#3b4a4e", "#b9c8c9"
BUMPER = os.environ.get("BUMPER", "steel")
OW = 17  # the mascot's outline, in its own 1248 units


# ── The mascot ───────────────────────────────────────────────────────────────

def flat(sub, n=10):
    pts = []
    for s in sub:
        if isinstance(s, (Move, Line, Close)):
            if s.end is not None:
                pts.append((s.end.x, s.end.y))
        else:
            pts += [(s.point(i / n).x, s.point(i / n).y) for i in range(1, n + 1)]
    return pts


def area(path, n=10):
    """The path's filled area, holes out."""
    g = None
    for sub in path.as_subpaths():
        pts = flat(Path(sub), n)
        if len(pts) > 2:
            q = make_valid(Polygon(pts))
            g = q if g is None else g.symmetric_difference(q)
    return g


def mascot():
    svg = SVG.parse(os.path.join(HERE, "cv_logo_yote.svg"), width=1248, height=1248)
    return {e.id: (e.fill.hex[:7], area(abs(e))) for e in svg.elements()
            if isinstance(e, Path) and e.id and e.id.startswith("path")}


def outline(k, dx, dy, *pts):
    return Polygon([(dx + x * k, dy + y * k) for x, y in pts])


CIRCLE = ("path37", "path40", "path50", "path51")  # the orange circle behind the coyote
COLLAR = ("path32", "path47", "path17", "path11", "path14", "path10")
# Where to cut, followed by eye on enlarged renders: the old circle and the arms run into the outline there.
HEAD = outline(.6, 300, 100, (60, 20), (1120, 20), (1120, 300), (1050, 330), (1036, 412), (1021, 455), (1012, 478),
               (1046, 484), (1036, 520), (1015, 566), (1120, 580), (1120, 760), (975, 900), (850, 922), (765, 959),
               (690, 1003), (622, 1062), (560, 1112), (470, 1136), (385, 1117), (335, 1062), (300, 990), (250, 937),
               (205, 928), (90, 890), (20, 700), (60, 600), (140, 640), (120, 520), (165, 478), (157, 438), (152, 400),
               (149, 350), (100, 300))
TORSO = outline(1248 / 1400, 0, 0, (380, 1300), (380, 1000), (400, 960), (412, 935), (418, 860), (405, 805), (440, 775),
                (420, 760), (360, 610), (370, 520), (425, 520), (418, 470), (440, 425), (439, 400), (436, 370),
                (400, 300), (400, 100), (1080, 100), (1080, 330), (1028, 400), (1019, 425), (1014, 438), (1037, 443),
                (1030, 465), (1018, 492), (1080, 500), (1080, 660), (960, 725), (950, 790), (935, 812), (912, 850),
                (905, 900), (915, 960), (935, 995), (935, 1300))


def piece(shapes, keep, drop):
    """A part of the mascot with one even outline: the old line ends raggedly where it was cut."""
    cut = [(f, g.intersection(keep)) for k, (f, g) in shapes.items() if k not in drop]
    cut = [(f, g) for f, g in cut if not g.is_empty]
    fills = unary_union([g.buffer(.6) for f, g in cut if f != INK]).buffer(13)
    solid = unary_union([Polygon(q.exterior) for q in getattr(fills, "geoms", [fills])])
    body = max(getattr(solid, "geoms", [solid]), key=lambda a: a.area).buffer(OW - 13)
    return svg([(INK, body)] + [(f, g.intersection(body)) for f, g in cut if f != INK])


def ring_path(g, nd):
    s = ""
    for q in getattr(g, "geoms", [g]):
        if q.geom_type == "Polygon":
            for r in [q.exterior, *q.interiors]:
                s += "M" + "L".join(f"{x:.{nd}f},{y:.{nd}f}" for x, y in list(r.coords)[:-1]) + "Z"
    return s


def svg(shapes):
    return "".join(f'<path fill="{f}" fill-rule="evenodd" d="{ring_path(g, 1)}"/>' for f, g in shapes if not g.is_empty)


# ── What is drawn here ───────────────────────────────────────────────────────

def polar(c, r, a):
    """A point on a circle, degrees clockwise from its top."""
    t = math.radians(a)
    return c[0] + r * math.sin(t), c[1] - r * math.cos(t)


def line(p, q, w, col):
    return (f'<path d="M{p[0]:.1f},{p[1]:.1f}L{q[0]:.1f},{q[1]:.1f}" stroke="{col}" stroke-width="{w:.1f}" '
            f'stroke-linecap="round" fill="none"/>')


def ring(c, r, w, col):
    return f'<circle cx="{c[0]}" cy="{c[1]}" r="{r}" stroke="{col}" stroke-width="{w}" fill="none"/>'


def disc(c, r, col):
    return f'<circle cx="{c[0]}" cy="{c[1]}" r="{r}" fill="{col}"/>'


def solid(d, col, w=2 * OW):
    return f'<path d="{d}" fill="{col}" stroke="{INK}" stroke-width="{w}" stroke-linejoin="round"/>'


def wheel(c, r, w, col, light, spokes=(), hub=0):
    arms = [(polar(c, r - w / 2, a), polar(c, 40, a)) for a in spokes]
    s = "".join(line(p, q, w * 1.15 + 2 * OW, INK) for p, q in arms) + ring(c, r, w + 2 * OW, INK)
    s += "".join(line(p, q, w * 1.15, col) for p, q in arms) + ring(c, r, w, col)
    s += ring(c, r + w * .2, w * .18, light)
    return s + (disc(c, hub + OW, INK) + disc(c, hub, col) + disc(c, hub * .62, light) if hub else "")


def paw(c, r, a, fw, out, inn):
    """A paw in a fingerless driving glove, seen from in front of the car: three fingers over the rim."""
    step = math.degrees((fw + OW - 4) / r)
    fingers = [a + i * step for i in (-1, 0, 1)]
    x, y = polar(c, r + out + 6, a)
    s = ""
    for w, col in ((OW, INK), (0, BROWN)):
        s += (f'<g transform="rotate({a:.1f} {x:.1f} {y:.1f})"><rect x="{x - fw * 1.72 - w:.1f}" y="{y - fw * .9 - w:.1f}" '
              f'width="{fw * 3.44 + 2 * w:.1f}" height="{fw * 1.9 + 2 * w:.1f}" rx="{fw * .8 + w:.1f}" fill="{col}"/></g>')
    for b in fingers:
        s += line(polar(c, r + out * .8, b), polar(c, r - inn * .8, b), fw + 2 * OW, INK)
    for b in fingers:
        s += line(polar(c, r + out * .55, b), polar(c, r - inn * .8, b), fw, ORANGE)
        s += line(polar(c, r + out * .8, b), polar(c, r + out * .6, b), fw, BROWN)
    return s


def driver(head, torso, rim=SAND, light=CREAM):
    c, r = (632, 1092), 322
    s = solid("M470,735C330,735 235,850 205,1300L1060,1300C1030,850 925,735 770,735Z", BROWN) + torso
    s += wheel(c, r, 54, rim, light, (-78, 78), 74) + head
    return s + paw(c, r, -43, 50, 44, 48) + paw(c, r, 43, 50, 44, 48), (650, 562, 522)


def fog(x, y, r=17):
    return f'<circle cx="{x}" cy="{y}" r="{r}" fill="{CREAM}" stroke="{INK}" stroke-width="14"/>'


def plate(y):
    return f'<rect x="-82" y="{y}" width="164" height="60" rx="12" fill="{CREAM}" stroke="{INK}" stroke-width="16"/>'


def bumper(kind, body, dark, light):
    if kind == "steel":  # a pickup's own: one broad bar, the plate in the middle, lamps at the ends
        s = solid("M-404,418L404,418C430,418 444,430 442,454L434,492C430,514 416,524 392,524L-392,524C-416,524 -430,514 -434,492"
                  "L-442,454C-444,430 -430,418 -404,418Z", STEEL)
        s += f'<path d="M-398,446L-124,446M124,446L398,446" stroke="#fff" stroke-width="12" stroke-linecap="round" fill="none"/>'
        return s + plate(438) + fog(-292, 484) + fog(292, 484)
    if kind == "body":  # painted as the truck, with a wide intake below
        s = solid("M-400,420L400,420C428,420 440,436 438,462L430,506C426,530 410,540 386,540L-386,540C-410,540 -426,530 -430,506"
                  "L-438,462C-440,436 -428,420 -400,420Z", body)
        s += f'<path d="M-392,450L392,450" stroke="{light}" stroke-width="13" stroke-linecap="round" fill="none"/>'
        s += solid("M-196,480L196,480L176,526L-176,526Z", dark, 20)
        return s + fog(-300, 498) + fog(300, 498)
    # off road: a dark bar with a steel hoop before the grille and two tow hooks
    s = f'<path d="M-168,440L-150,262C-148,244 -138,236 -120,236L120,236C138,236 148,244 150,262L168,440" fill="none" stroke="{INK}" stroke-width="58" stroke-linejoin="round"/>'
    s += f'<path d="M-168,440L-150,262C-148,244 -138,236 -120,236L120,236C138,236 148,244 150,262L168,440" fill="none" stroke="{STEEL}" stroke-width="26" stroke-linejoin="round"/>'
    s += solid("M-420,420L420,420L440,452L404,508L250,530L-250,530L-404,508L-440,452Z", RUBBER)
    s += f'<path d="M-396,448L396,448" stroke="{STEEL}" stroke-width="11" stroke-linecap="round" fill="none"/>'
    s += "".join(f'<path d="M{x - 22},478L{x - 22},496A22,22 0 0 0 {x + 22},496L{x + 22},478" fill="none" stroke="{ORANGE if body != ORANGE else SAND}" stroke-width="17" stroke-linecap="round"/>' for x in (-196, 196))
    return s + fog(-330, 482) + fog(330, 482)


def pickup(head, torso, body, dark, light, glass):
    k = .735
    put = f'<g transform="translate({-612 * k - 4:.1f},{-140 * k - 398:.1f}) scale({k})">'
    s = "".join(f'<rect x="{x}" y="300" width="140" height="240" rx="40" fill="{INK}"/>' for x in (-392, 252))
    frame = "M-330,246L-262,-70C-258,-92 -244,-104 -222,-104L222,-104C244,-104 258,-92 262,-70L330,246"
    s += f'<path d="{frame}Z" fill="{glass}"/>'
    for w, col in ((30 + 2 * OW, INK), (30, body)):
        s += f'<path d="{frame}" fill="none" stroke="{col}" stroke-width="{w}" stroke-linejoin="round"/>'
    s += solid("M-232,230C-236,90 -170,32 -90,20L90,20C170,32 236,90 232,230Z", BROWN) + put + torso + "</g>"
    c = (0, 292)
    s += wheel(c, 188, 36, SAND, CREAM) + put + head + "</g>"
    s += paw(c, 188, -47, 36, 32, 36) + paw(c, 188, 47, 36, 32, 36)
    s += solid("M-345,205C-200,172 200,172 345,205C388,240 404,285 406,345L406,440L-406,440L-406,345"
               "C-404,285 -388,240 -345,205Z", body)
    s += f'<path d="M-300,226C-180,202 180,202 300,226" stroke="{light}" stroke-width="14" stroke-linecap="round" fill="none"/>'
    s += solid("M-205,276L205,276L172,408L-172,408Z", dark)
    s += "".join(line((x * 1.05, 290), (x * .87, 394), 20, light) for x in (-95, 0, 95))
    for m in (1, -1):
        s += f'<g transform="scale({m},1)">' + solid("M250,276L374,276C385,304 388,330 388,356L234,356Z", SAND, 26)
        s += f'<path d="M272,294L322,294L304,338L254,338Z" fill="{CREAM}"/></g>'
    for m in (1, -1):
        s += f'<g transform="scale({m},1)"><rect x="184" y="470" width="154" height="150" rx="36" fill="{RUBBER}" stroke="{INK}" stroke-width="{2 * OW}"/>'
        s += "".join(f'<path d="M202,{y}L261,{y + 16}L320,{y}" fill="none" stroke="{INK}" stroke-width="13" stroke-linecap="round" stroke-linejoin="round"/>'
                     for y in (552, 580)) + "</g>"
    s += bumper(BUMPER, body, dark, light)
    return s, (0, 108, 622)


def variants():
    m = mascot()
    parts = piece(m, HEAD, CIRCLE + COLLAR), piece(m, TORSO, CIRCLE)
    return {
        "driver-teal": (TEAL, "", *driver(*parts)),
        "driver-orange": (ORANGE, "", *driver(*parts)),
        "driver-sun": (TEAL, disc((650, 600), 430, SAND), *driver(*parts, ORANGE, SAND)),
        "pickup-sand": (SAND, "", *pickup(*parts, TEAL, NIGHT, TEAL2, GLASS)),
        "pickup-teal": (TEAL, "", *pickup(*parts, ORANGE, BROWN, SAND, TEAL2)),
    }


# ── The status bar's sign ────────────────────────────────────────────────────

def sign(mark=False):
    """24 units: the coyote over a wheel's lower half. A whole wheel turns into a pineapple in the status bar."""
    text = open(os.path.join(HERE, "status_coyote.path")).read()
    subs = [[tuple(map(float, p)) for p in re.findall(r"(-?[\d.]+),(-?[\d.]+)", s)] for s in text.split("Z")]
    subs = [make_valid(Polygon(s)) for s in subs if len(s) > 2]
    g = None
    for q in subs:
        x0, _, x1, y1 = q.bounds
        if y1 < 5.2 and x1 - x0 < 6:  # the waves
            continue
        g = q if g is None else g.symmetric_difference(q)
    k = .9
    g = affine_transform(g, [k, 0, 0, k, 12 - 12 * k, .3 - 4.7 * k])
    c, r = (12, 12.6), 10.1
    rim = LineString([polar(c, r, 100 + 160 * i / 60) for i in range(61)]).buffer(1.15)
    spokes = [LineString([polar(c, r, a), polar(c, 5, a)]).buffer(1.05) for a in (125, 180, 235)]
    mass = unary_union([Polygon(q.exterior) for q in g.geoms]).buffer(.9).buffer(-.9)
    s = unary_union([g, unary_union([rim, *spokes]).difference(mass.buffer(1))])
    if mark:
        dot = Point(21, 3)
        s = unary_union([s.difference(dot.buffer(3.7)), dot.buffer(2.6)])
    return s.intersection(box(0, 0, 24, 24))


# ── Android ──────────────────────────────────────────────────────────────────

def polygons(body, view):
    """Every shape of an SVG body as (colour, area) on the 108 unit canvas whose middle 72 a mask shows."""
    cx, cy, R = view
    k = 36 / R
    doc = f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1 1" width="1" height="1">{body}</svg>'
    import io
    for e in SVG.parse(io.StringIO(doc)).elements():
        if not isinstance(e, (Path, Circle, Rect, Ellipse)):
            continue
        w = (e.stroke_width or 0) if e.stroke is not None and e.stroke.value is not None else 0
        p = abs(Path(e))
        shapes = []
        if e.fill is not None and e.fill.value is not None:
            shapes.append((e.fill.hex[:7], area(p, 16)))
        if w:
            lines = []
            for sub in p.as_subpaths():
                pts = flat(Path(sub), 16)
                closed = isinstance(Path(sub)[-1], Close)
                lines.append(LineString(pts + pts[:1] if closed and pts[0] != pts[-1] else pts).buffer(w / 2, 12))
            shapes.append((e.stroke.hex[:7], unary_union(lines)))
        for col, g in shapes:
            g = affine_transform(g, [k, 0, 0, k, 54 - cx * k, 54 - cy * k]).intersection(box(0, 0, 108, 108))
            g = g.simplify(.02)
            if g.area > .01:
                yield col, g


def vector(size, paths, note):
    s = f'<?xml version="1.0" encoding="utf-8"?>\n<!-- {note} Written by design/icon/icon.py. -->\n'
    s += ('<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
          f'    android:width="{size}dp" android:height="{size}dp"\n'
          f'    android:viewportWidth="{size}" android:viewportHeight="{size}">\n')
    for col, g in paths:
        s += f'    <path android:fillColor="{col.upper()}" android:fillType="evenOdd" android:pathData="{ring_path(g, 2)}" />\n'
    return s + "</vector>\n"


def write(name, text):
    path = os.path.join(RES, name)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)
    print(f"{name}: {len(text) // 1024 + 1} KB")


def main():
    every = variants()
    if "--sheet" in sys.argv:
        out = sys.argv[sys.argv.index("--sheet") + 1]
        for name, (bg, back, body, (cx, cy, R)) in every.items():
            q = R * 1.5
            with open(os.path.join(out, name + ".svg"), "w") as f:
                f.write(f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{cx - q} {cy - q} {2 * q} {2 * q}">'
                        f'<rect x="{cx - q}" y="{cy - q}" width="{2 * q}" height="{2 * q}" fill="{bg}"/>{back}{body}</svg>')
        with open(os.path.join(out, "sign.svg"), "w") as f:
            f.write(f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="#fff" fill-rule="evenodd" d="{ring_path(sign(), 2)}"/></svg>')
        return
    for name, variant in (("ic_launcher", HOME), ("ic_waiting", WAITING)):
        bg, back, body, view = every[variant]
        write(f"drawable/{name}_background.xml", vector(108, [(bg, box(0, 0, 108, 108)), *polygons(back, view)], "Behind the coyote."))
        write(f"drawable/{name}_foreground.xml", vector(108, polygons(body, view), "Coyotes Vision's coyote in a pickup."))
    write("drawable/ic_stat_drive.xml", vector(24, [("#ffffff", sign())], "The coyote over a wheel: the notification and the themed icon."))
    write("drawable/ic_waiting_sign.xml", vector(24, [("#ffffff", sign(mark=True))], "The themed icon while trips wait: a dot beside the ear."))


if __name__ == "__main__":
    main()
