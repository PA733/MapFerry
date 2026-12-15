package com.ypemc.mapferry.hook;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.security.MessageDigest;

/** Reads both identities through one file descriptor, for publication tooling. */
public final class ReadApkInstallIdentity {
    public static void main(String[] paths) throws IOException {
        for (String path : paths) {
            try (RandomAccessFile file = new RandomAccessFile(path, "r")) {
                long length = file.length();
                String quick = ApkInstallIdentity.read(file, true, new int[]{Integer.MAX_VALUE});
                MessageDigest hash = ApkInstallIdentity.sha256();
                byte[] block = new byte[64 * 1024];
                file.seek(0);
                for (int read; (read = file.read(block)) != -1;) hash.update(block, 0, read);
                if (file.getFilePointer() != length || file.length() != length)
                    throw new IOException("APK changed during publication");
                System.out.println(ApkInstallIdentity.hex(hash.digest()) + "\t" + (quick == null ? "-" : quick));
            }
        }
    }
}
