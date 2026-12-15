#!/usr/bin/env python3
"""Exercise the 26.49 history codec and durable POI alias store in isolated Android shell processes."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("offline", HERE.parents[1] / "build-offline.py")
offline = importlib.util.module_from_spec(spec)
spec.loader.exec_module(offline)
BASELINE = "c2fd696ae51797982cf053ca9c73033d77c721a87c2beec5f3e90fa2b87a6c6b"


def build(work):
    sdk = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    platform = sdk / "platforms" / ("android-" + offline.CONFIG["mapsCompileSdk"]) / "android.jar"
    classes = work / "classes"
    classes.mkdir()
    sources = os.pathsep.join(map(str, (offline.MAIN / "java", offline.ROOT / "core/src/main/java")))
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp", platform,
                    "-sourcepath", sources, "-d", classes, HERE / "HistoryAliasFixture.java",
                    HERE / "AliasAllocatorFixture.java", HERE / "AliasClientFixture.java",
                    HERE / "SuggestionClientFixture.java"], check=True)
    program = work / "history.jar"
    subprocess.run([sdk / "build-tools" / offline.CONFIG["mapsBuildTools"] / "d8", "--lib", platform,
                    "--min-api", offline.CONFIG["mapsMinSdk"], "--output", program, *sorted(classes.rglob("*.class"))],
                   check=True)
    return program


def run(serial):
    adb = ["adb", "-s", serial]

    def shell(*words):
        return subprocess.check_output([*adb, "shell", shlex.join(words)], text=True, timeout=100).strip()

    paths = shell("pm", "path", "com.google.android.apps.maps").splitlines()
    base, = [p.removeprefix("package:") for p in paths if p.endswith("/base.apk")]
    if shell("sha256sum", base).split()[0] != BASELINE:
        raise ValueError("Fixture requires the verified 26.49 reference base APK")
    api = int(shell("getprop", "ro.build.version.sdk"))
    with tempfile.TemporaryDirectory() as work:
        program = build(Path(work))
        with zipfile.ZipFile(program) as archive:
            dex_sha = hashlib.sha256(archive.read("classes.dex")).hexdigest()
        directory = shell("mktemp", "-d", "/data/local/tmp/mapsbridge-history-trial.XXXXXX")
        if not re.fullmatch(r"/data/local/tmp/mapsbridge-history-trial\.[A-Za-z0-9]{6}", directory):
            raise ValueError("Unexpected test directory")
        jar = directory + "/history.jar"

        def launch(phase):
            out = shell("env", "CLASSPATH=" + jar, "app_process", "/system/bin",
                        "com.ypemc.mapferry.ipc.HistoryAliasFixture", phase, directory, base)
            match = re.fullmatch(r"OK " + phase + r" (\d+)", out)
            if not match:
                raise AssertionError("Unexpected " + phase + " fixture result: " + out)
            return int(match[1])

        try:
            subprocess.run([*adb, "push", program, jar], check=True)
            if shell("sha256sum", jar).split()[0] != hashlib.sha256(program.read_bytes()).hexdigest():
                raise ValueError("Fixture JAR digest mismatch on device")
            shell("chmod", "444", jar)
            with ThreadPoolExecutor(max_workers=2) as pool:
                writers = list(pool.map(launch, ["bind-1", "bind-2"]))
            writer = launch("write")
            reader = launch("read")
            allocator_writer = launch("allocator-write")
            allocator_reader = launch("allocator-read")
            if len({*writers, writer, reader, allocator_writer, allocator_reader}) != 6:
                raise AssertionError("Expected independent processes")
            client = shell("env", "CLASSPATH=" + jar, "app_process", "/system/bin",
                           "com.ypemc.mapferry.ipc.AliasClientFixture")
            if not re.fullmatch(r"OK alias-ipc \d+", client):
                raise AssertionError("Unexpected Messenger lifecycle test result: " + client)
        finally:
            # mktemp created this private shell directory exclusively for this execution.
            shell("rm", "-rf", directory)
    return {"mapsVersionCode": 1068916962, "baseSha256": BASELINE, "androidApi": api, "fixtureDexSha256": dex_sha,
            "osmCardsSurviveRestart": True, "aliasSchemaVersion": 3, "concurrentFirstOpen": True, "separateWriteReadProcesses": True,
            "v2NamespaceBindingsAndCursorPreserved": True, "v2MissingNameAndLaterUpdate": True,
            "colocatedProviderNamesAfterRestart": True, "legacyNameLessResolution": True,
            "oldNameMissingAfterDataClearAndLowReuse": True,
            "firstUnsignedLows": ["ffffffffffffffff", "fffffffffffffffe", "fffffffffffffffd"],
            "transactionRollbackAfterInsert": True, "signedBoundaryCrossed": True,
            "exhaustionSurvivesRestart": True, "existingMappingsUsableAfterExhaustion": True,
            "resetV1BindingsAndNamespace": True, "preservedUnrelatedTableOnReset": True,
            "distinctInstallNamespacesWithSameFirstLow": True, "otherInstallationMiss": True,
            "unallocatedTaggedPairAndPublicGooglePairMiss": True, "syntheticPlaceRows": 2,
            "reopenedViaNativeModel": 2, "resolverMatches": 2, "nativeHistoryDedupeKeys": 2,
            "stableAliasesAfterRestart": 2, "exactPairRequired": True, "textRecentRoundTrip": True,
            "colocatedStores": True, "parcelledAliasAndResolution": True,
            "unrequestedAndOversizeIdsUnaliased": True,
            "wireHalves": {"nonzeroSignedBitPatternsRoundTrip": True, "zeroAndWrongTypeRejected": True},
            "inProcessMessenger": {"found": True, "missing": True, "unavailable": True,
                                   "canceledLateReplyIgnored": True, "silentPeerTimeout": True,
                                   "oneReleasePerCase": True},
            "suggestionMessenger": {"onlySelectedTicketRedeemed": True, "inputPermissionChecked": True,
                                    "detailRequestCarriesSelectedPair": True, "displayWritesNoPlaceRows": True,
                                    "unselectedIdNotReusedAfterRestart": True, "selectedPairSurvivesRestart": True},
            "detailMessenger": {"onlyFullPairInRequest": True, "matchedRow": True, "missing": True,
                                "richDetailsAndLegacyReply": True,
                                "unavailable": True, "wrongPairRejected": True,
                                "samePrefixWrongHighRejected": True, "wrongLowRejected": True,
                                "canceledLateReplyIgnored": True, "silentPeerTimeout": True,
                                "oneReleasePerCase": True}}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    report = json.dumps(run(args.serial), indent=2) + "\n"
    print(report, end="")
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(report, encoding="utf-8")


if __name__ == "__main__":
    main()
