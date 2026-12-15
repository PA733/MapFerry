#!/usr/bin/env python3
"""Run the release search adapters on a virtual main looper with no network or device."""
import os
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
HOOK = ROOT / "app/src/main/java/com/ypemc/mapferry/hook"


def main():
    sdk = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    settings = dict(line.split("=", 1) for line in (ROOT / "gradle.properties").read_text().splitlines()
                    if "=" in line)
    android = sdk / "platforms" / ("android-" + settings["mapsCompileSdk"]) / "android.jar"
    with tempfile.TemporaryDirectory() as stage:
        folder = Path(stage)
        models = {
            "Activity": "package android.app; public class Activity {}",
            "Application": "package android.app; public class Application {}",
            "SystemClock": "package android.os; public class SystemClock { public static long uptimeMillis(){return Handler.now;} }",
            "View": """package android.view;
                public class View {
                    public interface OnAttachStateChangeListener {
                        void onViewAttachedToWindow(View v); void onViewDetachedFromWindow(View v);
                    }
                    public boolean shown = true;
                    private OnAttachStateChangeListener current;
                    public Object getContext() { return this; }
                    public boolean isShown() { return shown; }
                    public void addOnAttachStateChangeListener(OnAttachStateChangeListener l) { current = l; }
                    public void removeOnAttachStateChangeListener(OnAttachStateChangeListener l) {
                        if (current == l) current = null;
                    }
                    public void detach() { shown = false; if (current != null) current.onViewDetachedFromWindow(this); }
                }""",
            "TextView": """package android.widget;
                public class TextView extends android.view.View {
                    public String text;
                    public CharSequence getText() { return text; }
                }""",
            "PlaceAliasStore": """package com.ypemc.mapferry.ipc;
                public class PlaceAliasStore {
                    public static class Alias { public long high = 0xfff0000000000001L, low = -1; }
                    public static boolean hasAliasPrefix(long h) { return h >>> 52 == 0xfffL; }
                }""",
        }
        for name, body in models.items():
            (folder / (name + ".java")).write_text(body)
        files = [HERE.parent / "history/transport/Handler.java", HERE.parent / "routes/transport/Log.java",
                 HERE.parent / "routes/transport/Looper.java", *folder.glob("*.java")]
        files += [HOOK / (name + ".java") for name in ("NativeProto", "PaintTile", "PaintQueue", "OsmPaint", "OsmStyle", "OsmRecovery", "KeywordRequestShape", "HostSymbols",
                                                        "NativeQueryExecution", "NativePlaceResponse",
                                                        "NativeSuggestions", "NativeSuggestionsModel")]
        files += [HERE / "SearchClient.java", ROOT / "core/src/main/java/com/ypemc/mapferry/core/Coordinates.java"]
        files += [ROOT / "core/src/main/java/com/ypemc/mapferry/core" / (name + ".java")
                  for name in ("RoadTile", "RoadViewport", "MarkerWindow", "MainlandRegion", "MainlandBoundaryData", "PearlRiverBoundary",
                               "OsmPaths", "OsmVectorTile", "MvtReader", "PlaceDetails")]
        files.append(ROOT / "core/src/test/java/com/ypemc/mapferry/core/VectorFixture.java")
        tests = ["PaintTileTest", "PaintQueueTest", "OsmPaintTest", "KeywordRequestShapeTest", "QueryTransportFixture", "SuggestionTransportFixture"]
        files.extend(HERE / (test + ".java") for test in tests)
        subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp", android,
                        "-d", folder, *files], check=True)
        for test in tests:
            subprocess.run(["java", "-cp", os.pathsep.join(map(str, (folder, android))),
                            "com.ypemc.mapferry.hook." + test], check=True, timeout=30)


if __name__ == "__main__":
    main()
