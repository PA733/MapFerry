#!/usr/bin/env python3
"""Read-only, in-memory pixel checks for Maps 26.49 transit summary strips and map ETA bubbles."""
import argparse
import base64
from collections import Counter
import hashlib
import io
import json
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

import numpy as np
from PIL import Image

from verify_preview_ui import Device, PACKAGE, PUBLIC_LINE, labels, rid, transit_page

BOUNDS = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")
HOST_SHA256 = "c2fd696ae51797982cf053ca9c73033d77c721a87c2beec5f3e90fa2b87a6c6b"
HOST_ART = {"walk": "res/_2U.svg", "bus": "res/DaY.svg", "metro": "res/6oL.svg", "chevron": "res/QBF.svg",
            "drive": "res/M5m.svg", "rail": "res/KXm.svg", "tram": "res/ux4.svg", "ferry": "res/VD4.svg"}
RIDES = {"bus", "metro", "rail", "tram", "ferry"}


def bounds(node):
    return tuple(map(int, BOUNDS.fullmatch(node.get("bounds", "")).groups()))


def strips(root):
    """Identify compact route rows, retaining both the gaps and the bounds of labelled TextViews."""
    areas = []
    for listing in root.iter("node"):
        if rid(listing) != "directions_group_list" or listing.get("package") != PACKAGE:
            continue
        for strip in listing.iter("node"):
            if strip.get("class") != "android.view.ViewGroup":
                continue
            chips = [n for n in strip if n.get("class") == "android.widget.TextView" and n.get("text", "").strip()]
            if not any(PUBLIC_LINE.search(labels(n)) for n in chips):
                continue
            x, y, right, bottom = bounds(strip)
            if not 0 < bottom - y <= 180:
                continue
            parts = []
            for chip_box in sorted(bounds(chip) for chip in chips):
                parts.append(("gap", (x, y, min(max(x, chip_box[0]), right), bottom)))
                parts.append(("chip", chip_box))
                x = min(right, max(x, chip_box[2]))
            parts.append(("gap", (x, y, right, bottom)))
            areas.append(parts)
    return areas


def tight(mask):
    ys, xs = np.nonzero(mask)
    if not len(ys):
        return None
    return mask[min(ys):max(ys) + 1, min(xs):max(xs) + 1]


def template_masks(directory, apk):
    def mask(image):
        value = tight(np.asarray(image.getchannel("A")) >= 100)
        if value is None:
            raise ValueError("Empty glyph template")
        return value

    if directory:
        return {key: mask(Image.open(directory / (key + ".png"))) for key in HOST_ART
                if key in {"walk", "bus", "metro", "chevron"} or (directory / (key + ".png")).is_file()}
    with apk.open("rb") as source:
        if hashlib.file_digest(source, "sha256").hexdigest() != HOST_SHA256:
            raise ValueError("Expected the verified Maps 26.49 base APK")
    with zipfile.ZipFile(apk) as archive:
        result = {}
        for key, entry in HOST_ART.items():
            converted = subprocess.run(["magick", "-background", "none", "-density", "288", "svg:-",
                                        "-resize", "48x48", "PNG32:-"], input=archive.read(entry),
                                       capture_output=True, check=True, timeout=15)
            result[key] = mask(Image.open(io.BytesIO(converted.stdout)))
        return result


def score(observed, template):
    h, w = observed.shape
    th, tw = template.shape
    # Preserve gross aspect ratio. A thin chevron must never satisfy a full vehicle.
    if abs(w / h - tw / th) > 0.22 * tw / th:
        return 0
    ref = np.asarray(Image.fromarray(template.astype(np.uint8) * 255).resize((w, h), Image.Resampling.BOX)) >= 100
    return np.count_nonzero(ref & observed) / np.count_nonzero(ref | observed)


def glyphs(strip_parts, templates, rtl=False):
    sequence = []
    for kind, crop in strip_parts:
        if kind == "chip":
            # zws.p binds a 19 dp square to the start of this TextView, before its coloured
            # text span. Restrict the scan to one row-height square on the layout's start side.
            side = crop.height
            if crop.width < side * 1.25:
                sequence.append("chip")
                continue
            left = crop.width - side if rtl else 0
            crop = crop.crop((left, 0, left + side, side))
        rgb = np.asarray(crop.convert("RGB")).astype(np.int16)
        if min(rgb.shape[:2]) < 3:
            if kind == "chip":
                sequence.append("chip")
            continue
        border = np.concatenate((rgb[0], rgb[-1]))
        bg = np.median(border, axis=0)
        if np.mean(np.max(abs(border - bg), axis=1) > 24) > .1:
            sequence.append("chip" if kind == "chip" else "unknown-background")
            continue
        ink = np.max(abs(rgb - bg), axis=2) > 46
        if kind == "chip":
            # The ENTIRE foreground of the compound slot must be a vehicle. A badge, a
            # fragment of an adjacent letter, or a blank slot cannot contribute a ride.
            component = tight(ink)
            if component is not None and min(component.shape) >= max(5, side * .4) and not (
                    ink[:, 0].any() or ink[:, -1].any() or ink[0].any() or ink[-1].any()):
                name = identify(component, templates)
                if name in RIDES:
                    sequence.append(name)
            sequence.append("chip")
            continue
        occupied = np.flatnonzero(ink.any(axis=0))
        for run in np.split(occupied, np.flatnonzero(np.diff(occupied) > 1) + 1):
            if len(run) < 3:
                continue
            component = tight(ink[:, run[0]:run[-1] + 1])
            if component is None or component.shape[0] < 5:
                continue
            sequence.append(identify(component, templates))
    return sequence


def identify(component, templates):
    ranks = sorted(((score(component, mask), name) for name, mask in templates.items()), reverse=True)
    best, name = ranks[0]
    return name if best >= .68 and best - ranks[1][0] >= .08 else "unidentified"


def complete(sequence, required):
    counts = Counter(sequence)
    counts["ride"] = counts["bus"] + counts["metro"]
    chips = [i for i, name in enumerate(sequence) if name == "chip"]
    has_transitions = all("chevron" in sequence[left + 1:right] for left, right in zip(chips, chips[1:]))
    return has_transitions and all(counts[k] >= v for k, v in Counter(required).items())


def parse_minutes(text):
    # Expect a crop of exactly one short ETA (digits and units), never a screen's worth of OCR.
    match = re.fullmatch(r"\s*(?:(\d+)\s*(?:hr|h|小时|小時)\s*)?(?:(\d+)\s*(?:mins?|minutes?|分钟|分鐘))?\s*",
                         text, re.I)
    if not match or all(field is None for field in match.groups()):
        return None
    return int(match[1] or 0) * 60 + int(match[2] or 0)


# Optional WSL backend, using only local Windows OCR on the caller-selected ETA crop.
WIN_OCR = """
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Runtime.WindowsRuntime
[void][Windows.Media.Ocr.OcrEngine,Windows.Foundation,ContentType=WindowsRuntime]
[void][Windows.Graphics.Imaging.BitmapDecoder,Windows.Graphics.Imaging,ContentType=WindowsRuntime]
[void][Windows.Graphics.Imaging.SoftwareBitmap,Windows.Graphics.Imaging,ContentType=WindowsRuntime]
$asTask = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
} | Select-Object -First 1
function Wait-Result($op, $type) {
    $task = $asTask.MakeGenericMethod($type).Invoke($null,@($op))
    $task.Wait()
    $task.Result
}
$ms = New-Object IO.MemoryStream(,[Convert]::FromBase64String([Console]::In.ReadToEnd()))
$ras = [System.IO.WindowsRuntimeStreamExtensions]::AsRandomAccessStream($ms)
$decoder = Wait-Result ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($ras)) ([Windows.Graphics.Imaging.BitmapDecoder])
$bitmap = Wait-Result ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])
$engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromUserProfileLanguages()
$result = Wait-Result ($engine.RecognizeAsync($bitmap)) ([Windows.Media.Ocr.OcrResult])
[Console]::OutputEncoding = [Text.Encoding]::UTF8
[Console]::Write($result.Text)
"""


def map_eta(image, box, expected):
    left, top, right, bottom = box
    if not (0 <= left < right <= image.width and 0 <= top < bottom <= image.height
            and right - left <= 360 and bottom - top <= 160):
        raise ValueError("Expected a small on-screen crop around one map ETA")
    crop = image.crop(box).convert("RGB")
    rgb = np.asarray(crop).astype(np.int16)
    red, green, blue = rgb.transpose(2, 0, 1)
    # A card or the white alternative-route label can contain the same time.
    if np.mean((blue > 80) & (blue - red > 45) & (blue - green > 15)) < .32:
        return "not-blue-bubble"
    crop = crop.convert("L")
    crop = crop.resize((crop.width * 3, crop.height * 3), Image.Resampling.LANCZOS)
    png = io.BytesIO()
    crop.save(png, format="PNG")
    if shutil.which("tesseract"):
        cmd, data = ["tesseract", "stdin", "stdout", "--psm", "7"], png.getvalue()
    elif shutil.which("powershell.exe"):
        cmd = ["powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand",
               base64.b64encode(WIN_OCR.encode("utf-16-le")).decode("ascii")]
        data = base64.b64encode(png.getvalue())
    else:
        return "ocr-unavailable"
    res = subprocess.run(cmd, input=data, capture_output=True, timeout=25)
    text = res.stdout.decode("utf-8-sig", errors="replace") if res.returncode == 0 else ""
    if re.fullmatch(r"\s*[Oo]\s*min(?:utes?)?\s*", text):
        return "zero-like"
    minutes = parse_minutes(text)
    if minutes is None:
        return "unreadable"
    if minutes == 0:
        return "zero"
    return "matches" if minutes == expected else "mismatch"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--templates", type=Path, help="Directory of walk/bus/metro/chevron transparent PNGs from the native host")
    source.add_argument("--host-apk", type=Path, help="Read the reference SVGs from the verified 26.49 code APK (ImageMagick)")
    parser.add_argument("--expect", nargs="+", choices=(*HOST_ART, "ride"), default=["walk", "ride", "chevron"],
                        help="Required shapes in a single compact card (ride accepts bus or metro)")
    parser.add_argument("--rtl", action="store_true", help="Check compound icons on the right for a right-to-left layout")
    parser.add_argument("--map-label", nargs=4, metavar=("LEFT", "TOP", "RIGHT", "BOTTOM"), type=int,
                        help="Screen-pixel bounds around just one map bubble's ETA")
    parser.add_argument("--expected-minutes", type=int, help="Expected rounded minutes for the same route shown on the map")
    args = parser.parse_args()
    check_glyphs = args.templates or args.host_apk
    if not check_glyphs and not args.map_label:
        parser.error("Specify a template directory or a map ETA crop")
    if bool(args.map_label) != (args.expected_minutes is not None) or (args.expected_minutes is not None and args.expected_minutes <= 0):
        parser.error("A map ETA crop and a positive expected duration must be supplied together")
    device = Device(args.serial)
    tree = device.ui()
    state, _ = transit_page(tree)
    areas = strips(tree)
    raw = subprocess.check_output([*device.adb, "exec-out", "screencap", "-p"], timeout=20)
    image = Image.open(io.BytesIO(raw)).convert("RGB")
    report = {"glyphs": "not-requested", "mapEta": "not-measured"}
    if check_glyphs:
        templates = template_masks(args.templates, args.host_apk)
        if state["state"] == "results" and areas and areas == strips(device.ui()):
            sequences = [glyphs([(kind, image.crop(box)) for kind, box in row], templates, args.rtl) for row in areas]
            report["glyphs"] = "matched" if any(complete(seq, args.expect) for seq in sequences) else "incomplete"
            report["cardGlyphSequences"] = sequences
        else:
            report["glyphs"] = "strip-not-confirmed"
    if args.map_label:
        l, t, r, b = args.map_label
        sheets = [bounds(n) for n in tree.iter("node") if rid(n) in {"directions_group_list", "details_cardlist", "directions_mode_tabs"}]
        if any(x < r and x2 > l and y < b and y2 > t for x, y, x2, y2 in sheets):
            report["mapEta"] = "overlaps-cards-or-tabs"
        else:
            report["mapEta"] = map_eta(image, (l, t, r, b), args.expected_minutes)
    print(json.dumps(report))
    if (check_glyphs and report["glyphs"] != "matched") or (args.map_label and report["mapEta"] != "matches"):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
