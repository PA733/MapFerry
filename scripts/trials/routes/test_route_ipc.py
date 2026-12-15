#!/usr/bin/env python3
"""Run IPC and Maps 26.49 projection fixtures on ART with fixed inputs."""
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
                     "com.ypemc.mapferry.ipc.TransitColorStoreFixture", args[0], directory, *args[1:])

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


def public_walking_samples(amap_path, baidu_path):
    # Only route status and walking steps. Do not send request metadata, account or session identifiers.
    def keep(source, fields):
        return {k: source[k] for k in fields if k in source}

    amap, baidu = [json.loads(p.read_bytes()) for p in (amap_path, baidu_path)]
    opts = []
    for path in amap["route"]["paths"]:
        opt = keep(path, ("distance", "cost"))
        opt["steps"] = [keep(step, ("instruction", "orientation", "road_name", "step_distance",
                                    "cost", "navi", "polyline")) for step in path["steps"]]
        opts.append(opt)
    amap = {**keep(amap, ("status", "infocode", "count")), "route": {"paths": opts}}
    opts = []
    for path in baidu["result"]["routes"]:
        opt = keep(path, ("distance", "duration", "originLocation", "destinationLocation"))
        opt["steps"] = [keep(s, ("direction", "distance", "duration", "instructions", "name", "path",
                                 "turn_type_id", "stepOriginLocation", "stepDestinationLocation",
                                 "stepOriginInstruction", "stepDestinationInstruction")) for s in path["steps"]]
        opts.append(opt)
    return [amap, {"status": baidu["status"], "result": {"routes": opts}}]


def public_transit_samples(paths):
    # Transfer only navigation data from these fixed public examples, never request URLs,
    # provider credentials, or opaque response/session metadata.
    keys = set("""status info infocode count result route routes transits segments steps walking bus buslines
        origin destination duration distance cost walking_distance arrive_time instruction instructions
        polyline path step_distance name type direction vehicle_info detail departure_stop arrival_stop
        id via_num via_stops location bustimetag bus_time_tips start_location end_location line_color
        on_station off_station stop_num stop_info stop_name stop_location start_info end_info
        start_name start_location end_name end_location direct_text lat lng city_id start_time end_time""".split())

    def keep(value):
        if isinstance(value, list):
            return [keep(item) for item in value]
        if isinstance(value, dict):
            return {key: keep(item) for key, item in value.items() if key in keys}
        return value

    return [keep(json.loads(path.read_bytes())) for path in paths]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", help="ADB serial if several devices are attached")
    parser.add_argument("--transit-samples", nargs=2, type=Path, metavar=("AMAP_JSON", "BAIDU_JSON"),
                        help="two saved public Guangzhou transit responses to replay on ART")
    parser.add_argument("--walking-samples", nargs="+", type=Path, metavar="PUBLIC_JSON",
                        help="replay public Guangzhou AMap, Baidu walking responses; optionally add a reroute pair and a short-walk pair")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--road-tiles", action="store_true", help="exercise both map projections, memory transport and cancellation")
    mode.add_argument("--projection", action="store_true", help="decode three travel modes with Maps 26.49")
    mode.add_argument("--transit-navigation", action="store_true", help="replay a transit trip through Maps Live Trips")
    mode.add_argument("--walking-navigation", action="store_true", help="replay walking guidance on Maps 26.49")
    mode.add_argument("--navigation-contract", action="store_true", help="inspect native navigation eligibility for two driving alternatives")
    mode.add_argument("--navigation-replay", action="store_true", help="replay a fixed drive and detour through the installed ARM64 legacy guider")
    mode.add_argument("--navigation-translate", action="store_true", help="translate two fixed provider shapes through Maps ARM64 JNI")
    mode.add_argument("--color-store", action="store_true", help="exercise color persistence in disposable SQLite storage")
    mode.add_argument("--navigation-reroute", action="store_true", help="serialize and consume a fixed reroute on Maps 26.49")
    mode.add_argument("--baidu-navigation", nargs="+", type=Path, metavar="PUBLIC_JSON",
                      help="replay fixed Guangzhou Baidu responses in initial, reroute, optional short-drive order")
    args = parser.parse_args()
    if args.walking_samples and (not args.walking_navigation or len(args.walking_samples) not in (2, 4, 6)):
        parser.error("--walking-samples requires --walking-navigation with one to three AMap/Baidu response pairs")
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
        main_class = "com.ypemc.mapferry.ipc.RouteClientFixture"
        arguments = []
        expected = "OK route-ipc"
        if args.road_tiles:
            fixtures = [HERE.parent / "tiles" / (name + ".java") for name in
                        ("TileFixture", "EngineChoicesFixture", "OsmQueueFixture", "VectorNetworkFixture",
                         "MapPlaceFixture")]
            fixtures.append(offline.ROOT / "core/src/test/java/com/ypemc/mapferry/core/VectorFixture.java")
            main_class = "com.ypemc.mapferry.ipc.TileFixture"
            expected = "OK road-tiles"
        elif args.color_store:
            fixtures = [HERE / "TransitColorStoreFixture.java", HERE / "LineColorAliasFixture.java"]
        elif args.transit_navigation or args.walking_navigation or args.projection or args.navigation_contract or args.navigation_translate or args.navigation_replay or args.navigation_reroute or args.baidu_navigation:
            paths = shell("pm", "path", "com.google.android.apps.maps").splitlines()
            base, = [p.removeprefix("package:") for p in paths if p.endswith("/base.apk")]
            if shell("sha256sum", base).split()[0] != "c2fd696ae51797982cf053ca9c73033d77c721a87c2beec5f3e90fa2b87a6c6b":
                raise ValueError("The Maps 26.49 reference base APK is required")
            fixtures = [HERE / name for name in ("TransitRerouteFixture.java", "TransitEligibilityFixture.java", "TransitNavigationSamples.java", "TransitRequiredFieldsFixture.java", "TransitGuidanceFixture.java", "RouteResponseArt.java", "NativeWalkingFixture.java", "NativeGuidanceDataFixture.java", "NativeRerouteFixture.java", "NamedDestinationFixture.java", "NavigationTrialArea.java", "NativeDrivingReplayFixture.java", "NativeTripTranslationFixture.java", "TransitProjectionFixture.java", "TransitBoardingFixture.java", "StepProjectionFixture.java", "LongWalkFixture.java", "TransitBadgeFixture.java", "NativeTransitIconFixture.java", "TransitSeparatorFixture.java", "TransitPolylineFixture.java", "TransferSegmentsFixture.java")]
            classpath += os.pathsep + str(offline.extract_xposed_api(Path(work)))
            fixtures += [HERE / name for name in ("BaiduNavigationFixture.java", "BaiduDrivingSamples.java", "WalkingNavigationSamples.java", "RouteClientFixture.java", "RouteRequestFixture.java")]
            main_class = "com.ypemc.mapferry.hook.RouteResponseArt"
            arguments = [base]
            expected = "OK route-projection"
            if args.navigation_reroute:
                arguments.append("navigation-reroute")
                expected = "OK native-reroute"
            elif args.navigation_contract:
                arguments.append("navigation-contract")
                expected = "OK native-navigation-contract"
            elif args.transit_navigation or args.walking_navigation or args.navigation_translate or args.navigation_replay or args.baidu_navigation:
                arm64, = [p.removeprefix("package:") for p in paths if p.endswith("/split_config.arm64_v8a.apk")]
                if args.transit_navigation:
                    arguments.extend(["transit-navigation", arm64])
                    if args.transit_samples:
                        arguments.append("samples")
                    expected = "OK native-transit-navigation"
                elif args.walking_navigation:
                    arguments.extend(["walking-navigation", arm64])
                    if args.walking_samples:
                        arguments.append("samples")
                    expected = "OK native-walking-navigation"
                elif args.baidu_navigation:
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
            if args.navigation_reroute:
                # Only the button's latency recorder is replaced, since its real
                # implementation requires the foreground Maps telemetry graph.
                stub = Path(work) / "beet.java"
                stub.write_text("public final class beet { public void d(beey event) {} } class beey {}")
                subprocess.run(["javac", "--release", "17", stub], check=True)
                metrics = Path(work) / "metrics.jar"
                subprocess.run([sdk / "build-tools" / offline.CONFIG["mapsBuildTools"] / "d8",
                                "--min-api", offline.CONFIG["mapsMinSdk"], "--lib", platform, "--output", metrics,
                                stub.with_suffix(".class")], check=True)
                remote = directory + "/metrics.jar"
                subprocess.run([*adb, "push", metrics, remote], check=True, stdout=subprocess.DEVNULL)
                shell("chmod", "444", remote)
                arguments.append(remote)
            if args.color_store:
                verify_color_store(shell, target, directory)
                return
            if args.road_tiles:
                arguments.append(directory)
            words = ["env", "CLASSPATH=" + target, "app_process", "/system/bin", main_class, *arguments]
            if args.baidu_navigation or args.walking_samples or args.transit_samples:
                samples = ([baidu_driving_sample(path) for path in args.baidu_navigation] if args.baidu_navigation
                           else public_transit_samples(args.transit_samples) if args.transit_samples
                           else [sample for a, b in zip(args.walking_samples[::2], args.walking_samples[1::2])
                                 for sample in public_walking_samples(a, b)])
                replay = subprocess.run([*adb, "shell", "-T", shlex.join(words)], text=True,
                                        input=json.dumps(samples, ensure_ascii=False), stdout=subprocess.PIPE,
                                        timeout=120)
                result = replay.stdout.strip()
                if replay.returncode:
                    raise RuntimeError(f"Isolated Maps replay failed (exit {replay.returncode})\n{result}")
            else:
                result = shell(*words)
            summary = result.rsplit("\n", 1)[-1] if args.transit_navigation or args.walking_navigation or args.navigation_contract or args.navigation_translate or args.navigation_replay or args.navigation_reroute or args.baidu_navigation else result
            if summary != expected:
                raise AssertionError("Unexpected route fixture output: " + result)
            print(result)
        finally:
            # Only the isolated mktemp directory validated above contains fixture state.
            shell("rm", "-rf", directory)


if __name__ == "__main__":
    main()
