#!/usr/bin/env python3
"""Regenerate the Android scanner's baseline, or run the Android scanner on archived Maps APKs."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BASELINE = ROOT / "app/src/main/assets/locator/baseline.bin"
src = ROOT / "app/src/main/java/com/ypemc/mapferry/hook/MapsDexDiscovery.java"

def run():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("seed", "scan"))
    parser.add_argument("output", type=Path, help="fingerprints for seed, candidate properties for scan")
    parser.add_argument("apks", nargs="+", type=Path, help="Maps base APK and any installed split APKs")
    parser.add_argument("--baseline", type=Path, default=BASELINE)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as temp:
        cls = Path(temp)
        main = Path(__file__).with_name("BuildDiscoveryBaseline.java")
        subprocess.run(["javac", "-d", cls, src, src.with_name("DexUseSites.java"), main], check=True)
        source = args.baseline
        if args.action == "seed":
            contract = json.loads(Path(__file__).with_name("contract.json").read_text())
            keys = [prefix + member for section, prefix in (("classes", "class."), ("methods", "method."),
                    ("fields", "field.")) for member in contract[section]]
            source = cls / "roles.txt"
            source.write_text("\n".join(keys), encoding="utf-8")
        subprocess.run(["java", "-Xmx384m", "-cp", cls, "com.ypemc.mapferry.hook.BuildDiscoveryBaseline",
                        args.action, source, args.output, *args.apks], check=True)

if __name__ == "__main__":
    run()
