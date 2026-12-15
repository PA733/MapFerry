package com.ypemc.mapferry.ipc;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import com.ypemc.mapferry.core.TransitPalette;

/** Module-private line colours. Only hashes, RGB values and a supplied/generated flag reach disk. */
final class TransitColorStore implements AutoCloseable {
    private final SQLiteDatabase db;

    TransitColorStore(File file) {
        int flags = SQLiteDatabase.CREATE_IF_NECESSARY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
        db = SQLiteDatabase.openDatabase(file.getPath(), null, flags, database -> {
            throw new SQLiteDatabaseCorruptException("Transit colour database needs recovery");
        });
    }

    /** All bindings and allocations become visible in one cross-process transaction. */
    Map<String, Integer> assign(Set<String> keys, Map<String, Integer> observed, Set<Integer> reservedColors,
                                Map<String, String> providerAliases) {
        db.beginTransaction();
        try {
            initialize();
            for (Map.Entry<String, String> alias : providerAliases.entrySet()) {
                String canonical = alias.getValue();
                bindAlias(digest(alias.getKey()), canonical == null ? null : digest(canonical));
            }
            Map<String, String> hashes = new TreeMap<>();
            Map<String, Integer> known = new HashMap<>();
            Set<Integer> used = new HashSet<>(reservedColors);
            used.addAll(observed.values());
            for (String key : keys) {
                String hash = canonicalHash(digest(key));
                hashes.put(key, hash);
                Integer rgb = observed.get(key);
                if (rgb != null) known.put(hash, rgb);
            }
            Map<String, Integer> result = new HashMap<>();
            for (Map.Entry<String, String> line : hashes.entrySet()) {
                int color = readOrAssign(line.getValue(), known.get(line.getValue()), used);
                result.put(line.getKey(), color);
                used.add(color);
            }
            db.setTransactionSuccessful();
            return result;
        } finally {
            db.endTransaction();
        }
    }

    private void initialize() {
        int version = db.getVersion();
        if (version == 0) {
            db.execSQL("CREATE TABLE colors (line_hash TEXT NOT NULL PRIMARY KEY CHECK(length(line_hash)=64),"
                    + " rgb INTEGER NOT NULL CHECK(rgb BETWEEN 0 AND 16777215), observed INTEGER NOT NULL CHECK(observed IN (0,1)))");
            db.execSQL("CREATE UNIQUE INDEX generated_rgb ON colors(rgb) WHERE observed=0");
            db.execSQL("CREATE INDEX known_rgb ON colors(rgb)");
        }
        if (version <= 1) {
            db.execSQL("CREATE TABLE aliases (alias_hash TEXT NOT NULL PRIMARY KEY CHECK(length(alias_hash)=64),"
                    + " line_hash TEXT CHECK(length(line_hash)=64))");
            db.setVersion(2);
        } else if (version != 2) {
            throw new SQLiteException("Unsupported transit colour database version");
        }
    }

    /** A provider ID is linked only when it appeared on the same step as its scoped identity. */
    private void bindAlias(String alias, String canonical) {
        try (Cursor row = db.rawQuery("SELECT line_hash FROM aliases WHERE alias_hash=?", new String[]{alias})) {
            if (row.moveToFirst()) {
                // A null binding permanently records conflicting evidence. ID-only queries
                // then have their own independent colour without choosing either city.
                if (!row.isNull(0) && !row.getString(0).equals(canonical)) {
                    db.execSQL("UPDATE aliases SET line_hash=NULL WHERE alias_hash=?", new Object[]{alias});
                }
                return;
            }
        }
        db.execSQL("INSERT INTO aliases(alias_hash,line_hash) VALUES(?,?)", new Object[]{alias, canonical});
        if (canonical == null) return;
        // If the ID first appeared on an intercity journey, promote its original colour.
        // When both identities already exist, the scoped identity wins unless only the
        // ID has an observed colour. Existing colours from unrelated lines are untouched.
        db.execSQL("UPDATE OR IGNORE colors SET line_hash=? WHERE line_hash=?", new Object[]{canonical, alias});
        db.execSQL("UPDATE colors SET rgb=(SELECT rgb FROM colors WHERE line_hash=?),observed=1"
                        + " WHERE line_hash=? AND observed=0 AND EXISTS"
                        + " (SELECT 1 FROM colors WHERE line_hash=? AND observed=1)",
                new Object[]{alias, canonical, alias});
        db.execSQL("DELETE FROM colors WHERE line_hash=?", new Object[]{alias});
    }

    private String canonicalHash(String hash) {
        try (Cursor row = db.rawQuery("SELECT line_hash FROM aliases WHERE alias_hash=?", new String[]{hash})) {
            return row.moveToFirst() && !row.isNull(0) ? row.getString(0) : hash;
        }
    }

    private int readOrAssign(String hash, Integer supplied, Set<Integer> used) {
        int color = -1;
        boolean wasObserved = false;
        try (Cursor row = db.rawQuery("SELECT rgb,observed FROM colors WHERE line_hash=?", new String[]{hash})) {
            if (row.moveToFirst()) {
                color = row.getInt(0);
                wasObserved = row.getInt(1) == 1;
            }
        }
        if (color < 0) {
            color = supplied != null ? supplied : TransitPalette.choose(hash, rgb -> used.contains(rgb) || alreadyAssigned(rgb));
            db.execSQL("INSERT INTO colors(line_hash,rgb,observed) VALUES(?,?,?)",
                    new Object[]{hash, color, supplied == null ? 0 : 1});
        } else if (supplied != null && (!wasObserved || supplied != color)) {
            color = supplied;
            db.execSQL("UPDATE colors SET rgb=?,observed=1 WHERE line_hash=?", new Object[]{color, hash});
        }
        return color;
    }

    private boolean alreadyAssigned(int rgb) {
        try (Cursor row = db.rawQuery("SELECT 1 FROM colors WHERE rgb=? LIMIT 1", new String[]{Integer.toString(rgb)})) {
            return row.moveToFirst();
        }
    }

    static String digest(String key) {
        try {
            byte[] value = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            char[] hex = new char[2 * value.length];
            for (int i = 0; i < value.length; i++) {
                hex[2 * i] = Character.forDigit((value[i] & 255) >>> 4, 16);
                hex[2 * i + 1] = Character.forDigit(value[i] & 15, 16);
            }
            return new String(hex);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new AssertionError(unavailable);
        }
    }

    @Override public void close() {
        db.close();
    }
}
