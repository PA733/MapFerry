#!/usr/bin/env python3
"""Run the production route transport on a deterministic JVM main loop with desktop Guava."""
import os
from pathlib import Path
import subprocess
import tempfile

from test_route_ipc import HERE, offline


def main():
    sdk = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    platform = sdk / "platforms" / ("android-" + offline.CONFIG["mapsCompileSdk"]) / "android.jar"
    guava = os.getenv("GUAVA_CLASSPATH")
    if not guava:
        if Path("/usr/share/java/guava.jar").is_file():
            guava = "/usr/share/java/guava.jar"
        else:
            cached = Path.home() / ".gradle/caches/modules-2/files-2.1/com.google.guava"
            jars = sorted((cached / "guava").glob("*-jre/*/*.jar"))
            failure = sorted((cached / "failureaccess").glob("*/*/*.jar"))
            if not jars or not failure:
                raise SystemExit("Set GUAVA_CLASSPATH to desktop Guava and its failureaccess dependency.")
            guava = os.pathsep.join(map(str, (jars[-1], failure[-1])))
    cp = os.pathsep.join((str(platform), guava))
    src = os.pathsep.join(map(str, (offline.MAIN / "java", offline.ROOT / "core/src/main/java")))
    mocks = HERE / "transport"
    with tempfile.TemporaryDirectory() as directory:
        compile_java = ["javac", "--release", "17", "-encoding", "UTF-8", "-d", directory]
        subprocess.run([*compile_java, "-cp", cp, "-sourcepath", src, mocks / "RouteTransportFixture.java",
                        mocks / "PlacePreviewFixture.java", mocks / "DrivePreviewFixture.java",
                        mocks / "DriveArrivalGuardFixture.java",
                        mocks / "RerouteOwnerFixture.java", HERE / "NavigationTrialArea.java",
                        HERE / "RouteRequestFixture.java"], check=True)
        # android.jar supplies signatures only. Give the host JVM runnable Android doubles.
        subprocess.run([*compile_java, "-cp", platform, mocks / "Log.java", mocks / "Looper.java",
                        mocks / "Measure.java", mocks / "MeasureFormat.java",
                        HERE.parent / "history/transport/Handler.java"], check=True)
        for fixture in ("RouteRequestFixture", "RouteTransportFixture", "PlacePreviewFixture", "DrivePreviewFixture",
                        "RerouteOwnerFixture", "DriveArrivalGuardFixture"):
            subprocess.run(["java", "-cp", os.pathsep.join((directory, cp)),
                            "cn.mapsbridge.hook." + fixture], check=True, timeout=30)


if __name__ == "__main__":
    main()
