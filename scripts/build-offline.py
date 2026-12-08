#!/usr/bin/env python3
"""Build the Java-only debug APK with Android SDK tools and a cached libxposed API 102 AAR."""
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main"
CONFIG = dict(line.split("=", 1) for line in (ROOT / "gradle.properties").read_text().splitlines()
              if line.strip() and not line.lstrip().startswith("#"))
XPOSED_SHA256 = "423484a6e1807e7a423c4b88fcd8176d104318259d91791877fed88fe91479d0"


def extract_xposed_api(tmp):
    version = CONFIG["mapsXposedVersion"]
    supplied = os.getenv("XPOSED_API_AAR")
    if supplied:
        aars = [Path(supplied)]
    else:
        cache = Path(os.getenv("GRADLE_USER_HOME", Path.home() / ".gradle"))
        aars = cache.glob(f"caches/modules-2/files-2.1/io.github.libxposed/api/{version}/*/api-{version}.aar")
    for aar in aars:
        if aar.is_file() and hashlib.sha256(aar.read_bytes()).hexdigest() == XPOSED_SHA256:
            with zipfile.ZipFile(aar) as archive:
                api = tmp / "xposed-api.jar"
                api.write_bytes(archive.read("classes.jar"))
                return api
    raise SystemExit(f"Set XPOSED_API_AAR to the Maven io.github.libxposed:api:{version} AAR.")


def debug_keystore():
    keystore = Path.home() / ".android/debug.keystore"
    if keystore.exists():
        return keystore
    # Keep the same debug identity across rebuilds in a workspace without Android Studio.
    keystore = ROOT / ".android/debug.keystore"
    if not keystore.exists():
        keystore.parent.mkdir(mode=0o700, exist_ok=True)
        subprocess.run(["keytool", "-genkeypair", "-keystore", keystore, "-storepass", "android",
                        "-keypass", "android", "-alias", "androiddebugkey", "-keyalg", "RSA",
                        "-keysize", "2048", "-validity", "10000", "-dname", "CN=Android Debug"], check=True)
    return keystore


def build(tmp, output):
    sdk = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
    bt = sdk / "build-tools" / CONFIG["mapsBuildTools"]
    platform = sdk / "platforms" / ("android-" + CONFIG["mapsCompileSdk"]) / "android.jar"
    api = extract_xposed_api(tmp)

    # AGP normally supplies the application id when merging this manifest.
    ET.register_namespace("android", "http://schemas.android.com/apk/res/android")
    manifest = ET.parse(MAIN / "AndroidManifest.xml")
    manifest.getroot().set("package", CONFIG["mapsApplicationId"])
    manifest.write(tmp / "AndroidManifest.xml", encoding="utf-8", xml_declaration=True)

    classes = tmp / "classes"
    generated = tmp / "generated"
    dex = tmp / "dex"
    for folder in (classes, generated, dex):
        folder.mkdir()

    def run(*args):
        subprocess.run(args, cwd=tmp, check=True)

    run(bt / "aapt2", "compile", "--dir", MAIN / "res", "-o", "res.zip")
    assets = ["-A", MAIN / "assets"] if (MAIN / "assets").is_dir() else []
    run(bt / "aapt2", "link", "-I", platform, "--manifest", "AndroidManifest.xml", *assets,
        "--java", generated, "--debug-mode", "--min-sdk-version", CONFIG["mapsMinSdk"],
        "--target-sdk-version", CONFIG["mapsTargetSdk"], "--version-code", CONFIG["mapsVersionCode"],
        "--version-name", CONFIG["mapsVersionName"], "-o", "resources.apk", "res.zip")
    sources = [src for folder in (MAIN / "java", ROOT / "core/src/main/java", generated)
               for src in sorted(folder.rglob("*.java"))]
    run("javac", "--release", "17", "-encoding", "UTF-8", "-classpath",
        os.pathsep.join(map(str, (platform, api))), "-d", classes, *sources)
    run("jar", "--create", "--file", "app.jar", "-C", classes, ".")
    run(bt / "d8", "--lib", platform, "--classpath", api, "--min-api", CONFIG["mapsMinSdk"],
        "--output", dex, "app.jar")
    with zipfile.ZipFile(tmp / "resources.apk", "a") as archive:
        resources = MAIN / "resources"
        for name in ("java_init.list", "scope.list", "module.prop"):
            resource = Path("META-INF/xposed") / name
            archive.write(resources / resource, str(resource))
        for file in sorted(dex.glob("*.dex")):
            archive.write(file, file.name)
    run(bt / "zipalign", "-f", "4", "resources.apk", "aligned.apk")
    run(bt / "apksigner", "sign", "--ks", debug_keystore(), "--ks-key-alias", "androiddebugkey",
        "--ks-pass", "pass:android", "--key-pass", "pass:android", "--out", "signed.apk", "aligned.apk")
    run(bt / "apksigner", "verify", "--verbose", "signed.apk")
    (tmp / "signed.apk").replace(output)


if __name__ == "__main__":
    output = ROOT / "app/build/outputs/apk/sdkDebug/app-debug.apk"
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        build(Path(temp), output)
    print(output)
