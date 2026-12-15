#!/usr/bin/env python3
"""Decode the module APK's typed place details through the verified Maps callbacks on ART."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import tempfile
import zipfile

from test_history_aliases import BASELINE, offline

HERE = Path(__file__).resolve().parent


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def build(work, archived=False):
    sdk = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    platform = sdk / "platforms" / ("android-" + offline.CONFIG["mapsCompileSdk"]) / "android.jar"
    api = offline.extract_xposed_api(work)
    classes = work / "classes"
    classes.mkdir()
    sourcepath = os.pathsep.join(map(str, (offline.MAIN / "java", offline.ROOT / "core/src/main/java")))
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp", os.pathsep.join(map(str, (platform, api))),
                    "-sourcepath", sourcepath, "-d", classes, HERE / "transport/NativeResponseArt.java",
                    HERE / "transport/NativeResponseArtHours.java"], check=True)
    d8 = [sdk / "build-tools" / offline.CONFIG["mapsBuildTools"] / "d8", "--min-api", offline.CONFIG["mapsMinSdk"],
          "--lib", platform]
    # Load the actual module classes from the supplied APK at run time. The public API classes allow
    # ART to link the installer signature even though the fixture never installs a hook.
    jar, metric = work / "fixture.jar", work / "metric.jar"
    subprocess.run([*d8, "--output", jar, api, *sorted(classes.rglob("NativeResponseArt*.class"))], check=True)
    # Shadow only the application-graph lookup. The latency sink and every response class come from Maps.
    graph, interface, metric_type = ("bfye", "azlt", "bdwc") if archived else ("bgaq", "azoi", "bdyy")
    source = work / (graph + ".java")
    source.write_text(f"""public final class {graph} {{
        public static {interface} fixture;
        public static boolean d() {{ return false; }}
        public static {interface} b(Class<?> service) {{
            if (!service.getName().equals("{metric_type}")) throw new AssertionError("Unexpected application service");
            return fixture;
        }}
    }}
    interface {interface} {{}}
    """)
    subprocess.run(["javac", "--release", "17", source], check=True)
    subprocess.run([*d8, "--output", metric, work / (graph + ".class")], check=True)
    return jar, metric


def run(serial, module, work, archive=None):
    jar, metric = build(work, archive is not None)
    if serial is None:
        return {"environment": "build-only", "fixtureSha256": digest(jar), "metricAdapterSha256": digest(metric)}
    adb = ["adb", "-s", serial]

    def shell(*words):
        return subprocess.check_output([*adb, "shell", shlex.join(words)], text=True, timeout=90).strip()

    profile = None
    code, expected = 1068916962, BASELINE
    if archive:
        base, code = archive, 1068905304
        profile = work / "profile.json"
        with zipfile.ZipFile(module) as apk:
            profile.write_bytes(apk.read(f"assets/locator/verified/{code}.json"))
        expected, = json.loads(profile.read_bytes())["apkSha256"]
    else:
        packages = shell("pm", "path", "com.google.android.apps.maps").splitlines()
        base, = [line.removeprefix("package:") for line in packages if line.endswith("/base.apk")]
    if shell("sha256sum", base).split()[0] != expected:
        raise ValueError("Unexpected Maps code APK")
    remote = shell("mktemp", "-d", "/data/local/tmp/mapsbridge-detail-response.XXXXXX")
    if not re.fullmatch(r"/data/local/tmp/mapsbridge-detail-response\.[A-Za-z0-9]{6}", remote):
        raise ValueError("Unexpected shell fixture directory")
    try:
        program, graph, trial = (remote + "/" + filename for filename in ("fixture.jar", "metric.jar", "trial.apk"))
        files = [(jar, program), (metric, graph), (module, trial)]
        if profile:
            files.append((profile, remote + "/profile.json"))
        for path, target in files:
            subprocess.run([*adb, "push", path, target], check=True)
            if shell("sha256sum", target).split()[0] != digest(path):
                raise ValueError("Fixture digest mismatch")
        shell("chmod", "444", program, graph, trial)
        result = json.loads(shell("env", "CLASSPATH=" + program + ":" + trial, "app_process", "/system/bin",
                                  "com.ypemc.mapferry.hook.NativeResponseArt", graph, base,
                                  *([remote + "/profile.json"] if profile else [])))
    finally:
        shell("rm", "-rf", remote)
    result.update(mapsVersionCode=code, baseSha256=expected, trialApkSha256=digest(module),
                  androidApi=int(shell("getprop", "ro.build.version.sdk")), environment="shell ART",
                  nativeResponsePath=["NativeDetailTransport.detailResponse", "atlm.a", "atlo.b", "atlo.a",
                                      "bvzz.e", "atlq.b", "asto.a"],
                  substitutes=["two local provider rows", "application graph supplies decode timing with optional app services absent",
                               "terminal place model listener", "ordinary address-row configuration"], accountDataUsed=False, networkRequestsSent=0)
    if archive:
        result["nativeResponsePath"] = ["NativeDetailTransport.detailResponse", "atix.a", "atiz.b", "atiz.a",
                                        "bvxv.e", "atja.b", "asqv.a"]
        result["substitutes"].pop()
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", help="omit to compile only")
    parser.add_argument("--module-apk", type=Path, help="module APK with the production detail transport")
    parser.add_argument("--archive-26-48", help="path to a read-only copy of the reviewed APK on the device")
    parser.add_argument("--expected-address-section", choices=("shown", "hidden"),
                        help="assert whether the nonempty fixed address appears in the native row binding")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.serial and not args.module_apk:
        parser.error("--serial requires --module-apk")
    with tempfile.TemporaryDirectory() as stage:
        result = run(args.serial, args.module_apk, Path(stage), args.archive_26_48)
        if args.expected_address_section:
            expected = args.expected_address_section == "shown"
            if [row["shouldShowSection"] for row in result.get("addressSection", [])] != [expected, False]:
                raise AssertionError("Native address presentation differed from the expected control")
        report = json.dumps(result, ensure_ascii=False, indent=2) + "\n"
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(report)
    print(report, end="")
