package cn.mapsbridge.ipc;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import dev.mapsbridge.core.Provider;

import java.io.File;

/** Edge cases use private databases under the fixture directory, independently of the native history cache. */
final class AliasAllocatorFixture {
    private static final long FFF = 0xfff0_0000_0000_0000L;
    private static final long LEGACY_HIGH = 0x1234567812345678L;

    private static void require(boolean condition, String failure) {
        if (!condition) throw new AssertionError(failure);
    }

    static boolean tagged(long high) {
        return (high & FFF) == FFF;
    }

    private static SQLiteDatabase open(File file) {
        return SQLiteDatabase.openDatabase(file.getPath(), null,
                SQLiteDatabase.CREATE_IF_NECESSARY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
    }

    private static long scalar(SQLiteDatabase db, String sql) {
        return DatabaseUtils.longForQuery(db, sql, null);
    }

    private static PlaceAliasStore.Alias issue(PlaceAliasStore store, String key, long expected) {
        PlaceAliasStore.Alias alias = store.getOrCreate(Provider.AMAP, key);
        require(tagged(alias.high) && alias.low == expected, "wrong alias for " + key);
        PlaceAliasStore.PlaceRef ref = store.resolve(alias.high, alias.low);
        require(ref != null && ref.provider == Provider.AMAP && key.equals(ref.poiId), "failed reverse lookup");
        return alias;
    }

    private static void expectExhausted(PlaceAliasStore store) {
        try {
            store.getOrCreate(Provider.AMAP, "past-end");
            throw new AssertionError("issued an alias after exhaustion");
        } catch (SQLiteException exhausted) {
            require(exhausted.getMessage().contains("exhausted"), "unexpected allocation failure: " + exhausted);
        }
    }

    static void write(File dir) {
        File edge = new File(dir, "allocator-edges.db");
        try (PlaceAliasStore store = new PlaceAliasStore(edge); SQLiteDatabase db = open(edge)) {
            require(db.getVersion() == 2, "expected v2 schema");
            // Fail the cursor update *after* the INSERT. Neither change may survive the transaction.
            db.execSQL("CREATE TRIGGER fail_cursor BEFORE UPDATE OF next_low ON installation "
                    + "BEGIN SELECT RAISE(ABORT,'fixture failure after insert'); END");
            try {
                store.getOrCreate(Provider.AMAP, "rollback");
                throw new AssertionError("expected SQLite to abort cursor update");
            } catch (SQLiteConstraintException expected) {
                require(scalar(db, "SELECT COUNT(*) FROM aliases") == 0
                                && scalar(db, "SELECT next_low FROM installation") == -1L,
                        "failed allocation left a row or advanced the cursor");
            }
            db.execSQL("DROP TRIGGER fail_cursor");
            issue(store, "rollback", -1L);
            // Move directly to the two numeric boundaries in this disposable database.
            db.execSQL("UPDATE installation SET next_low=?", new Object[]{Long.MIN_VALUE});
            issue(store, "before-sign-change", Long.MIN_VALUE);
            issue(store, "after-sign-change", Long.MAX_VALUE);
            db.execSQL("UPDATE installation SET next_low=2");
            issue(store, "penultimate", 2L);
            issue(store, "last", 1L);
            expectExhausted(store);
        }
        File legacy = new File(dir, "allocator-v1.db");
        try (SQLiteDatabase db = open(legacy)) {
            db.execSQL("CREATE TABLE installation(singleton INTEGER PRIMARY KEY CHECK(singleton=1),"
                    + "high INTEGER NOT NULL CHECK(high>0))");
            db.execSQL("CREATE TABLE aliases(low INTEGER PRIMARY KEY CHECK(low>0),"
                    + "provider TEXT NOT NULL,poi_id TEXT NOT NULL,UNIQUE(provider,poi_id))");
            db.execSQL("INSERT INTO installation VALUES(1,?)", new Object[]{LEGACY_HIGH});
            db.execSQL("INSERT INTO aliases VALUES(87,'AMAP','old-place')");
            db.execSQL("CREATE TABLE fixture_unrelated(token INTEGER)");
            db.execSQL("INSERT INTO fixture_unrelated VALUES(71)");
            db.setVersion(1);
        }
    }

    static void read(File dir) {
        File edge = new File(dir, "allocator-edges.db");
        try (PlaceAliasStore store = new PlaceAliasStore(edge); SQLiteDatabase db = open(edge)) {
            expectExhausted(store);
            issue(store, "rollback", -1L);
            issue(store, "before-sign-change", Long.MIN_VALUE);
            issue(store, "after-sign-change", Long.MAX_VALUE);
            issue(store, "penultimate", 2L);
            PlaceAliasStore.Alias last = issue(store, "last", 1L);
            require(store.resolve(0x3402ff718c5ff213L, last.low) == null,
                    "matched the positive low with a different, positive high");
            require(scalar(db, "SELECT COUNT(*) FROM aliases") == 5
                            && scalar(db, "SELECT next_low FROM installation") == 0L,
                    "exhausted store wrapped, inserted a row, or lost a mapping");
        }
        File legacy = new File(dir, "allocator-v1.db");
        try (PlaceAliasStore reset = new PlaceAliasStore(legacy);
             PlaceAliasStore existing = new PlaceAliasStore(edge);
             SQLiteDatabase db = open(legacy)) {
            require(db.getVersion() == 2 && scalar(db, "SELECT COUNT(*) FROM aliases") == 0,
                    "old bindings were retained");
            require(scalar(db, "SELECT token FROM fixture_unrelated") == 71, "reset affected an unrelated table");
            require(reset.resolve(LEGACY_HIGH, 87) == null, "old v1 reference still resolves");
            PlaceAliasStore.Alias fresh = issue(reset, "old-place", -1L);
            PlaceAliasStore.Alias other = issue(existing, "rollback", -1L);
            require(fresh.high != other.high && fresh.low == other.low, "expected two distinct install namespaces");
            require(reset.resolve(other.high, other.low) == null && existing.resolve(fresh.high, fresh.low) == null,
                    "matched another installation with the same low");
            require(reset.resolve(fresh.high, 87) == null && reset.resolve(fresh.high, -2L) == null
                            && reset.resolve(LEGACY_HIGH, fresh.low) == null
                            && reset.resolve(0x3402ff718c5ff213L, 0x881f42b46d6c3c0fL) == null,
                    "matched an unallocated, partial, or Google reference");
            issue(reset, "next-place", -2L);
        }
    }
}
