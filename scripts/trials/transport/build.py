#!/usr/bin/env python3
"""Build an isolated API 102 transport experiment using the normal SDK builder and debug identity."""
import argparse
import importlib.util
import json
import re
from pathlib import Path
import shutil
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from probe_titles import add_titles_option, write_probe_titles


def replace_once(source, old, new):
    if source.count(old) != 1:
        raise ValueError("Review transport overlay for changed source: " + old[:80])
    return source.replace(old, new)


def add_transport_policy(main):
    """Augment the copied profile with the exact backend policy members from its DEX."""
    reference = json.loads((HERE / "bindings/1068916962.json").read_text())

    def member(value):
        owner, _, name = value.partition(";->")
        return owner[1:].replace("/", "."), name

    for path in (main / "assets/locator/verified").glob("*.json"):
        report = HERE / "bindings" / path.name
        if not report.is_file():
            path.unlink()  # Only in the temporary build. No transport proof for this version.
            continue
        target = json.loads(report.read_text())
        profile = json.loads(path.read_text())
        if target["apkSha256"] != profile["apkSha256"] or member(target["standardStart"])[0] != profile["classes"]["awnt"]:
            raise ValueError("Mismatched Maps transport evidence")
        roles = ("modeField", "stoppedField", "listenerField", "onlineGateField", "onlineGateMethod",
                 "presentationActivity", "primarySlot", "primaryFragment", "loadingRequestRef", "heldRequestValue")
        for role in roles:
            owner, ref = member(reference[role])
            actual, resolved = member(target[role])
            if profile["classes"].setdefault(owner, actual) != actual:
                raise ValueError("Conflicting transport class mapping")
            if "(" in ref:
                name, args = ref.split("(", 1)
                descriptors = args.split(")")[0]
                params = re.findall(r"L([^;]+);", descriptors)
                if "".join("L" + t + ";" for t in params) != descriptors:
                    raise ValueError("Unexpected transport method signature")
                key = owner + "#" + name + "(" + ",".join(t.replace("/", ".") for t in params) + ")"
                profile["methods"][key] = resolved.split("(")[0]
            else:
                profile["fields"][owner + "#" + ref.split(":")[0]] = resolved.split(":")[0]
        path.write_text(json.dumps(profile, indent=2, sort_keys=True) + "\n")


def guard_native_ownership(entry, ipc):
    # Both the asynchronous location wait and Messenger's later service connection /
    # optional center exchange may outlive the request. Hold the owner lock for dispatch.
    for name in ("query", "waitingQuery"):
        call = "search(" + name + ", center)"
        entry = replace_once(entry, "\n                " + call + ";\n",
                             "\n                completion.whileCurrent(() -> " + call + ");\n")
    anchor = "        @Override public void onResults(String searched"
    entry = replace_once(entry, anchor,
            "        @Override public void whileCurrent(Runnable send) { completion.whileCurrent(send); }\n\n" + anchor)

    client = ipc.read_text()
    anchor = "    public interface Listener {"
    client = replace_once(client, anchor,
            anchor + "\n        default void whileCurrent(Runnable send) { send.run(); }")
    anchor = "    private void send(int kind, boolean sendCenter) {"
    client = replace_once(client, anchor, anchor
            + "\n        listener.whileCurrent(() -> sendCurrent(kind, sendCenter));\n    }\n"
            + "\n    private void sendCurrent(int kind, boolean sendCenter) {")
    ipc.write_text(client)
    return entry


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--native-renderer", action="store_true",
                        help="keep Maps' own presentation of the response, with no pin or place-card hooks")
    parser.add_argument("--frame-results", action="store_true",
                        help="include the result viewport in the native-renderer comparison")
    parser.add_argument("--exercise", action="store_true",
                        help="add module-private service error/delay test controls")
    parser.add_argument("--history-probe", action="store_true",
                        help="observe the public Canton Tower ID on the verified 26.49 build")
    add_titles_option(parser)
    parser.add_argument("--detail-transport", choices=("receive-only", "issue-aliases"),
                        help="build the 26.49 detail adapter; issue-aliases also puts local IDs on Maps results")
    parser.add_argument("--fixture-pois", type=int, metavar="ANDROID_USER_SERIAL",
                        help="use fixed POI search and detail responses only in the designated secondary Android user")
    args = parser.parse_args()
    if args.public_titles_file and not args.history_probe:
        parser.error("--public-titles-file requires --history-probe")
    if args.history_probe and (args.exercise or args.native_renderer or args.detail_transport):
        parser.error("--history-probe needs the normal presentation and supplier response")
    if args.detail_transport and args.exercise:
        parser.error("--detail-transport needs the normal supplier response")
    if args.fixture_pois is not None and (args.fixture_pois <= 0 or args.detail_transport != "issue-aliases"):
        parser.error("--fixture-pois requires a positive user serial and --detail-transport issue-aliases")
    if args.frame_results and not args.native_renderer:
        parser.error("--frame-results applies to the native-renderer comparison")
    spec = importlib.util.spec_from_file_location("offline", HERE.parents[1] / "build-offline.py")
    sdk = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(sdk)
    variant = "-transport-native" if args.native_renderer else "-transport"
    sdk.CONFIG["mapsVersionName"] += variant + ("-exercise" if args.exercise else "")
    if args.history_probe:
        sdk.CONFIG["mapsVersionName"] += "-history-probe"
    if args.detail_transport:
        sdk.CONFIG["mapsVersionName"] += "-details-" + args.detail_transport
    if args.fixture_pois is not None:
        sdk.CONFIG["mapsVersionName"] += "-fixture-pois-u" + str(args.fixture_pois)
    if args.frame_results:
        sdk.CONFIG["mapsVersionName"] += "-viewport"
    output = args.output.resolve()
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        work = Path(temp)
        copied = work / "main"
        shutil.copytree(sdk.MAIN, copied)
        sdk.MAIN = copied
        add_transport_policy(copied)
        hook = copied / "java/cn/mapsbridge/hook"
        for source in ("NativeQueryExecution.java", "KeywordRequestShape.java"):
            shutil.copyfile(HERE / source, hook / source)
        # All input suggestion hooks are omitted. Optional presentation hooks for
        # already-delivered provider rows are a separate, explicitly comparable build.
        entry = hook / "MapsSearchEntry.java"
        code = entry.read_text()
        # Keep the production detail APK check while omitting the unrelated route hooks.
        code = replace_once(code, "                if (verifiedReferenceApk) installRoutes(host);\n", "")
        start = '            try {\n                pins = NativeResultPins.install' if args.native_renderer else (
                '            try {\n                suggestions = NativeSuggestions.install')
        end = '            execution = query;'
        if code.count(start) != 1 or code.count(end) != 1:
            raise ValueError("Review adapter installation for this version of MapsSearchEntry")
        left = code.index(start)
        right = code.index(end, left)
        code = code[:left] + code[right:]
        # The conversion does not depend on the editor resource or suggestions schema.
        gate = ('            editorId = activity.getResources().getIdentifier("search_omnibox_edit_text", "id", MAPS);\n'
                '            if (editorId == 0) return;\n')
        if code.count(gate) != 1:
            raise ValueError("Review host editor gate")
        code = guard_native_ownership(code.replace(gate, ""), copied / "java/cn/mapsbridge/ipc/SearchClient.java")
        if args.native_renderer and not args.frame_results:
            code = replace_once(code, "int viewportWidth = pins != null && pins.awaitingMapMode(owner) ? 0 : width;",
                                "int viewportWidth = 0; // The pure trial observes no map mode; let Maps select the viewport.")
        entry.write_text(code)
        if args.history_probe:
            write_probe_titles(hook, args.public_titles_file)
            probe_dir = HERE.parent / "history/probe"
            probe_spec = importlib.util.spec_from_file_location("history_probe", probe_dir / "overlay.py")
            probe = importlib.util.module_from_spec(probe_spec)
            probe_spec.loader.exec_module(probe)
            probe.install(hook, replace_once)
        if args.detail_transport != "issue-aliases":
            code = replace_once(entry.read_text(),
                    "            if (detailTransport != null) client.searchWithAliases(query, center);\n            else client.search(query, center);",
                    "            client.search(query, center);")
            if args.detail_transport is None:
                code = replace_once(code, "            if (verifiedReferenceApk && symbols.isReferenceBuild()) installDetails(activity, symbols);", "")
            entry.write_text(code)
        if args.fixture_pois is not None:
            detail_path = HERE.parent / "history/live/detail_overlay.py"
            detail_spec = importlib.util.spec_from_file_location("detail_overlay", detail_path)
            details = importlib.util.module_from_spec(detail_spec)
            detail_spec.loader.exec_module(details)
            fixture_path = HERE.parent / "history/live/fixture_pois_overlay.py"
            fixture_spec = importlib.util.spec_from_file_location("fixture_pois_overlay", fixture_path)
            fixture = importlib.util.module_from_spec(fixture_spec)
            fixture_spec.loader.exec_module(fixture)
            fixture.install(copied, replace_once, user_serial=args.fixture_pois)
            details.install_fixture_host(hook, replace_once)
        preflight = hook / "HostProjectionCheck.java"
        preflight.write_text(replace_once(preflight.read_text(), "        verifySuggestions(symbols, sample);", ""))
        if args.exercise:
            from service_fixture import install
            install(copied)
        out = work / "build"
        out.mkdir()
        sdk.build(out, output)
    print(output)


if __name__ == "__main__":
    main()
