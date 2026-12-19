#!/usr/bin/env python3
"""Collect five Maps search-control experiments against a byte-identified installation."""
import argparse
import collections
from contextlib import ExitStack
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import time

if __package__:
    from .search_contract import RECENT, RECENT_POINT
else:
    from search_contract import RECENT, RECENT_POINT

PACKAGE = "com.google.android.apps.maps"
PHASES = ("pause", "keyboard", "recent", "fill", "place")
METHODS = {
    "edit": ("aymz#e(java.lang.String,int)", "void"),
    "render": ("aymz#d(ayod)", "void"),
    "suggestionClick": ("aysq#f(bdor)", "void"),
    "submit": ("aymz#b(ayps,bdor)", "void"),
    "recentClick": ("ayyp#n(bdor)", "void"),
    "dispatch": (RECENT, "void"),
    "execute": ("awnr#e(awmp)", "void"),
    "proto": ("awmp#d()", "crbo"),
    "callback": ("awnr#c(crbs,io.grpc.Status$Code,boolean)", "void"),
    "consume": ("awmp#f(crbs,android.app.Application,axlv)", "void"),
}
FIELDS = {
    "dispatcher": ("ayyp#i", "ayqz"), "activeRequest": ("awnr#k", "awmp"),
    "requestOrigin": ("crbo#w", "cjbm"), "requestText": ("crbo#e", "java.lang.String"),
    "responseRows": ("crbs#d", "java.util.List"),
}


def scan_profile(raw):
    # MapsDexDiscovery emits ASCII keys and values with Java Properties.store;
    # the only escaped character in a symbol key is its member separator.
    data = {}
    for line in raw.decode("ascii").splitlines():
        if line.startswith(("#", "!")) or not line.strip():
            continue
        key, sep, value = line.partition("=")
        key = key.replace("\\#", "#")
        if not sep or key in data:
            raise ValueError("Malformed or repeated scanner property")
        data[key] = value
    hashes = data.get("apkSha256", "").split(",")
    if not hashes or any(not re.fullmatch(r"[0-9a-f]{64}", h) for h in hashes):
        raise ValueError("Scanner report lacks a complete APK identity")
    result = {"schema": 1, "source": "moduleScanner", "target": {"apks": [{"sha256": h} for h in sorted(hashes)]},
              "versionCode": int(data["versionCode"]) if "versionCode" in data else None}
    for section, prefix in (("classes", "class."), ("methods", "method."), ("fields", "field.")):
        result[section] = {key[len(prefix):]: value for key, value in data.items()
                           if key.startswith(prefix) and data.get("count." + key) == "1"}
    return result


def select_symbols(profile, relations=None):
    if profile["schema"] != 1:
        raise ValueError("Unsupported candidate profile")

    def mapped(t):
        if t.startswith(("java.", "android.")) or t in ("void", "int", "boolean"):
            return t
        return profile["classes"][t]

    result = {}
    for role, (key, ret) in METHODS.items():
        if role == "dispatch" and RECENT_POINT in profile["methods"]:
            if RECENT in profile["methods"]:
                raise ValueError("Conflicting recent text dispatch signatures")
            key = RECENT_POINT
        owner, params = key.split("#")[0], key.split("(")[1][:-1]
        types = [mapped(t) for t in params.split(",") if t]
        name = profile["methods"].get(key)
        spec = {"owner": mapped(owner), "params": types, "returns": mapped(ret)}
        if name is None:
            choices = profile.get("unresolved", {}).get("methods " + key, {})
            names = choices.get("candidates", [])
            if role == "suggestionClick" and profile.get("source") == "moduleScanner":
                # Restrict observation to the resolved presenter and the one exact
                # parameter/return signature. Runtime controls choose its click member.
                result[role] = dict(spec, name=None, enumeratePresenter=True)
                continue
            if not names or len(names) != choices.get("count") or len(names) > 8:
                raise ValueError(f"Cannot narrow {key} to a bounded set")
            if role == "execute" and relations:
                prefix = "L" + spec["owner"].replace(".", "/") + ";->"
                suffix = "(L" + types[0].replace(".", "/") + ";)V"
                declared = relations.get("roles", {}).get("execute")
                selected = [n for n in names if prefix + n + suffix == declared and
                            declared in relations.get("chains", {}).get("delivery", [])]
                if len(selected) == 1:
                    name = selected[0]
            elif role == "suggestionClick":
                spec["alternatives"] = names
            if name is None and "alternatives" not in spec:
                raise ValueError(f"Unresolved observation role {key}")
        result[role] = dict(spec, name=name)
    for role, (key, t) in FIELDS.items():
        result[role] = {"owner": mapped(key.split("#")[0]), "name": profile["fields"][key],
                        "type": mapped(t)}
    return result


def observe_passed(phase, ui, t):
    if ui.get("passed") is not True or t["faults"]:
        return False
    if phase in ("keyboard", "recent"):
        if (t["executions"], t["keywordExecutions"], t["linkedCallbacks"],
            t.get("consumedResponses")) != (1, 1, 1, 1):
            return False
        if t.get("nullResponses") != 0 or t.get("callbackError") != 0:
            return False
        if phase == "keyboard":
            return t["keyboardSubmits"] > 0 and t["recentDispatches"] == 0
        return (t["linkedRecentCallbacks"] == 1 and t["recentDispatches"] == 1
                and t["keyboardSubmits"] == 0)
    if t["recentDispatches"] or t["keyboardSubmits"] or t["keywordExecutions"]:
        return False
    if phase == "pause":
        return t["executions"] == 0 and t["keywordEdits"] > 0 and t["suggestionRenders"] > 0
    if phase == "fill":
        return t["executions"] == 0
    if phase == "place":
        return t["suggestionClicks"] > 0
    raise ValueError("Unknown control")


def installed(serial):
    def shell(*args):
        return subprocess.check_output(["adb", "-s", serial, "shell", *args],
                                       timeout=60, text=True)
    entries = shell("pm", "path", PACKAGE).splitlines()
    if not entries or not all(re.fullmatch(r"package:/[\w.~+=/@-]+\.apk", x) for x in entries):
        raise ValueError("Cannot identify the installed Maps APK set")
    paths = [x[len("package:"):] for x in entries]
    hashes = [line.split()[0] for line in shell("sha256sum", *paths).splitlines()]
    if len(hashes) != len(paths) or not all(re.fullmatch("[0-9a-f]{64}", h) for h in hashes):
        raise ValueError("APK digest read failed")
    info = shell("dumpsys", "package", PACKAGE)
    # dumpsys also lists the disabled system copy under Hidden system packages.
    match = re.search(r"^\s*versionCode=(\d+)\b", info, flags=re.MULTILINE)
    if not match:
        raise ValueError("Cannot establish installed version")
    return int(match.group(1)), collections.Counter(hashes)


def save(path, report):
    temp = path.with_name(path.name + ".tmp")
    temp.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    temp.replace(path)


def run(args):
    from probe_ui import DeviceUI, ProbeUIError

    scan_bytes = args.scan.read_bytes() if args.scan else None
    scan = scan_profile(scan_bytes) if args.scan else None
    profile_bytes = args.profile.read_bytes() if args.profile else scan_bytes
    profile = json.loads(profile_bytes) if args.profile else scan
    version, hashes = installed(args.serial)
    if hashes != collections.Counter(a["sha256"] for a in profile["target"]["apks"]):
        raise ValueError("The installed Maps APK set differs from the candidate profile")
    relations = None
    relations_hash = None
    if args.relations:
        raw = args.relations.read_bytes()
        relations = json.loads(raw)
        if collections.Counter(relations.get("apk_sha256", [])) != hashes:
            raise ValueError("Relationship report identifies a different Maps installation")
        relations_hash = hashlib.sha256(raw).hexdigest()
    symbols = select_symbols(profile, relations)
    expected_click = None
    if scan is not None:
        if hashes != collections.Counter(a["sha256"] for a in scan["target"]["apks"]):
            raise ValueError("The module scanner observed another APK set")
        if scan["versionCode"] not in (None, version):
            raise ValueError("The module scanner observed another Maps version")
        scanned = select_symbols(scan)
        for role, point in scanned.items():
            expected = symbols[role]
            if point.get("enumeratePresenter") and expected.get("name"):
                expected_click = expected["name"]
                expected = dict(expected, name=None, enumeratePresenter=True)
            if point != expected:
                raise ValueError(f"Module and offline scanner disagree on {role}")
        symbols = scanned
    if not args.spawn:
        pid = subprocess.check_output(["adb", "-s", args.serial, "shell", "pidof", PACKAGE],
                                      timeout=10, text=True).strip()
        if not pid.isdigit():
            raise ValueError("Open Maps in the foreground first")
    query = {"tower": "广州塔", "coffee": "星巴克"}[args.trial]
    report = {"schema": 1, "keyword": query, "profileSha256": hashlib.sha256(profile_bytes).hexdigest(),
              "target": profile["target"], "versionCode": version, "phases": {}, "passed": False}
    if scan_bytes is not None:
        report["scanSha256"] = hashlib.sha256(scan_bytes).hexdigest()
    if relations_hash:
        report["relationsSha256"] = relations_hash
    feature_digest = None
    if args.lsposed and relations and "place_identity" in relations.get("chains", {}):
        feature_digest = relations_hash
        report["featureRelationsSha256"] = feature_digest
    ui = DeviceUI(args.serial, interactive=args.interactive, query=query)
    with ExitStack() as cleanup:
        if args.lsposed:
            from lsposed_trial import TrialWindow
            if not args.profile:
                raise ValueError("Provide the static JSON used to build the test module")
            rpc = TrialWindow(args.serial, pid, report["profileSha256"], args.trial, feature_digest)
            cleanup.callback(rpc.stop)
            ui.type_landmark = rpc.editor_action
            ui.submit_landmark = lambda: rpc.editor_action(submit=True)
            report["backend"] = "lsposed-test"
            begin = rpc.begin
        else:
            from importlib.resources import files
            import frida
            report["backend"] = "frida"
            device = frida.get_device(args.serial, timeout=10)
            bridge = files("frida_tools").joinpath("bridges/java.js").read_text(encoding="utf-8")
            observer = Path(__file__).with_name("observe.js").read_text()
            source = bridge + "\nconst Java = bridge;\n" + observer
            if args.spawn:
                pid = device.spawn([PACKAGE])
            try:
                session = device.attach(int(pid))
                cleanup.callback(session.detach)
                script = session.create_script(source)
                script.load()
            finally:
                if args.spawn:
                    device.resume(int(pid))
            rpc = script.exports_sync
            click_names = rpc.install(symbols, not args.spawn, query)
            if expected_click and expected_click not in click_names:
                raise ValueError("Mapped click is absent from the installed presenter")
            begin = lambda phase: rpc.begin()
        for phase in PHASES:
            outcome = {"passed": False, "keyword": query}
            report["phases"][phase] = outcome
            save(args.output, report)
            try:
                ui.prepare(phase)
                before = ui.before(phase)
                begin(phase)
                try:
                    ui.act(phase)
                    # Include the host's three-second submit association window.
                    time.sleep(3.1)
                    outcome["ui"] = ui.after(phase, before)
                finally:
                    outcome["trace"] = rpc.end()
                if phase == "place" and feature_digest:
                    from probe_ui import confirm_feature_identity
                    if confirm_feature_identity(outcome["ui"], outcome["trace"]):
                        outcome["ui"].update(nativePlaceIdentityConfirmed=True,
                                             featureIdentityConfirmed=True, passed=True)
                outcome["passed"] = observe_passed(phase, outcome["ui"], outcome["trace"])
            except (ValueError, RuntimeError, OSError, subprocess.SubprocessError) as exc:
                # Never persist stderr, UI hierarchy, input strings or Frida object dumps.
                outcome["error"] = type(exc).__name__
                if isinstance(exc, ProbeUIError):
                    # ProbeUIError contains fixed UI instructions and public test names only.
                    outcome["reason"] = str(exc)
                print(f"{phase} unavailable ({outcome.get('reason', type(exc).__name__)})",
                      file=sys.stderr, flush=True)
            save(args.output, report)
            print(f"{phase}: {'pass' if outcome['passed'] else 'incomplete/failed'}", flush=True)
    if installed(args.serial) != (version, hashes):
        raise ValueError("Maps changed during observation")
    if symbols["suggestionClick"].get("name") is None:
        # A single positive hit can also be a shared presenter entry. Require it
        # to disappear in every other observed control before selecting the method.
        def hits(phase):
            item = report["phases"][phase]
            if not item.get("ui", {}).get("passed") or item.get("trace", {}).get("faults") != 0:
                return None
            return set(item["trace"]["clickCandidates"])
        controls = [hits(p) for p in PHASES if p != "place"]
        selected = hits("place")
        if selected is None or None in controls:
            selected = set()
        else:
            selected = selected.difference(*controls)
        report["suggestionClickCandidates"] = sorted(selected)
        # An independently selected static member can have a traversed helper
        # in the same phase. Keep every hit and identify which evidence chose it.
        if expected_click:
            report["staticSuggestionClick"] = expected_click
        report["phases"]["place"]["passed"] &= (expected_click in selected if expected_click
                                                else len(selected) == 1)
    report["passed"] = all(report["phases"][p]["passed"] for p in PHASES)
    save(args.output, report)
    return report["passed"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--profile", type=Path, help="offline locator JSON profile")
    parser.add_argument("--scan", type=Path,
                        help="module scanner properties, optionally cross-checked with --profile")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--relations", type=Path,
                        help="independent DEX paths for resolving an ambiguous execution candidate")
    parser.add_argument("--trial", choices=("tower", "coffee"), default="tower")
    backend = parser.add_mutually_exclusive_group()
    backend.add_argument("--spawn", action="store_true", help="restart Maps under the Frida observer")
    backend.add_argument("--lsposed", action="store_true", help="use the installed LSPosed trial build")
    parser.add_argument("--interactive", action="store_true",
                        help="prompt for screen actions that cannot be identified uniquely")
    args = parser.parse_args()
    if not args.scan and not args.profile:
        parser.error("Supply --scan or --profile")
    if args.output.resolve() in {p.resolve() for p in (args.profile, args.relations, args.scan) if p}:
        parser.error("Use a separate file for the observation report")
    try:
        success = run(args)
    except (ValueError, KeyError, OSError, subprocess.SubprocessError, ImportError) as exc:
        sys.exit(f"Observation unavailable: {exc}")
    sys.exit(0 if success else 1)


if __name__ == "__main__":
    main()
