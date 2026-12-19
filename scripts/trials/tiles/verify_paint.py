#!/usr/bin/env python3
"""Check the Paint bridge and vector codec in isolated ART processes, without installing an archived APK."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import shlex
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
REFERENCE = "c2fd696ae51797982cf053ca9c73033d77c721a87c2beec5f3e90fa2b87a6c6b"
MAPS_26_51 = "681e097760933aaee5c659039bd7f6eb19d0145477cbb87bad7d3c80c5038516"
ARCHIVE = "168edec531222cc303cc10faab6d60e1986de7a33e6a1c6444e3e70de7e2b29d"


def build(work):
    sdk = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    settings = dict(line.split("=", 1) for line in (ROOT / "gradle.properties").read_text().splitlines() if "=" in line)
    platform = sdk / "platforms" / ("android-" + settings["mapsCompileSdk"]) / "android.jar"
    classes = work / "classes"
    classes.mkdir()
    sources = os.pathsep.join(map(str, [ROOT / "app/src/main/java", ROOT / "core/src/main/java",
                                       ROOT / "core/src/test/java"]))
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp", platform,
                    "-sourcepath", sources, "-d", classes, HERE / "PaintResponseArt.java",
                    HERE.parent / "transport/PaintTileTest.java"], check=True)
    jar = work / "paint.jar"
    subprocess.run([sdk / "build-tools" / settings["mapsBuildTools"] / "d8", "--lib", platform,
                    "--min-api", settings["mapsMinSdk"], "--output", jar, *sorted(classes.rglob("*.class"))], check=True)
    return jar


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", help="ADB serial if more than one device is attached")
    parser.add_argument("--archive", type=Path, help="also check the verified 26.48 single APK")
    args = parser.parse_args()
    adb = ["adb"] + (["-s", args.serial] if args.serial else [])

    def shell(*command):
        return subprocess.check_output([*adb, "shell", shlex.join(command)], text=True, timeout=120).strip()

    with tempfile.TemporaryDirectory() as work:
        jar = build(Path(work))
        paths = shell("pm", "path", "com.google.android.apps.maps").splitlines()
        base, = (line.removeprefix("package:") for line in paths if line.endswith("/base.apk"))
        version = {REFERENCE: "26.49", MAPS_26_51: "26.51"}.get(shell("sha256sum", base).split()[0])
        if not version:
            raise ValueError("This check requires a verified Maps 26.49 or 26.51 base APK")
        if args.archive:
            with args.archive.open("rb") as file:
                if hashlib.file_digest(file, "sha256").hexdigest() != ARCHIVE:
                    raise ValueError("Expected the verified 26.48 single APK")
        folder = shell("mktemp", "-d", "/data/local/tmp/mapsbridge-paint.XXXXXX")
        if not re.fullmatch(r"/data/local/tmp/mapsbridge-paint\.[A-Za-z0-9]{6}", folder):
            raise ValueError("Unexpected test directory")
        program, archive = folder + "/paint.jar", folder + "/maps.apk"

        def push(source, dest):
            subprocess.run([*adb, "push", source, dest], check=True, stdout=subprocess.DEVNULL)
            shell("chmod", "444", dest)

        def verify(target, version):
            result = shell("env", "CLASSPATH=" + program, "app_process", "/system/bin",
                           "com.ypemc.mapferry.hook.PaintResponseArt", target, version)
            if result != "OK Paint " + version:
                raise AssertionError(result)
            print(result, flush=True)

        try:
            push(jar, program)
            verify(base, version)
            if args.archive:
                push(args.archive, archive)
                if shell("sha256sum", archive).split()[0] != ARCHIVE:
                    raise ValueError("Archive copy mismatch")
                verify(archive, "26.48")
        finally:
            shell("rm", "-f", program, archive)
            shell("rmdir", folder)


if __name__ == "__main__":
    main()
