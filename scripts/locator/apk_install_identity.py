#!/usr/bin/env python3
"""Pair exact APK SHA-256s with bounded installed-APK identifiers for a verified profile."""
from pathlib import Path
import re
import subprocess
import tempfile


def read_install_identities(paths):
    paths = list(paths)
    here = Path(__file__).resolve().parent
    helper = here.parents[1] / "app/src/main/java/com/ypemc/mapferry/hook/ApkInstallIdentity.java"
    with tempfile.TemporaryDirectory() as temp:
        subprocess.run(["javac", "-d", temp, helper, here / "ReadApkInstallIdentity.java"], check=True)
        lines = subprocess.run(["java", "-XX:-UsePerfData", "-cp", temp,
                                "com.ypemc.mapferry.hook.ReadApkInstallIdentity", *paths],
                               text=True, stdout=subprocess.PIPE, check=True).stdout.splitlines()
    identities = {}
    for line in lines:
        match = re.fullmatch(r"([0-9a-f]{64})\t(-|[1-9][0-9]*:[0-9a-f]{64})", line)
        if not match or match[1] in identities:
            raise ValueError("Malformed or duplicate APK identity")
        identities[match[1]] = None if match[2] == "-" else match[2]
    if len(identities) != len(paths):
        raise ValueError("Incomplete APK identity set")
    return identities


if __name__ == "__main__":
    import argparse
    import json

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", nargs="+", type=Path)
    print(json.dumps(read_install_identities(parser.parse_args().apk), sort_keys=True))
