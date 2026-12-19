#!/usr/bin/env python3
"""Run the module's result and suggestion projection checks on an archived Maps APK in Android ART."""
import argparse
import importlib.util
import os
from pathlib import Path
import re
import shlex
import subprocess
import tempfile


HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("offline", HERE.parent / "build-offline.py")
offline = importlib.util.module_from_spec(spec)
spec.loader.exec_module(offline)


def build(work):
    sdk = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    platform = sdk / "platforms" / ("android-" + offline.CONFIG["mapsCompileSdk"]) / "android.jar"
    lib = offline.extract_xposed_api(work)
    classes = work / "classes"
    classes.mkdir()
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp", os.pathsep.join(map(str, (platform, lib))),
                    "-sourcepath", os.pathsep.join(map(str, (offline.MAIN / "java", offline.ROOT / "core/src/main/java"))),
                    "-d", classes, HERE / "ProjectionFixture.java", HERE / "ServiceProjection.java",
                    HERE.parent / "trials/routes/RouteRequestFixture.java"], check=True)
    archive = work / "fixture.jar"
    subprocess.run([sdk / "build-tools" / offline.CONFIG["mapsBuildTools"] / "d8", "--lib", platform,
                    "--classpath", lib, "--min-api", offline.CONFIG["mapsMinSdk"],
                    "--output", archive, *sorted(classes.rglob("*.class"))], check=True)
    return archive


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--profile", required=True, type=Path, help="static report or installed adapter profile for the supplied archive")
    scope = parser.add_mutually_exclusive_group()
    scope.add_argument("--payload-only", action="store_const", const="--payload-only", dest="scope",
                       help="read two unmodified host place models and marker keys")
    scope.add_argument("--selected-pin-only", action="store_const", const="--selected-pin-only", dest="scope",
                       help="bind the selected placemark adapter to the supplied archive")
    scope.add_argument("--route-suggestions-only", action="store_const", const="--route-suggestions-only", dest="scope",
                       help="decode origin and destination suggestions with the native waypoint factory")
    scope.add_argument("--services-only", action="store_const", const="--services-only", dest="scope",
                       help="verify the reviewed map and route bindings and decode fixed route previews")
    parser.add_argument("device_apks", nargs="+", help="existing read-only Maps APK paths on the device")
    args = parser.parse_args()
    adb = ["adb", "-s", args.serial]

    def shell(*words, **kwargs):
        return subprocess.run([*adb, "shell", shlex.join(words)], **kwargs)

    with tempfile.TemporaryDirectory() as tmp:
        jar = build(Path(tmp))
        directory = shell("mktemp", "-d", "/data/local/tmp/mapsbridge-projection.XXXXXX",
                          check=True, capture_output=True, text=True).stdout.strip()
        if not re.fullmatch(r"/data/local/tmp/mapsbridge-projection\.[a-zA-Z0-9]{6}", directory):
            raise RuntimeError("Unexpected device temporary directory")
        program, profile = directory + "/fixture.jar", directory + "/report.json"
        try:
            subprocess.run([*adb, "push", jar, program], check=True)
            subprocess.run([*adb, "push", args.profile, profile], check=True)
            shell("chmod", "444", program, check=True)
            shell("env", "CLASSPATH=" + program, "app_process", "/system/bin",
                  "com.ypemc.mapferry.hook.ProjectionFixture", profile, *([args.scope] if args.scope else []),
                  *args.device_apks, check=True)
        finally:
            shell("rm", "-f", program, profile)
            shell("rmdir", directory)


if __name__ == "__main__":
    main()
