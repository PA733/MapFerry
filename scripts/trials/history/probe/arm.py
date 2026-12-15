#!/usr/bin/env python3
"""Set a two-minute public-landmark observation window on the installed Maps history trial."""
import argparse
from pathlib import Path
import re
import secrets
import shlex
import subprocess

MAPS = "com.google.android.apps.maps"
MODULE = "com.ypemc.mapferry"
BASE = "c2fd696ae51797982cf053ca9c73033d77c721a87c2beec5f3e90fa2b87a6c6b"
DIRECTORY = "/data/user/0/com.google.android.apps.maps/no_backup"
CONTROL = DIRECTORY + "/mb-history-probe.phase"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("phase", choices=("capture", "select", "reopen", "stop"))
    parser.add_argument("target", nargs="?", choices=("tower", "place-a", "place-b"), default="tower")
    args = parser.parse_args()

    def shell(*words):
        return subprocess.check_output(["adb", "-s", args.serial, "shell", shlex.join(words)],
                                       text=True, timeout=30).strip()

    def root(command):
        return shell("su", "-c", command)

    def installed_base(package):
        paths = shell("pm", "path", "--user", "0", package).splitlines()
        bases = [p[8:] for p in paths if p.startswith("package:/data/app/") and p.endswith("/base.apk")]
        if len(bases) != 1:
            raise ValueError("Package unavailable for user 0: " + package)
        return bases[0]

    if shell("am", "get-current-user") != "0":
        raise ValueError("Fixture requires foreground Android user 0")
    installed_base(MODULE)
    maps_base = installed_base(MAPS)
    # Restrict to the active package, and ignore the second copy under Hidden system packages.
    module_info = shell("dumpsys", "package", MODULE)
    version = re.search(r"^\s*versionName=(\S+)", module_info, re.MULTILINE)
    config = Path(__file__).resolve().parents[4] / "gradle.properties"
    release = re.search(r"^mapsVersionName=(\S+)$", config.read_text(), re.MULTILINE).group(1)
    if not version or version[1] != release + "-transport-history-probe":
        raise ValueError("Install the --history-probe diagnostic APK first")
    if shell("sha256sum", maps_base).split()[0] != BASE:
        raise ValueError("History probe requires the verified Maps 26.49 base APK")

    if args.phase == "stop":
        root("rm -f " + CONTROL)
        return
    expected_uid = re.search(r"^package:com\.google\.android\.apps\.maps uid:(\d+)$",
                             shell("pm", "list", "packages", "-U", "--user", "0", MAPS), re.MULTILINE)
    owner = root("stat -c %u:%g " + DIRECTORY)
    label = root("ls -dZ " + DIRECTORY).split()[0]
    if (not expected_uid or owner != f"{expected_uid[1]}:{expected_uid[1]}" or
            not re.fullmatch(r"u:object_r:app_data_file:s0(?::[c0-9,]+)?", label)):
        raise ValueError("Unexpected owner or SELinux context for Maps private directory")
    command = shlex.quote(f"{secrets.token_hex(16)} {args.phase} {args.target}")
    root("set -eu; umask 077; "
         f"tmp=$(mktemp {CONTROL}.XXXXXXXX); trap 'rm -f \"$tmp\"' EXIT; "
         f"printf '%s\\n' {command} > \"$tmp\"; chown {owner} \"$tmp\"; chmod 600 \"$tmp\"; "
         f"chcon {label} \"$tmp\"; mv -f \"$tmp\" {CONTROL}")
    print(f"Armed {args.phase} {args.target} for 120 seconds")


if __name__ == "__main__":
    main()
