#!/usr/bin/env python3
"""Builds app/src/main/assets/vehicles/wmi.json: the first three characters of a VIN
(the World Manufacturer Identifier) to the makes they stand for, from NHTSA's vPIC.

    python3 tools/wmi.py

The app reads the make and the model year from the VIN without a network; the model
and the engine come from vPIC's VIN decoder when the phone is online (vehicle/Lookup.kt).
Only cars, trucks and SUVs, of the makes sold in North America.
"""
import json
import os
import sys
import time
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor

API = "https://vpic.nhtsa.dot.gov/api/vehicles/"
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "assets", "vehicles", "wmi.json")
# vPIC finds WMIs by manufacturer name; a brand's own name finds most, its parent the rest.
MANUFACTURERS = [
    "toyota", "honda", "nissan", "ford", "general motors", "chrysler", "fca", "stellantis", "bmw", "mercedes", "daimler",
    "volkswagen", "audi", "porsche", "hyundai", "kia", "genesis", "subaru", "mazda", "mitsubishi", "tesla", "volvo",
    "jaguar", "land rover", "mini", "fiat", "alfa romeo", "maserati", "rivian", "lucid", "polestar", "suzuki", "isuzu",
    "lexus", "acura", "infiniti", "lincoln", "cadillac", "buick", "chevrolet", "gmc", "jeep", "dodge", "ram", "scion",
    "smart", "saab", "pontiac", "saturn", "hummer", "mercury", "oldsmobile", "plymouth",
]
KINDS = {"Passenger Car", "Truck", "Multipurpose Passenger Vehicle (MPV)"}


def get(path):
    url = API + path + ("&" if "?" in path else "?") + "format=json"
    for attempt in range(4):
        try:
            # vPIC refuses a client that asks too fast (403): two at a time, and back off.
            with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "cvdrive-tools"}), timeout=30) as r:
                return json.load(r)["Results"]
        except Exception:
            if attempt == 3:
                raise
            time.sleep(3 * (attempt + 1))


def makes(wmi):
    try:
        rows = get("DecodeWMI/" + wmi)
    except Exception as e:
        print("skipped", wmi, e, file=sys.stderr)
        return wmi, []
    out = []
    for r in rows:
        if r.get("VehicleType") not in KINDS:
            continue
        for make in (r.get("Make") or "").split(","):
            make = make.strip()
            if make and make not in out:
                out.append(make)
    return wmi, out


def main():
    wmis = set()
    for name in MANUFACTURERS:
        for r in get("GetWMIsForManufacturer/" + urllib.parse.quote(name)):
            if r.get("VehicleType") in KINDS and r.get("WMI") and len(r["WMI"]) == 3:
                wmis.add(r["WMI"].upper())
        print(name, len(wmis), file=sys.stderr)
    table = {}
    with ThreadPoolExecutor(1) as pool:
        for wmi, found in pool.map(makes, sorted(wmis)):
            if found:
                table[wmi] = [m.title() if len(m) > 3 else m for m in found]
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8") as f:
        json.dump(dict(sorted(table.items())), f, separators=(",", ":"))
        f.write("\n")
    print(len(table), "WMIs", file=sys.stderr)


if __name__ == "__main__":
    main()
