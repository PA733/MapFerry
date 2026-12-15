#!/usr/bin/env python3
"""Exercise the actual detail hook/transport and router with deterministic JVM host and IPC doubles."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from test_history_aliases import offline


def run(work):
    sources = []
    templates = re.split(r"^// source ([^\n]+)\n", (HERE / "host-models.java.txt").read_text(), flags=re.MULTILINE)
    for name, body in zip(templates[1::2], templates[2::2]):
        file = work / "src" / name
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(body)
        sources.append(file)
    hook = offline.MAIN / "java/com/ypemc/mapferry/hook"
    transport = hook / "NativeDetailTransport.java"
    router = hook / "NativeDetailIdentity.java"
    actual = [transport, router, offline.MAIN / "java/com/ypemc/mapferry/hook/HostSymbols.java",
              offline.MAIN / "java/com/ypemc/mapferry/ipc/PlaceAliasStore.java"]
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    android = sdk / "platforms" / ("android-" + offline.CONFIG["mapsCompileSdk"]) / "android.jar"
    classes = work / "classes"
    classes.mkdir()
    source_path = os.pathsep.join(map(str, (offline.MAIN / "java", offline.ROOT / "core/src/main/java")))
    jvm_sources = [HERE / name for name in ("Handler.java", "SearchClient.java", "TransportHarness.java",
                                           "TransportStateFixture.java")]
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp", android, "-sourcepath", source_path,
                    "-d", classes, *actual, *jvm_sources, *sources], check=True)
    output = subprocess.check_output(["java", "-cp", os.pathsep.join(map(str, (classes, android))),
                                      "TransportStateFixture"], text=True)
    cases = [line[5:] for line in output.splitlines() if line.startswith("CASE\t")]
    if not cases or "OK\tJVM-transport" not in output.splitlines():
        raise RuntimeError("Incomplete transport fixture")
    return {"environment": "JVM-transport", "passed": len(cases), "cases": cases,
            "transportSourceSha256": hashlib.sha256(transport.read_bytes()).hexdigest(),
            "routerSourceSha256": hashlib.sha256(router.read_bytes()).hexdigest(),
            "scope": ("Actual NativeDetailTransport.install callback, NativeDetailIdentity and HostSymbols. "
                      "Simulated main looper, hook interception, Maps models/codec and native terminal callbacks. "
                      "Deterministic IPC and no network or device access.")}


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--output", type=Path)
    args = cli.parse_args()
    with tempfile.TemporaryDirectory() as folder:
        output = json.dumps(run(Path(folder)), indent=2) + "\n"
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(output)
    print(output, end="")
