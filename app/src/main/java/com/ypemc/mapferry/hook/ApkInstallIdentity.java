package com.ypemc.mapferry.hook;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Fast content identity for APKs already accepted by Android's package installer.
 *
 * This is not a standalone APK verifier. The retained signing block includes the
 * signer and signed digest of the protected contents, for every signing scheme.
 * The caller supplies only system-managed, immutable installed APK paths. The
 * publisher obtains the expected identity from the exact fully hashed test APK.
 */
final class ApkInstallIdentity {
    private static final byte[] MAGIC = "APK Sig Block 42".getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_BLOCK_BYTES = 256 * 1024;
    private static final int MAX_SET_BYTES = 1024 * 1024;
    private static final int MAX_APKS = 64;
    private static final int V2 = 0x7109871a, V3 = 0xf05368c0;
    private ApkInstallIdentity() {}

    static boolean matches(String[] apks, List<String> expected, boolean supportsV3) throws IOException {
        if (apks.length == 0 || apks.length > MAX_APKS || apks.length != expected.size()) return false;
        int[] remaining = {MAX_SET_BYTES};
        List<String> actual = new ArrayList<>();
        for (String path : apks) {
            try (RandomAccessFile file = new RandomAccessFile(path, "r")) {
                String identity = read(file, supportsV3, remaining);
                if (identity == null) return false;
                actual.add(identity);
            }
        }
        Collections.sort(actual);
        return actual.equals(expected);
    }

    static String read(RandomAccessFile file, boolean supportsV3, int[] remaining) throws IOException {
        long length = file.length();
        if (length < 22 + 46 + 32) return null;
        // The ordinary, single-disk ZIP with no comment has a fixed EOCD location.
        // Delegate ZIP64, comments, large signing blocks and unfamiliar layouts
        // to the full-file hash path. No unbounded I/O runs on the UI thread.
        byte[] end = readAt(file, length - 22, 22);
        if (u32(end, 0) != 0x06054b50 || u32(end, 4) != 0 || u16(end, 20) != 0) return null;
        int entries = u16(end, 10);
        if (entries == 0 || entries == 65535 || entries != u16(end, 8)) return null;
        long directory = u32(end, 16), directorySize = u32(end, 12);
        if (directory < 32 || directorySize < 46 || directory + directorySize != length - 22) return null;
        if (u32(readAt(file, directory, 4), 0) != 0x02014b50) return null;
        byte[] footer = readAt(file, directory - 24, 24);
        long size = smallUint64(footer, 0);
        if (!Arrays.equals(MAGIC, Arrays.copyOfRange(footer, 8, 24)) || size < 36
                || size + 8 > MAX_BLOCK_BYTES || size + 8 > directory || size + 8 > remaining[0]) return null;
        int total = (int) size + 8;
        remaining[0] -= total;
        byte[] block = readAt(file, directory - total, total);
        if (smallUint64(block, 0) != size) return null;
        boolean v2 = false, v3 = false;
        int endOfPairs = total - 24;
        for (int offset = 8; offset < endOfPairs;) {
            if (endOfPairs - offset < 12) return null;
            long pair = smallUint64(block, offset);
            if (pair < 4 || pair > endOfPairs - offset - 8) return null;
            int id = (int) u32(block, offset + 8);
            if (id == V2 || id == V3) {
                if (pair <= 4 || (id == V2 ? v2 : v3)) return null;
                if (id == V2) v2 = true;
                else v3 = true;
            }
            offset += 8 + (int) pair;
        }
        if (!v2 && !(supportsV3 && v3)) return null;
        return length + ":" + hex(sha256().digest(block));
    }

    private static byte[] readAt(RandomAccessFile file, long offset, int size) throws IOException {
        byte[] bytes = new byte[size];
        file.seek(offset);
        file.readFully(bytes);
        return bytes;
    }

    private static int u16(byte[] bytes, int at) {
        return (bytes[at] & 255) | ((bytes[at + 1] & 255) << 8);
    }

    private static long u32(byte[] bytes, int at) {
        return u16(bytes, at) | ((long) u16(bytes, at + 2) << 16);
    }

    private static long smallUint64(byte[] bytes, int at) {
        return u32(bytes, at + 4) == 0 ? u32(bytes, at) : -1;
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            out.append(Character.forDigit((value >>> 4) & 15, 16));
            out.append(Character.forDigit(value & 15, 16));
        }
        return out.toString();
    }
}
