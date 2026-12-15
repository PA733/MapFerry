"""Normal installers verify the signatures. These tests cover exact profile binding and fallback."""
import hashlib
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import unittest
import zipfile

from apk_install_identity import read_install_identities
from device_scan import ROOT

SDK = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / "Android/Sdk")
CONFIG = dict(line.split("=", 1) for line in (ROOT / "gradle.properties").read_text().splitlines() if "=" in line)
SIGNER = SDK / "build-tools" / CONFIG["mapsBuildTools"] / "apksigner"


@unittest.skipUnless(SIGNER.is_file() and shutil.which("javac") and shutil.which("keytool"), "requires SDK and JDK")
class InstallIdentityTest(unittest.TestCase):
    def test_installed_set_and_full_digest_fallback(self):
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            key = work / "test.p12"
            subprocess.run(["keytool", "-genkeypair", "-keyalg", "RSA", "-keysize", "2048", "-alias", "test",
                            "-keystore", key, "-storepass", "testing", "-dname", "CN=Test", "-validity", "2"],
                           stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True)
            signed = []
            for name in ("base", "split"):
                data = work / (name + ".zip")
                with zipfile.ZipFile(data, "w") as out:
                    out.writestr("data", name.encode())
                target = work / (name + ".apk")
                subprocess.run([SIGNER, "sign", "--min-sdk-version", "26", "--ks", key, "--ks-pass", "pass:testing",
                                "--out", target, data], check=True)
                signed.append(target)

            identities = read_install_identities(signed)
            expected = []
            for path in signed:
                data = path.read_bytes()
                whole = hashlib.sha256(data).hexdigest()
                token = identities[whole]
                central = struct.unpack_from("<I", data, len(data) - 6)[0]
                block_length = struct.unpack_from("<Q", data, central - 24)[0] + 8
                digest = hashlib.sha256(data[central - block_length:central]).hexdigest()
                self.assertEqual(token, f"{len(data)}:{digest}")
                expected.append(token)

            # Force the real Java fast path through success, set mismatch and a changed signer block.
            fixture = work / "Check.java"
            fixture.write_text("""
package com.ypemc.mapferry.hook;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
public final class Check {
    public static void main(String[] args) throws Exception {
        String[] apks = {args[1], args[0]};
        List<String> expected = Arrays.asList(args[2], args[3]);
        Collections.sort(expected);
        if (!ApkInstallIdentity.matches(apks, expected, true)) throw new AssertionError("signed set");
        if (ApkInstallIdentity.matches(new String[]{args[0]}, expected, true)) throw new AssertionError("missing split");
        apks[0] = args[4];
        if (ApkInstallIdentity.matches(apks, expected, true)) throw new AssertionError("signing block mismatch");
    }
}
""")
            broken = work / "broken.apk"
            modified = bytearray(data)
            modified[central - 1] ^= 1
            broken.write_bytes(modified)
            helper = ROOT / "app/src/main/java/com/ypemc/mapferry/hook/ApkInstallIdentity.java"
            subprocess.run(["javac", "-d", work, helper, fixture], check=True)
            subprocess.run(["java", "-cp", work, "com.ypemc.mapferry.hook.Check", *signed, *expected, broken], check=True)
            for other in (broken, work / "base.zip"):
                self.assertEqual(list(read_install_identities([other]).values()), [None])
