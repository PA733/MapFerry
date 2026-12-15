"""Exercise APK splitting, renaming, and loss of a formerly ambiguous declaration."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
import zipfile

from device_scan import ROOT

HOOK = ROOT / "app/src/main/java/com/ypemc/mapferry/hook"
SDK = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
CONFIG = dict(line.split("=", 1) for line in (ROOT / "gradle.properties").read_text().splitlines() if "=" in line)
D8 = SDK / "build-tools" / CONFIG["mapsBuildTools"] / "d8"


@unittest.skipUnless(shutil.which("javac") and D8.is_file(), "requires JDK and configured Android build tools")
class DeviceScanTest(unittest.TestCase):
    def test_renamed_split_and_ambiguous_reference(self):
        with tempfile.TemporaryDirectory() as temp:
            work = Path(temp)
            tool = work / "tool"
            subprocess.run(["javac", "-d", tool, HOOK / "MapsDexDiscovery.java", HOOK / "DexUseSites.java",
                            Path(__file__).with_name("BuildDiscoveryBaseline.java")], check=True)
            command = ["java", "-cp", tool, "com.ypemc.mapferry.hook.BuildDiscoveryBaseline"]

            def apk(name, source):
                folder = work / name
                folder.mkdir()
                java = folder / "Sample.java"
                java.write_text(source)
                subprocess.run(["javac", "--release", "8", "-d", folder, java], check=True)
                subprocess.run([D8, "--min-api", "26", "--output", folder,
                                *sorted(folder.glob("*.class"))], check=True)
                path = work / (name + ".apk")
                with zipfile.ZipFile(path, "w") as out:
                    out.write(folder / "classes.dex", "classes.dex")
                return path

            old = apk("old", "class A { double p; double q; int get() { return (int) p + 12; } }"
                      " interface B { void old(); } interface C { void other(); }")
            new = apk("feature", "class N { double y; double z; int run() { return (int) z + 12; } }"
                      " interface M { void renamed(); }")
            base = work / "base.apk"
            with zipfile.ZipFile(base, "w") as out:
                out.writestr("resources.arsc", b"")
            contract = work / "inventory"
            contract.write_text("class.A\nclass.B\nfield.A#p\nmethod.A#get()\nmethod.B#old()\n")
            seed, report = work / "baseline", work / "report"
            subprocess.run([*command, "seed", contract, seed, old], check=True)
            subprocess.run([*command, "scan", seed, report, base, new], check=True)
            data = dict(line.replace("\\#", "#").split("=", 1) for line in report.read_text().splitlines()
                        if line and not line.startswith("#"))
            self.assertEqual(data["class.A"], "N")
            self.assertEqual(data["field.A#p"], "z")
            self.assertEqual(data["method.A#get()"], "run")
            self.assertNotIn("class.B", data)
            self.assertNotIn("method.B#old()", data)
            self.assertEqual(len(data["apkSha256"].split(",")), 2)
