#!/usr/bin/env python3
"""Build an opt-in Maps test module and control its private experiment window."""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import tempfile
import time

HERE = Path(__file__).resolve().parent
DIR = "/data/user/0/com.google.android.apps.maps/no_backup"
BASE = DIR + "/mapsbridge-trial."


class TrialWindow:
    def __init__(self, serial, pid, digest, trial, feature_digest=None):
        self.adb = ["adb", "-s", serial, "shell", "-T"]
        self.nonce = None
        self.ready = f"ready:{digest}:{pid}:{trial}"
        if feature_digest is not None:
            self.ready += ":" + feature_digest
        self.check_ready()

    def command(self, command):
        return subprocess.check_output([*self.adb, f"su -c '{command}'"], text=True, timeout=30).strip()

    def check_ready(self):
        if self.command("cat " + BASE + "ready") != self.ready:
            raise ValueError("Test module is unavailable for this process/profile")

    def begin(self, phase):
        from observe import PHASES
        if phase not in PHASES:
            raise ValueError("Unknown control")
        self.nonce = secrets.token_hex(12)
        self.phase = phase
        self.signal("phase", f"{self.nonce} {phase}")
        deadline = time.monotonic() + 8
        while time.monotonic() < deadline:
            if self.read() is not None:
                return
            time.sleep(.2)
        self.stop()
        raise ValueError("Test process did not open the requested observation window")

    def signal(self, kind, value):
        self.command(f"cd {DIR} && echo {value} > mapsbridge-trial.next && "
                     "chown $(stat -c %u:%g .) mapsbridge-trial.next && chmod 600 mapsbridge-trial.next && "
                     f"restorecon mapsbridge-trial.next 2>/dev/null && mv mapsbridge-trial.next mapsbridge-trial.{kind}")

    def editor_action(self, submit=False):
        self.check_ready()
        nonce = secrets.token_hex(12)
        self.signal("submit" if submit else "input", nonce)
        receipt = "submitted" if submit else "typed"
        deadline = time.monotonic() + 8
        while time.monotonic() < deadline:
            response = self.command(f"if [ -f {BASE}{receipt} ]; then cat {BASE}{receipt}; fi")
            if response == nonce + " ok":
                return
            if response == nonce + " fail":
                break
            time.sleep(.2)
        raise ValueError("Maps' focused editor could not perform the requested test action")

    def read(self):
        response = self.command(f"if [ -f {BASE}trace ]; then cat {BASE}trace; fi")
        fields = dict(line.split("=", 1) for line in response.splitlines()
                      if "=" in line and not line.startswith("#"))
        if fields.pop("nonce", None) != self.nonce or fields.pop("phase", None) != self.phase:
            return None
        hits = {k[len("clickCandidate."):]: int(v) for k, v in fields.items() if k.startswith("clickCandidate.")}
        counts = {k: int(v) for k, v in fields.items() if not k.startswith("clickCandidate.") and v.isdigit()}
        return dict(counts, clickCandidates=hits)

    def stop(self):
        if self.nonce:
            self.command(f"rm -f {BASE}phase")
            self.nonce = None

    def end(self):
        try:
            self.check_ready()
            result = self.read()
            if result is None:
                raise ValueError("Test phase changed before its observations were collected")
            return result
        finally:
            self.stop()


FEATURE_ROLES = ("place_presenter_row", "place_row_payload", "place_payload_template",
                 "place_template_feature", "place_feature_parse", "place_feature_valid",
                 "place_feature_equals", "place_header_title", "place_header_model", "place_model_feature")


def feature_symbols(relations):
    from locate import java
    result = {}
    path = relations["chains"]["place_identity"]
    for role in FEATURE_ROLES:
        sig = relations["roles"][role]
        if sig not in path:
            raise ValueError("Unverified feature role " + role)
        owner, member = sig.split("->")
        if "(" not in member:
            name, ty = member.split(":")
            result[role] = dict(owner=java(owner), name=name, type=java(ty))
            continue
        name, suffix = member.split("(")
        params, returns = suffix.split(")")
        types = re.findall(r"\[*(?:L[^;]+;|[ZBSCIJFD])", params)
        if "".join(types) != params:
            raise ValueError("Invalid feature relation parameters")
        result[role] = dict(owner=java(owner), name=name, params=[java(t) for t in types],
                            returns=java(returns))
    return result


def build(args):
    from observe import select_symbols
    spec = importlib.util.spec_from_file_location("sdk_build", HERE.parent / "build-offline.py")
    sdk = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(sdk)
    output = args.output.resolve()
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        tmp = Path(temp)
        main = tmp / "main"
        shutil.copytree(sdk.MAIN, main)
        sdk.MAIN = main
        java = main / "java/com/ypemc/mapferry/hook/MapsTrialProbe.java"
        shutil.copyfile(HERE / java.name, java)
        entry = main / "resources/META-INF/xposed/java_init.list"
        # A diagnostic build must leave every native Maps search path intact.
        entry.write_text("com.ypemc.mapferry.hook.MapsTrialProbe\n")
        trial = main / "assets/trial"
        trial.mkdir()
        role_files = dict(args.relations or [])
        for vc, filename in args.profile:
            if not re.fullmatch(r"[1-9][0-9]{0,18}", vc):
                raise ValueError("Invalid Maps version code")
            raw = Path(filename).read_bytes()
            profile = json.loads(raw)
            symbols = select_symbols(profile)
            data = {"trial": args.trial, "versionCode": vc, "profileSha256": hashlib.sha256(raw).hexdigest(),
                    "apkSha256": ",".join(sorted(a["sha256"] for a in profile["target"]["apks"]))}
            if vc in role_files:
                evidence = Path(role_files[vc]).read_bytes()
                relations = json.loads(evidence)
                if sorted(relations["apk_sha256"]) != data["apkSha256"].split(","):
                    raise ValueError("Feature relations belong to another APK set")
                symbols.update(feature_symbols(relations))
                data["featureRelationsSha256"] = hashlib.sha256(evidence).hexdigest()
            for role, spec in symbols.items():
                if not spec.get("name"):
                    raise ValueError("LSPosed test build requires independently selected methods and fields")
                for key, value in spec.items():
                    if key == "params":
                        for i, ty in enumerate(value):
                            data[f"{role}.p{i}"] = ty
                    else:
                        data[f"{role}.{key}"] = value
            (trial / (vc + ".properties")).write_text("".join(f"{k}={v}\n" for k, v in data.items()))
        work = tmp / "build"
        work.mkdir()
        sdk.build(work, output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile", action="append", nargs=2, metavar=("VERSION", "JSON"), required=True)
    parser.add_argument("--relations", nargs=2, metavar=("VERSION", "JSON"), action="append",
                        help="optional independently resolved suggestion-to-header feature ID path")
    parser.add_argument("--trial", choices=("tower", "coffee"), default="tower")
    parser.add_argument("--output", type=Path, required=True)
    build(parser.parse_args())
