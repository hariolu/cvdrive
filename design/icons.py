#!/usr/bin/env python3
"""Writes CVDrive's icons as Android vector drawables, from Material Design Icons.

    npm pack @mdi/js && tar xzf mdi-js-*.tgz
    python3 design/icons.py package/mdi.js

Home Assistant, the CV Panel and CVapp draw their icons from the same set. Each icon becomes res/drawable/
ic_mdi_<name>.xml, filled white and tinted where it is used. MDI is by
Pictogrammers, Apache License 2.0 (design/licenses/mdi-LICENSE.txt).
"""
import os
import re
import sys

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "res", "drawable")
ICONS = [
    "speedometer", "speedometer-medium", "gauge", "coolant-temperature", "air-filter", "thermometer", "engine-outline",
    "car-cruise-control", "gas-station", "weather-windy", "flash", "car-battery", "leaf", "car-wrench",
    "swap-vertical", "crosshairs-gps", "map-marker-path", "timer-outline", "map-marker-distance", "bluetooth",
    "bluetooth-connect", "bluetooth-off", "record-circle-outline", "chart-line", "format-list-bulleted",
    "cog-outline", "car", "palette-outline", "home-assistant", "chevron-right", "chevron-left", "close", "refresh", "download",
    "play", "stop", "check-circle-outline", "alert-outline", "information-outline", "road-variant", "car-info",
    "key-variant", "engine-off-outline", "fuel", "water-outline", "sine-wave", "pulse", "car-side", "identifier",
    "counter", "flag-checkered", "shield-check-outline", "image-filter-hdr", "delete-outline", "magnify",
    "map-outline", "map-check-outline", "pause", "screen-rotation", "weather-night", "bell-outline", "plus",
    "swap-horizontal", "volume-high", "restore", "cellphone", "thermometer-alert", "brightness-5", "brightness-7",
    "fullscreen", "fullscreen-exit", "chevron-down", "check", "car-multiple", "bluetooth-settings",
    "car-cog", "export-variant", "cloud-upload-outline",
    "stethoscope", "car-search", "car-connected",
    "wifi", "wifi-off", "wifi-check", "wifi-cog",
]
TOKEN = re.compile(r"[A-Za-z]|-?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?")

VECTOR = """<?xml version="1.0" encoding="utf-8"?>
<!-- mdi-{name}, Material Design Icons {version} (Pictogrammers, Apache 2.0). design/icons.py -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24">
    <path
        android:fillColor="#FFFFFFFF"
        android:pathData="{path}" />
</vector>
"""


def camel(name):
    return "mdi" + "".join(part.capitalize() for part in name.split("-"))


def main(source):
    text = open(source, encoding="utf-8").read()
    version = re.search(r"Material Design Icons v([\d.]+)", text).group(1)
    for name in ICONS:
        found = re.search(r'^export var %s = "([^"]+)";' % camel(name), text, re.M)
        if not found:
            sys.exit("no such icon: " + name)
        # One separator between every number: Android's path parser is stricter
        # than a browser's about runs like "0.5.5".
        path = " ".join(TOKEN.findall(found.group(1)))
        out = os.path.join(OUT, "ic_mdi_%s.xml" % name.replace("-", "_"))
        with open(out, "w", encoding="utf-8") as f:
            f.write(VECTOR.format(name=name, version=version, path=path))
    print(len(ICONS), "icons from MDI", version)


if __name__ == "__main__":
    main(sys.argv[1])
