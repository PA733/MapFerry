#!/usr/bin/env python3
"""Verify the request-boundary router on JVM field doubles or an isolated 26.49 ART process."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import tempfile

from run_history_dispatch import BASELINE, build, offline

HERE = Path(__file__).resolve().parent
CASES = HERE / "router" / "RequestRouterCases.java"
ROUTER = offline.MAIN / "java/com/ypemc/mapferry/hook/NativeDetailIdentity.java"
ART_SOURCES = (CASES, ROUTER, HERE / "router" / "RequestRouterArt.java")


def parse_output(output, environment):
    cases = []
    for line in output.splitlines():
        if line.startswith("CASE\t"):
            _, name, destination, fetches, resolves = line.split("\t")
            cases.append(dict(case=name, outcome=destination, detailLookups=int(fetches),
                              ownershipLookups=int(resolves)))
    if not cases or "OK\t" + environment not in output.splitlines():
        raise ValueError("Fixture did not complete")
    return {"environment": environment, "cases": cases,
            "detailProvider": "deterministic public-place response", "networkRequestsSent": 0}


def jvm(work):
    # The actual router loads these public fields by their Maps 26.49 names. Only its
    # data shapes and the parser are substituted. The production Java routing code is exercised.
    models = {
        "cfts": "public int b; public String d; public ckxw f;",
        "ckxw": "public int b; public ccnl c;",
        "ccnl": "public int b; public String c;",
        "bkal": """
            public long b, c;
            public static bkal f(String raw) {
                if (raw == null || !raw.matches("0x[0-9a-f]{1,16}:0x[0-9a-f]{1,16}")) return null;
                String[] halves = raw.split(":");
                bkal value = new bkal();
                value.b = Long.parseUnsignedLong(halves[0].substring(2), 16);
                value.c = Long.parseUnsignedLong(halves[1].substring(2), 16);
                return value;
            }
        """,
    }
    for name, fields in models.items():
        (work / (name + ".java")).write_text(f"public final class {name} {{ {fields} }}\n")
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    android = sdk / "platforms" / ("android-" + offline.CONFIG["mapsCompileSdk"]) / "android.jar"
    classes = work / "classes"
    classes.mkdir()
    source_path = os.pathsep.join(map(str, (offline.MAIN / "java", offline.ROOT / "core/src/main/java")))
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp", android, "-sourcepath", source_path,
                    "-d", classes, CASES, ROUTER, HERE / "router" / "RequestRouterJvm.java", *work.glob("*.java")],
                   check=True)
    output = subprocess.check_output(["java", "-cp", os.pathsep.join(map(str, (classes, android))),
                                      "com.ypemc.mapferry.hook.RequestRouterJvm"], text=True)
    report = parse_output(output, "JVM-model")
    report["scope"] = ("JVM request-field doubles, canonical-pair parser double and in-memory exact-pair registry. "
                       "Both route origins are represented by the same field shape. No Android host or SQLite execution.")
    report["routerSourceSha256"] = hashlib.sha256(ROUTER.read_bytes()).hexdigest()
    return report


def art(work, serial):
    program, sinks = build(work, ART_SOURCES)
    if serial is None:
        return {"environment": "ART-build-only", "fixtureSha256": hashlib.sha256(program.read_bytes()).hexdigest(),
                "substituteJarSha256": hashlib.sha256(sinks.read_bytes()).hexdigest()}
    adb = ["adb", "-s", serial]

    def shell(*words):
        return subprocess.check_output([*adb, "shell", shlex.join(words)], text=True, timeout=90).strip()

    paths = shell("pm", "path", "com.google.android.apps.maps").splitlines()
    apk, = [path.removeprefix("package:") for path in paths if path.endswith("/base.apk")]
    if shell("sha256sum", apk).split()[0] != BASELINE:
        raise ValueError("The exact 26.49 reference APK is required")
    remote = shell("mktemp", "-d", "/data/local/tmp/mapsbridge-router.XXXXXX")
    if not re.fullmatch(r"/data/local/tmp/mapsbridge-router\.[A-Za-z0-9]{6}", remote):
        raise ValueError("Unexpected shell fixture directory")
    try:
        jar, substitutes = remote + "/router.jar", remote + "/sinks.jar"
        for src, target in [(program, jar), (sinks, substitutes)]:
            subprocess.run([*adb, "push", src, target], check=True)
            if shell("sha256sum", target).split()[0] != hashlib.sha256(src.read_bytes()).hexdigest():
                raise ValueError("Device JAR digest mismatch")
        shell("chmod", "444", jar, substitutes)
        out = shell("env", "CLASSPATH=" + jar, "app_process", "/system/bin",
                    "com.ypemc.mapferry.hook.RequestRouterArt", remote, substitutes, apk)
    finally:
        shell("rm", "-rf", remote)
    report = parse_output(out, "ART")
    observations, = [line.removeprefix("OBSERVED\t") for line in out.splitlines() if line.startswith("OBSERVED\t")]
    report["observedNativeRequests"] = json.loads(observations)
    report["baseSha256"] = BASELINE
    report["routerSourceSha256"] = hashlib.sha256(ROUTER.read_bytes()).hexdigest()
    report["scope"] = ("Fresh shell database, native search-model and serialized history-record decoding, original atlq constructor "
                       "and isolated response/ownership callbacks. No Maps application process or network.")
    return report


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    mode = cli.add_mutually_exclusive_group(required=True)
    mode.add_argument("--jvm", action="store_true")
    mode.add_argument("--build-art", action="store_true", help="compile and dex without contacting a device")
    mode.add_argument("--serial", help="run the native fixture on this explicitly selected device")
    cli.add_argument("--output", type=Path)
    args = cli.parse_args()
    with tempfile.TemporaryDirectory() as folder:
        report = jvm(Path(folder)) if args.jvm else art(Path(folder), args.serial)
    output = json.dumps(report, indent=2) + "\n"
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(output)
    print(output, end="")
