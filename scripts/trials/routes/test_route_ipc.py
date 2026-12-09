#!/usr/bin/env python3
"""Run the route IPC or Maps 26.49 projection fixture on ART with fixed inputs."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import importlib.util
import json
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


def baidu_driving_sample(path):
    # Only city endpoints, per-option totals and road steps are used by this fixture.
    # Keep account, session and opaque route handles on the caller's machine.
    response = json.loads(path.read_bytes())
    source = response["result"]
    fields = ("direction", "instruction", "road_name", "distance", "duration", "path",
              "end_location", "start_location", "guidance", "road_type", "leg_index")
    routes = []
    for option in source["routes"]:
        route = {k: option[k] for k in ("origin", "destination", "distance", "duration") if k in option}
        route["steps"] = [{k: step[k] for k in fields if k in step} for step in option["steps"]]
        routes.append(route)
    return {"status": response["status"],
            "result": {"origin": source["origin"], "destination": source["destination"], "routes": routes}}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", help="ADB serial if several devices are attached")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--projection", action="store_true", help="decode three travel modes with Maps 26.49")
    mode.add_argument("--navigation-contract", action="store_true", help="inspect native navigation eligibility for two driving alternatives")
    mode.add_argument("--navigation-replay", action="store_true", help="replay a fixed drive and detour through the installed ARM64 legacy guider")
    mode.add_argument("--navigation-translate", action="store_true", help="translate two fixed provider shapes through Maps ARM64 JNI")
    mode.add_argument("--color-store", action="store_true", help="exercise color persistence in disposable SQLite storage")
    mode.add_argument("--navigation-reroute", action="store_true", help="serialize and consume a fixed reroute on Maps 26.49")
    mode.add_argument("--baidu-navigation", nargs="+", type=Path, metavar="PUBLIC_JSON",
                      help="replay fixed Guangzhou Baidu responses in initial, reroute, optional short-drive order")
    args = parser.parse_args()
    if args.baidu_navigation and len(args.baidu_navigation) not in (2, 3):
        parser.error("--baidu-navigation expects an initial and a reroute response, plus an optional short-drive response")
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
        elif args.projection or args.navigation_contract or args.navigation_translate or args.navigation_replay or args.navigation_reroute or args.baidu_navigation:
            paths = shell("pm", "path", "com.google.android.apps.maps").splitlines()
            base, = [p.removeprefix("package:") for p in paths if p.endswith("/base.apk")]
            if shell("sha256sum", base).split()[0] != "c2fd696ae51797982cf053ca9c73033d77c721a87c2beec5f3e90fa2b87a6c6b":
                raise ValueError("The Maps 26.49 reference base APK is required")
            fixtures = [HERE / name for name in ("RouteResponseArt.java", "NativeGuidanceDataFixture.java", "NativeRerouteFixture.java", "NamedDestinationFixture.java", "NavigationTrialArea.java", "NativeDrivingReplayFixture.java", "NativeTripTranslationFixture.java", "TransitProjectionFixture.java", "TransitBoardingFixture.java", "StepProjectionFixture.java", "LongWalkFixture.java", "TransitBadgeFixture.java", "NativeTransitIconFixture.java", "TransitSeparatorFixture.java", "TransitPolylineFixture.java", "TransferSegmentsFixture.java")]
            classpath += os.pathsep + str(offline.extract_xposed_api(Path(work)))
            fixtures += [HERE / name for name in ("BaiduNavigationFixture.java", "BaiduDrivingSamples.java", "RouteClientFixture.java")]
            main_class = "cn.mapsbridge.hook.RouteResponseArt"
            arguments = [base]
            expected = "OK route-projection"
            if args.navigation_reroute:
                arguments.append("navigation-reroute")
                expected = "OK native-reroute"
            elif args.navigation_contract:
                arguments.append("navigation-contract")
                expected = "OK native-navigation-contract"
            elif args.navigation_translate or args.navigation_replay or args.baidu_navigation:
                arm64, = [p.removeprefix("package:") for p in paths if p.endswith("/split_config.arm64_v8a.apk")]
                if args.baidu_navigation:
                    arguments.extend(["baidu-navigation", arm64])
                    expected = "OK native-baidu-navigation"
                else:
                    arguments.extend(["navigation-replay" if args.navigation_replay else "navigation-translate", arm64])
                    expected = "OK native-guidance-replay" if args.navigation_replay else "OK native-navigation-translation"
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
            words = ["env", "CLASSPATH=" + target, "app_process", "/system/bin", main_class, *arguments]
            if args.baidu_navigation:
                samples = [baidu_driving_sample(path) for path in args.baidu_navigation]
                result = subprocess.run([*adb, "shell", "-T", shlex.join(words)], text=True,
                                        input=json.dumps(samples, ensure_ascii=False), stdout=subprocess.PIPE,
                                        check=True, timeout=120).stdout.strip()
            else:
                result = shell(*words)
            summary = result.rsplit("\n", 1)[-1] if args.navigation_contract or args.navigation_translate or args.navigation_replay or args.navigation_reroute or args.baidu_navigation else result
            if summary != expected:
                raise AssertionError("Unexpected route fixture output: " + result)
            print(result)
        finally:
            # Only the isolated mktemp directory validated above contains fixture state.
            shell("rm", "-rf", directory)


if __name__ == "__main__":
    main()
