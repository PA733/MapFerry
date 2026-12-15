#!/usr/bin/env python3
"""Build a standalone A/B probe from a clean candidate source tree. No device access."""
import argparse
import hashlib
import importlib.util
from pathlib import Path
import shutil
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from probe_titles import add_titles_option, write_probe_titles


def once(text, old, new):
    if text.count(old) != 1:
        raise ValueError("Selected-pin probe source anchor changed: " + old.splitlines()[0])
    return text.replace(old, new)


def apply_probe(main, public_titles_file=None):
    java = main / "java/com/ypemc/mapferry/hook"
    write_probe_titles(java, public_titles_file)
    shutil.copyfile(HERE / "SelectedPinProbe.java", java / "SelectedPinProbe.java")
    fix = java / "NativeSelectedPin.java"
    fix.write_text(once(fix.read_text(), "        if (!active.getBoolean(sheet)) return false;",
                        "        if (!SelectedPinProbe.FIX || !active.getBoolean(sheet)) return false;"))
    renderer = java / "NativeResultPins.java"
    anchor = "        pins.geometry = new NativeMapCoordinates(symbols, pins::mapModeChanged);"
    source = once(renderer.read_text(), anchor, anchor + """
        try {
            SelectedPinProbe.install(hooks, symbols, pins.geometry);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            Log.i("MapsBridgePinAB", "probe-unavailable " + failure.getClass().getSimpleName());
        }""")
    anchor = "            Object result = projected == rows ? chain.proceed() : chain.proceed(new Object[]{projected});"
    source = once(source, anchor, """            Map<Object, Object> previous = SelectedPinProbe.begin();
            Map<Object, Object> captured;
            Object result;
            try {
                result = projected == rows ? chain.proceed() : chain.proceed(new Object[]{projected});
            } finally {
                captured = SelectedPinProbe.end(previous);
            }
            try {
                Object renderer = controller.get(layer);
                SelectedPinProbe.shown(captured, map.get(renderer), model, originals(rows), projected,
                        (List<?>) handles.get(renderer));
            } catch (ReflectiveOperationException | RuntimeException ignored) {}""")
    renderer.write_text(source)


def build(root, output, public_titles_file=None):
    script = root / "scripts/build-offline.py"
    spec = importlib.util.spec_from_file_location("pin_fixture_offline", script)
    offline = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(offline)
    if offline.CONFIG["mapsXposedVersion"] != "102.0.0":
        raise ValueError("Expected the candidate tree's API 102 build")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        work = Path(temp)
        main = work / "main"
        shutil.copytree(offline.MAIN, main)
        apply_probe(main, public_titles_file)
        offline.MAIN = main
        stage = work / "build"
        stage.mkdir()
        offline.build(stage, output)
    print("probe sha256=" + hashlib.sha256(output.read_bytes()).hexdigest())


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--source-root", type=Path, required=True)
    cli.add_argument("--output", type=Path, required=True)
    add_titles_option(cli)
    args = cli.parse_args()
    build(args.source_root.resolve(), args.output.resolve(), args.public_titles_file)
