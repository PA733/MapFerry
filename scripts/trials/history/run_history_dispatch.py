#!/usr/bin/env python3
"""Exercise actual 26.49 history write/reopen bytecode with in-memory cache and final navigation sinks."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import tempfile
from test_history_aliases import BASELINE, offline

HERE = Path(__file__).resolve().parent


def check_restart(phases):
    if phases["write"]["pid"] == phases["reopen"]["pid"]:
        raise AssertionError("Independent ART processes required")
    written, reopened = (phases[phase]["cases"] for phase in ("write", "reopen"))
    if len(written) != 4 or len(reopened) != 3:
        raise AssertionError("Expected coordinate, AMap and Baidu records plus a history-excluded write")
    if written[-1]["writerSubmitted"] or not written[-1]["historyExclusionFlag"]:
        raise AssertionError("Excluded place reached the history writer")
    for index, provider in enumerate((None, "AMAP", "BAIDU")):
        original, restored = written[index], reopened[index]
        aliased = provider is not None
        if (not original["writerSubmitted"] or original["alias"] != aliased or restored["alias"] != aliased
                or original["initialFeature"] != restored["cardFeature"] or restored.get("resolvedProvider") != provider):
            raise AssertionError("Native model identity or provider changed across processes")
    if reopened[1]["cardFeature"] == reopened[2]["cardFeature"]:
        raise AssertionError("Two colocated providers with the same POI ID share a history identity")


def build(work, extra_sources=()):
    sdk = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    platform = sdk / "platforms" / ("android-" + offline.CONFIG["mapsCompileSdk"]) / "android.jar"
    classes = work / "classes"
    classes.mkdir()
    api = offline.extract_xposed_api(work)
    sources = os.pathsep.join(map(str, (offline.MAIN / "java", offline.ROOT / "core/src/main/java")))
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp",
                    os.pathsep.join(map(str, (platform, api))), "-sourcepath", sources,
                    "-d", classes, HERE / "HistoryDispatchFixture.java", HERE / "HistoryBoundaryFixture.java", *extra_sources], check=True)
    compiler = [sdk / "build-tools" / offline.CONFIG["mapsBuildTools"] / "d8",
                "--min-api", offline.CONFIG["mapsMinSdk"], "--lib", platform]
    jar = work / "fixture.jar"
    subprocess.run([*compiler, "--classpath", api, "--output", jar, *sorted(classes.rglob("*.class"))], check=True)
    # These two ports retain the exact argument at the cache and screen boundaries.
    # cjyz and aste in the temporary javac classpath are compile-only type descriptors.
    for owner, argument, method, extra in [("ayth", "cjyz", "g", ""), ("asmz", "aste", "x", ", boolean flag")]:
        (work / (owner + ".java")).write_text(f"""public final class {owner} {{
            public {argument} captured;
            public void {method}({argument} value{extra}) {{ captured = value; }}
        }}
        class {argument} {{}}
        """)
    # bdhp normally fills the common display/context header. Supply an empty
    # real builder. The original atlq constructor must populate all identity fields.
    (work / "bdhp.java").write_text("""public final class bdhp {
        public cnrb seed;
        public cnrb e(cazu a, cjaf b, cjdt c, boolean d, boolean e, cqyy f,
                      boolean g, cjeu h, String i, String j, ckyq k, ccgw l,
                      ccfy m, ooi n, boolean o, boolean p, boolean q) {
            return seed;
        }
    }
    class cnrb {} class cazu {} class cjaf {} class cjdt {} class cqyy {}
    class cjeu {} class ckyq {} class ccgw {} class ccfy {} class ooi {}
    """)
    boundaries = ["ayth", "asmz", "bdhp"]
    subprocess.run(["javac", "--release", "17", *(work / (c + ".java") for c in boundaries)], check=True)
    stubs = work / "sinks.jar"
    subprocess.run([*compiler, "--output", stubs, *(work / (c + ".class") for c in boundaries)], check=True)
    return jar, stubs


def run(serial, boundaries=False):
    adb = ["adb", "-s", serial]

    def shell(*words):
        return subprocess.check_output([*adb, "shell", shlex.join(words)], text=True, timeout=90).strip()

    paths = shell("pm", "path", "com.google.android.apps.maps").splitlines()
    apk, = [path.removeprefix("package:") for path in paths if path.endswith("/base.apk")]
    android_api = int(shell("getprop", "ro.build.version.sdk"))
    if shell("sha256sum", apk).split()[0] != BASELINE:
        raise ValueError("Fixture requires the exact reference code APK")
    with tempfile.TemporaryDirectory() as tmp:
        jar, sinks = build(Path(tmp))
        remote = shell("mktemp", "-d", "/data/local/tmp/mapsbridge-reopen.XXXXXX")
        if not re.fullmatch(r"/data/local/tmp/mapsbridge-reopen\.[A-Za-z0-9]{6}", remote):
            raise ValueError("Unexpected shell work directory")
        program, ports = remote + "/fixture.jar", remote + "/sinks.jar"
        try:
            for artifact, target in [(jar, program), (sinks, ports)]:
                subprocess.run([*adb, "push", artifact, target], check=True)
                if shell("sha256sum", target).split()[0] != hashlib.sha256(artifact.read_bytes()).hexdigest():
                    raise ValueError("Fixture JAR digest mismatch")
            shell("chmod", "444", program, ports)
            def launch(fixture, *arguments):
                return json.loads(shell("env", "CLASSPATH=" + program, "app_process", "/system/bin",
                                        "com.ypemc.mapferry.hook." + fixture, *arguments, remote, ports, apk))

            if boundaries:
                report = launch("HistoryBoundaryFixture")
                report.update(mapsVersionCode=1068916962, baseSha256=BASELINE, androidApi=android_api)
                report["environment"] = (
                    "Fresh shell process and temporary production-schema SQLite file. Native aytg.h inserts into "
                    "a local NO_ACCOUNT cache. Storage submission, card launch and common detail headers have "
                    "the same isolated substitutes as the history dispatch trial. No network request is sent.")
                return report

            phases = {phase: launch("HistoryDispatchFixture", phase) for phase in ("write", "reopen")}
        finally:
            # Only the mktemp directory created for this run and its synthetic files.
            shell("rm", "-rf", remote)
    check_restart(phases)
    return {
        "mapsVersionCode": 1068916962,
        "baseSha256": BASELINE,
        "androidApi": android_api,
        "processes": phases,
        "originalHostPaths": [
            "bbiw.i(ooi,int) creates cjza and cjyz",
            "cnrh.toByteArray / parseFrom(cjyz)",
            "ayqz.b(cjza,bdor,bykh) constructs ool then ooi and calls aste.b before asmz.x",
            "atlq 30-argument details constructor from reopened ooi, then cnrh.toByteArray / parseFrom(cfts)",
        ],
        "substitutedBoundaries": [
            "ayth.g(cjyz) captures cache submission before any account/profile filters or host storage",
            "asmz.x(aste,boolean) captures card launch arguments before screen or network activity",
            "bdhp.e supplies an empty real cfts builder in place of the common context/display header",
        ],
        "substitutionMethod": "Three fixture classes first on the shell process classpath. The installed APK is read-only.",
        "storage": "Native protobuf bytes and the production alias database in a fresh temporary shell directory.",
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--boundaries", action="store_true", help="exercise numeric limits and native history deduplication")
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--serial")
    mode.add_argument("--build-only", action="store_true", help="compile and dex the fixtures without a device")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.build_only:
        with tempfile.TemporaryDirectory() as tmp:
            jar, sinks = build(Path(tmp))
            result = {"environment": "ART-build-only", "fixtureSha256": hashlib.sha256(jar.read_bytes()).hexdigest(),
                      "substituteJarSha256": hashlib.sha256(sinks.read_bytes()).hexdigest()}
    else:
        result = run(args.serial, args.boundaries)
    report = json.dumps(result, indent=2) + "\n"
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(report)
    print(report, end="")
