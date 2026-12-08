package cn.mapsbridge.hook;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.util.AtomicFile;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Only the bounded installed-package identity lookup may run on the lifecycle thread. */
final class HostDiscovery {
    private static final String TAG = "MapsBridgeLocator";

    static JSONObject fastVerified(Context host, long versionCode, String modulePath) {
        try (ZipFile module = new ZipFile(modulePath)) {
            JSONObject verified = packagedProfile(module, versionCode);
            if (verified == null) return null;
            JSONArray identities = verified.optJSONArray("apkInstallIdentity");
            List<String> apks = installedPaths(host.getApplicationInfo());
            if (identities == null || identities.length() != apks.size()
                    || verified.getJSONArray("apkSha256").length() != apks.size()) return null;
            List<String> expected = new ArrayList<>(apks.size());
            for (int i = 0; i < identities.length(); i++) expected.add(identities.getString(i));
            // PackageManager authenticated the signed contents at installation, including the manifest
            // and DEX. Only its own immutable installed paths are eligible for this bounded comparison.
            if (ApkInstallIdentity.matches(apks.toArray(new String[0]), expected, Build.VERSION.SDK_INT >= 28)) return verified;
        } catch (IOException | JSONException | RuntimeException unavailable) {
            // Unavailable or unsupported identity formats get the full-byte comparison on the worker.
        }
        return null;
    }

    private static List<String> installedPaths(ApplicationInfo app) {
        List<String> apks = new ArrayList<>();
        apks.add(app.sourceDir);
        if (app.splitSourceDirs != null) Collections.addAll(apks, app.splitSourceDirs);
        return apks;
    }

    private static JSONObject packagedProfile(ZipFile module, long versionCode) throws IOException, JSONException {
        ZipEntry profile = module.getEntry("assets/locator/verified/" + versionCode + ".json");
        if (profile == null) return null;
        try (InputStream input = module.getInputStream(profile)) {
            JSONObject verified = new JSONObject(readProfile(input));
            if (verified.getInt("schema") != 1 || verified.getLong("versionCode") != versionCode) {
                throw new IOException("Unrecognized locator profile");
            }
            return verified;
        }
    }

    static JSONObject resolve(Context host, PackageInfo info, long versionCode, String modulePath)
            throws IOException, JSONException {
        List<String> apks = installedPaths(host.getApplicationInfo());
        try (ZipFile module = new ZipFile(modulePath)) {
            JSONObject verified = packagedProfile(module, versionCode);
            if (verified != null) {
                if (matchesInstalledApks(verified.getJSONArray("apkSha256"), apks)) return verified;
                Log.i(TAG, "Installed APK set differs from packaged profile");
            }

            // PackageManager replaces immutable APK paths on update. Include file attributes and
            // the module installation so that an upgraded reference or resolver gets a fresh scan.
            StringBuilder installation = new StringBuilder().append(info.lastUpdateTime).append('/').append(versionCode);
            List<String> inputs = new ArrayList<>(apks);
            inputs.add(modulePath);
            for (String path : inputs) {
                File file = new File(path);
                installation.append('\n').append(path).append(':').append(file.length()).append(':').append(file.lastModified());
            }
            String stamp = hex(digest().digest(installation.toString().getBytes(StandardCharsets.UTF_8)));
            AtomicFile cache = new AtomicFile(new File(host.getNoBackupFilesDir(), "mapsbridge-locator.properties"));
            if (alreadyScanned(cache, stamp)) return null;
            ZipEntry reference = module.getEntry("assets/locator/baseline.bin");
            if (reference == null) throw new IOException("Missing locator reference");
            Properties candidates;
            try (InputStream input = module.getInputStream(reference)) {
                candidates = MapsDexDiscovery.scan(apks.toArray(new String[0]), input);
            }
            candidates.setProperty("installation", stamp);
            candidates.setProperty("versionCode", Long.toString(versionCode));
            FileOutputStream output = cache.startWrite();
            try {
                candidates.store(output, "Maps structural candidates");
                cache.finishWrite(output);
            } catch (IOException | RuntimeException failure) {
                cache.failWrite(output);
                throw failure;
            }
            Log.i(TAG, "Candidate scan complete for Maps " + versionCode);
            return null;
        }
    }

    private static boolean alreadyScanned(AtomicFile cache, String stamp) {
        try (FileInputStream input = cache.openRead()) {
            Properties report = new Properties();
            report.load(input);
            return stamp.equals(report.getProperty("installation"));
        } catch (IOException | IllegalArgumentException missingOrInvalid) {
            return false;
        }
    }

    private static boolean matchesInstalledApks(JSONArray expected, List<String> apks) throws JSONException, IOException {
        if (expected.length() != apks.size()) return false;
        List<String> actual = new ArrayList<>(apks.size());
        byte[] block = new byte[64 * 1024];
        for (String path : apks) {
            MessageDigest hash = digest();
            try (InputStream input = new BufferedInputStream(new FileInputStream(path))) {
                for (int count; (count = input.read(block)) != -1;) hash.update(block, 0, count);
            }
            actual.add(hex(hash.digest()));
        }
        Collections.sort(actual);
        for (int i = 0; i < actual.size(); i++) {
            if (!actual.get(i).equals(expected.getString(i))) return false;
        }
        return true;
    }

    private static String readProfile(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] block = new byte[4096];
        for (int count; (count = input.read(block)) != -1;) {
            if (output.size() + count > 1024 * 1024) throw new IOException("Invalid profile size");
            output.write(block, 0, count);
        }
        return output.toString("UTF-8");
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            result.append(Character.forDigit((b >>> 4) & 15, 16));
            result.append(Character.forDigit(b & 15, 16));
        }
        return result.toString();
    }
}
