#!/usr/bin/env python3
"""The US states the app offers maps for, from the Census Bureau's cartographic
boundaries (cb_<year>_us_state_20m, public domain), as a small JSON in the app.

    curl -O https://www2.census.gov/geo/tiger/GENZ2023/shp/cb_2023_us_state_20m.zip
    unzip cb_2023_us_state_20m.zip -d states
    python3 design/map/build_states.py states/cb_2023_us_state_20m

Each state: name, postal code, bounding box and its rings, rounded to 0.001 degree.
The 1:20,000,000 outlines are coarse (a few km), which is all the app needs: it picks
the map cells a state touches, and a cell is tens of km wide.
"""
import json
import struct
import sys
from pathlib import Path

OUT = Path(__file__).resolve().parent.parent.parent / "app" / "src" / "main" / "assets" / "map" / "states.json"


def read_dbf(path):
    raw = Path(path).read_bytes()
    count, header_len, record_len = struct.unpack_from("<IHH", raw, 4)
    fields, pos = [], 32
    while raw[pos] != 0x0D:
        name = raw[pos:pos + 11].split(b"\0")[0].decode()
        fields.append((name, raw[pos + 16]))
        pos += 32
    rows = []
    for i in range(count):
        rec = raw[header_len + i * record_len: header_len + (i + 1) * record_len]
        at, row = 1, {}
        for name, size in fields:
            row[name] = rec[at:at + size].decode("utf-8", "replace").strip()
            at += size
        rows.append(row)
    return rows


def read_shp(path):
    raw = Path(path).read_bytes()
    pos, shapes = 100, []
    while pos < len(raw):
        _, length = struct.unpack_from(">ii", raw, pos)
        body = raw[pos + 8: pos + 8 + length * 2]
        pos += 8 + length * 2
        kind = struct.unpack_from("<i", body, 0)[0]
        if kind != 5:
            shapes.append([])
            continue
        parts_n, points_n = struct.unpack_from("<ii", body, 36)
        parts = list(struct.unpack_from("<%di" % parts_n, body, 44)) + [points_n]
        pts = struct.unpack_from("<%dd" % (points_n * 2), body, 44 + 4 * parts_n)
        rings = []
        for a, b in zip(parts, parts[1:]):
            rings.append([(pts[2 * k], pts[2 * k + 1]) for k in range(a, b)])
        shapes.append(rings)
    return shapes


def main(base):
    rows = read_dbf(base + ".dbf")
    shapes = read_shp(base + ".shp")
    states = []
    for row, rings in zip(rows, shapes):
        flat = []
        for ring in rings:
            out = []
            for lon, lat in ring:
                p = (round(lon, 3), round(lat, 3))
                if not out or out[-1] != p:
                    out.append(p)
            if len(out) >= 4:
                flat.append([c for p in out for c in p])
        lons = [r[i] for r in flat for i in range(0, len(r), 2)]
        lats = [r[i] for r in flat for i in range(1, len(r), 2)]
        states.append({"name": row["NAME"], "code": row["STUSPS"],
                       "bbox": [min(lons), min(lats), max(lons), max(lats)], "rings": flat})
    states.sort(key=lambda s: s["name"])
    OUT.write_text(json.dumps(states, separators=(",", ":")))
    print(len(states), "states,", OUT.stat().st_size // 1024, "KB ->", OUT)


if __name__ == "__main__":
    main(sys.argv[1])
