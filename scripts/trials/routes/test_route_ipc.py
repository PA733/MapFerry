#!/usr/bin/env python3
"""Run the route IPC or Maps 26.49 projection fixture on ART with fixed inputs."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import importlib.util
import os
from pathlib import Path
import re
import shlex
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("offline", HERE.parents[1] / "build-offline.py")
offline = importlib.util.module_from_spec(spec)
spec.loader.exec_module(offline)


def verify_color_store(shell, target, directory):
    """Two simultaneous first opens followed by a reader in a third Android process."""
    def launch(*args):
        return shell("env", "CLASSPATH=" + target, "app_process", "/system/bin",
                     "cn.mapsbridge.ipc.TransitColorStoreFixture", args[0], directory, *args[1:])

    with ThreadPoolExecutor(max_workers=2) as pool:
        writers = list(pool.map(launch, ("write-1", "write-2")))
    results = [re.fullmatch(r"OK (\d+) (\d+) (\d+)", row) for row in writers]
    if not all(results):
        raise AssertionError("Color assignment failed in a writer: " + repr(writers))
    first, second = results
    if first[2] != second[2]:
        raise AssertionError("Concurrent assignments for the same line differed")
    reader = re.fullmatch(r"OK (\d+)", launch("verify", first[2], first[3], second[3]))
    if not reader or len({first[1], second[1], reader[1]}) != 3:
        raise AssertionError("Expected successful writes and reopen in three different processes")
    print("OK transit-color-store")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", help="ADB serial if several devices are attached")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--projection", action="store_true", help="decode three travel modes with Maps 26.49")
    mode.add_argument("--color-store", action="store_true", help="exercise color persistence in disposable SQLite storage")
    args = parser.parse_args()
    adb = ["adb"] + (["-s", args.serial] if args.serial else [])
    sdk = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    platform = sdk / "platforms" / ("android-" + offline.CONFIG["mapsCompileSdk"]) / "android.jar"
    sources = os.pathsep.join(map(str, (offline.MAIN / "java", offline.ROOT / "core/src/main/java")))

    def shell(*words):
        return subprocess.check_output([*adb, "shell", shlex.join(words)], text=True, timeout=60).strip()

    with tempfile.TemporaryDirectory() as work:
        classes = Path(work) / "classes"
        classes.mkdir()
        fixtures = [HERE / "RouteClientFixture.java"]
        classpath = str(platform)
        main_class = "cn.mapsbridge.ipc.RouteClientFixture"
        arguments = []
        expected = "OK route-ipc"
        if args.color_store:
            fixtures = [HERE / "TransitColorStoreFixture.java", HERE / "LineColorAliasFixture.java"]
        elif args.projection:
            paths = shell("pm", "path", "com.google.android.apps.maps").splitlines()
            base, = [p.removeprefix("package:") for p in paths if p.endswith("/base.apk")]
            if shell("sha256sum", base).split()[0] != "c2fd696ae51797982cf053ca9c73033d77c721a87c2beec5f3e90fa2b87a6c6b":
                raise ValueError("The Maps 26.49 reference base APK is required")
            fixtures = [HERE / name for name in ("RouteResponseArt.java", "TransitProjectionFixture.java", "TransitBoardingFixture.java", "StepProjectionFixture.java", "LongWalkFixture.java", "TransitBadgeFixture.java", "NativeTransitIconFixture.java", "TransitSeparatorFixture.java", "TransitPolylineFixture.java", "TransferSegmentsFixture.java")]
            classpath += os.pathsep + str(offline.extract_xposed_api(Path(work)))
            main_class = "cn.mapsbridge.hook.RouteResponseArt"
            arguments = [base]
            expected = "OK route-projection"
        subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp", classpath,
                        "-sourcepath", sources, "-d", classes, *fixtures], check=True)
        jar = Path(work) / "route.jar"
        artifacts = sorted(classes.rglob("*.class"))
        subprocess.run([sdk / "build-tools" / offline.CONFIG["mapsBuildTools"] / "d8",
                        "--lib", platform, "--min-api", offline.CONFIG["mapsMinSdk"], "--output", jar,
                        *artifacts], check=True)
        directory = shell("mktemp", "-d", "/data/local/tmp/mapsbridge-route-fixture.XXXXXX")
        if not re.fullmatch(r"/data/local/tmp/mapsbridge-route-fixture\.[a-zA-Z0-9]{6}", directory):
            raise ValueError("Unexpected device fixture directory")
        target = directory + "/route.jar"
        try:
            subprocess.run([*adb, "push", jar, target], check=True, stdout=subprocess.DEVNULL)
            shell("chmod", "444", target)
            if args.color_store:
                verify_color_store(shell, target, directory)
                return
            result = shell("env", "CLASSPATH=" + target, "app_process", "/system/bin",
                           main_class, *arguments)
            if result != expected:
                raise AssertionError("Unexpected route fixture output: " + result)
            print(result)
        finally:
            # Only the isolated mktemp directory validated above contains fixture state.
            shell("rm", "-rf", directory)


if __name__ == "__main__":
    main()
