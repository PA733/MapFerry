"""Resolve DEX resource literals to the names in each Maps APK set."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import zipfile

if __package__:
    from .dex import apk_paths
else:
    from dex import apk_paths


_RESOURCE = re.compile(r"^\s*resource (0x[0-9a-fA-F]{8}) (\S+/\S+)")


def _aapt2():
    binary = os.getenv("AAPT2") or shutil.which("aapt2")
    if binary:
        return binary
    sdk = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    config = Path(__file__).resolve().parents[2] / "gradle.properties"
    configured = re.search(r"^mapsBuildTools=(.+)$", config.read_text(), re.MULTILINE)
    if configured:
        binary = sdk / "build-tools" / configured[1].strip() / "aapt2"
        if binary.is_file():
            return str(binary)
    raise ValueError("set AAPT2 to the Android SDK Build Tools aapt2 executable")


def resource_names(paths):
    """Return resource ID -> type/name. Reject splits with conflicting names."""
    names = {}
    for apk in apk_paths(paths):
        with zipfile.ZipFile(apk) as archive:
            if "resources.arsc" not in archive.namelist():
                continue
        with subprocess.Popen([_aapt2(), "dump", "resources", "--no-values", apk],
                              stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                              text=True, encoding="utf-8") as command:
            for line in command.stdout:
                match = _RESOURCE.match(line)
                if match:
                    key = int(match[1], 16)
                    if names.setdefault(key, match[2]) != match[2]:
                        command.kill()
                        raise ValueError(f"conflicting resource {key:#x} in {apk.name}")
            if command.wait():
                raise ValueError(f"could not read resource table in {apk.name}")
    return names
