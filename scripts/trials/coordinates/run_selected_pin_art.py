#!/usr/bin/env python3
"""Validate the production selection and actual 26.49 pin dispatch in a separate shell ART process."""
import argparse
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "history"))
from run_detail_response_art import BASELINE, digest, offline


def build(work):
    sdk = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    platform = sdk / "platforms" / ("android-" + offline.CONFIG["mapsCompileSdk"]) / "android.jar"
    api = offline.extract_xposed_api(work)
    classes = work / "classes"
    classes.mkdir()
    sourcepath = os.pathsep.join(map(str, (offline.MAIN / "java", offline.ROOT / "core/src/main/java")))
    subprocess.run(["javac", "--release", "17", "-cp", os.pathsep.join(map(str, (platform, api))),
                    "-sourcepath", sourcepath, "-d", classes, HERE / "SelectedPinArt.java"], check=True)
    d8 = [sdk / "build-tools" / offline.CONFIG["mapsBuildTools"] / "d8", "--min-api", offline.CONFIG["mapsMinSdk"],
          "--lib", platform]
    program, sinks = work / "fixture.jar", work / "sinks.jar"
    subprocess.run([*d8, "--output", program, api, *sorted(classes.rglob("SelectedPinArt*.class"))], check=True)
    # One disabled visual preference and the dispatch receiver. bkab remains the real Maps class.
    for cls, body in (("bkxy", "public boolean as() { return false; }"),
                      ("omo", """public Object pin; public int calls;
                          public void g(bkab value) { pin = value; calls++;
                              throw new UnsupportedOperationException("fixture captured native pin");
                          }""")):
        (work / (cls + ".java")).write_text("public class " + cls + " { " + body + " }")
    (work / "bkab.java").write_text("class bkab {}")  # javac descriptor only
    subprocess.run(["javac", "--release", "17", *(work / (n + ".java") for n in ("omo", "bkxy", "bkab"))],
                   check=True)
    subprocess.run([*d8, "--output", sinks, work / "omo.class", work / "bkxy.class"], check=True)
    return program, sinks


def run(serial, module, work):
    program, sinks = build(work)
    if not serial:
        return {"environment": "build-only", "fixtureSha256": digest(program)}
    adb = ["adb", "-s", serial]

    def shell(*args):
        return subprocess.check_output([*adb, "shell", shlex.join(args)], text=True, timeout=90).strip()

    apk, = [p.removeprefix("package:") for p in shell("pm", "path", "com.google.android.apps.maps").splitlines()
            if p.endswith("/base.apk")]
    if shell("sha256sum", apk).split()[0] != BASELINE:
        raise ValueError("Selected-pin fixture requires the reference 26.49 APK")
    remote = shell("mktemp", "-d", "/data/local/tmp/mapsbridge-draw.XXXXXX")
    if not re.fullmatch(r"/data/local/tmp/mapsbridge-draw\.[A-Za-z0-9]{6}", remote):
        raise ValueError("Unexpected fixture directory")
    try:
        jar, ports, release = (remote + "/" + n for n in ("fixture.jar", "sinks.jar", "module.apk"))
        for source, target in ((program, jar), (sinks, ports), (module, release)):
            subprocess.run([*adb, "push", source, target], check=True, stdout=sys.stderr)
            if shell("sha256sum", target).split()[0] != digest(source):
                raise ValueError("Fixture artifact mismatch")
        shell("chmod", "444", jar, ports, release)
        result = json.loads(shell("env", "CLASSPATH=" + jar + ":" + release, "app_process", "/system/bin",
                                  "com.ypemc.mapferry.hook.SelectedPinArt", ports, apk))
    finally:
        shell("rm", "-rf", remote)
    result.update(mapsVersionCode=1068916962, mapsBaseSha256=BASELINE, moduleSha256=digest(module),
                  androidApi=int(shell("getprop", "ro.build.version.sdk")),
                  scope="Actual before-hook preparation and Maps selected-pin dispatch. A fixed public test point, "
                        "simulated layer state and window ownership, disabled optional visual flag, and a capturing "
                        "map receiver replace the interactive activity and renderer. No account or app data accessed.")
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", help="omit to build only")
    parser.add_argument("--module-apk", type=Path)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.serial and not args.module_apk:
        parser.error("--serial needs --module-apk")
    with tempfile.TemporaryDirectory() as stage:
        report = json.dumps(run(args.serial, args.module_apk, Path(stage)), indent=2) + "\n"
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(report)
    print(report, end="")
