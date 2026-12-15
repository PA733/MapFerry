#!/usr/bin/env python3
"""Run the production route transport on a deterministic JVM main loop with a simulated native directions callback."""
import os
from pathlib import Path
import subprocess
import tempfile

from test_route_ipc import HERE, offline


def main():
    sdk = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    platform = sdk / "platforms" / ("android-" + offline.CONFIG["mapsCompileSdk"]) / "android.jar"
    cp = str(platform)
    src = os.pathsep.join(map(str, (offline.MAIN / "java", offline.ROOT / "core/src/main/java")))
    mocks = HERE / "transport"
    with tempfile.TemporaryDirectory() as directory:
        compile_java = ["javac", "--release", "17", "-encoding", "UTF-8", "-d", directory]
        subprocess.run([*compile_java, "-cp", cp, "-sourcepath", src, mocks / "RouteTransportFixture.java",
                        mocks / "TransitStopPositionsFixture.java", HERE.parent / "tiles/BasemapTripTest.java",
                        mocks / "DriveArrivalGuardFixture.java",
                        mocks / "RerouteOwnerFixture.java", HERE / "RerouteObservation.java",
                        HERE / "NavigationTrialArea.java",
                        HERE / "RouteRequestFixture.java"], check=True)
        # android.jar supplies signatures only. Give the host JVM runnable Android doubles.
        subprocess.run([*compile_java, "-cp", platform, mocks / "Log.java", mocks / "Looper.java",
                        mocks / "Measure.java", mocks / "MeasureFormat.java",
                        HERE.parent / "history/transport/Handler.java", HERE.parent / "tiles/Activity.java"], check=True)
        for fixture in ("RouteRequestFixture", "TransitStopPositionsFixture", "RouteTransportFixture",
                        "RerouteOwnerFixture", "DriveArrivalGuardFixture", "BasemapTripTest"):
            subprocess.run(["java", "-cp", os.pathsep.join((directory, cp)),
                            "com.ypemc.mapferry.hook." + fixture], check=True, timeout=30)


if __name__ == "__main__":
    main()
