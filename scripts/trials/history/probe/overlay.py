"""Add the opt-in public-landmark history experiment to a temporary module build."""
from pathlib import Path
import shutil


def install(hook, replace_once):
    here = Path(__file__).parent
    for name in ("HistoryProbe.java", "HistoryProbeFixture.java"):
        shutil.copyfile(here / name, hook / name)
    entry = hook / "MapsSearchEntry.java"
    code = entry.read_text()
    code = replace_once(code, "    private NativePlaceResponse responses;",
                        "    private NativePlaceResponse responses;\n    private boolean historyProbeReady;")
    code = replace_once(code, "            hooks.activate();",
                        "            hooks.activate();\n"
                        "            historyProbeReady = HistoryProbeFixture.install(this, symbols, activity);")
    anchor = "                response = responses.build(searched, rows, viewportWidth, height, roadCoordinates);"
    code = replace_once(code, anchor, """                response = historyProbeReady
                        ? HistoryProbeFixture.build(responses, searched, rows, viewportWidth, height, roadCoordinates)
                        : responses.build(searched, rows, viewportWidth, height, roadCoordinates);""")
    entry.write_text(code)

    projection = hook / "NativePlaceResponse.java"
    code = projection.read_text()
    signature = """    Object build(String keyword, List<SearchClient.Result> places, int width, int height,
                 boolean roadCoordinates) throws ReflectiveOperationException {"""
    code = replace_once(code, signature, signature + """
        return build(keyword, places, width, height, roadCoordinates, null);
    }

    Object build(String keyword, List<SearchClient.Result> places, int width, int height,
                 boolean roadCoordinates, String publicFeature) throws ReflectiveOperationException {""")
    coordinate_key = "                identifier.text(5, key); // ccnl.g: normalized coordinate-only lookup"
    code = replace_once(code, coordinate_key,
                        "                if (publicFeature != null) identifier.text(1, publicFeature);\n"
                        "                else identifier.text(5, key);")
    projection.write_text(code)
