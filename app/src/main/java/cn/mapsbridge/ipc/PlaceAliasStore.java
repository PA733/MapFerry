package cn.mapsbridge.ipc;

import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseErrorHandler;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteException;
import android.os.Build;

import java.io.File;
import java.security.SecureRandom;

import dev.mapsbridge.core.Provider;

/** Stable, module-owned references for provider POIs. Open and use off the UI thread. */
public final class PlaceAliasStore implements AutoCloseable {
    public static final class Alias {
        public final long high;
        public final long low;

        Alias(long high, long low) {
            this.high = high;
            this.low = low;
        }
    }

    public static final class PlaceRef {
        public final Provider provider;
        public final String poiId;
        /** Last complete name supplied by this POI's provider, if available on this device. */
        public final String displayName;

        PlaceRef(Provider provider, String poiId) {
            this(provider, poiId, null);
        }

        PlaceRef(Provider provider, String poiId, String displayName) {
            this.provider = provider;
            this.poiId = poiId;
            this.displayName = displayName;
        }
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long INSTALL_PREFIX = 0xfff0_0000_0000_0000L;
    // Android's default handler deletes corrupt databases. History may still reference these rows.
    private static final DatabaseErrorHandler ON_CORRUPTION = database -> {
        throw new SQLiteDatabaseCorruptException("Place alias database needs recovery");
    };

    private final SQLiteDatabase db;
    private final long high;

    /** Quick candidate filter. Ownership requires the complete pair to resolve to a stored row. */
    public static boolean hasAliasPrefix(long high) {
        return (high & INSTALL_PREFIX) == INSTALL_PREFIX;
    }

    public PlaceAliasStore(Context module) {
        this(moduleFile(module));
    }

    private static File moduleFile(Context module) {
        if (!SearchWire.MODULE.equals(module.getPackageName())) {
            throw new IllegalArgumentException("Module context required");
        }
        return new File(module.getNoBackupFilesDir(), "place-aliases.db");
    }

    PlaceAliasStore(File file) {
        int flags = SQLiteDatabase.CREATE_IF_NECESSARY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
        if (Build.VERSION.SDK_INT >= 28) {
            db = SQLiteDatabase.openDatabase(file, new SQLiteDatabase.OpenParams.Builder()
                    .setOpenFlags(flags).setSynchronousMode("FULL").setErrorHandler(ON_CORRUPTION).build());
        } else {
            db = SQLiteDatabase.openDatabase(file.getPath(), null, flags, ON_CORRUPTION);
        }
        try {
            if (Build.VERSION.SDK_INT < 28) db.execSQL("PRAGMA synchronous=FULL");
            high = initialize();
        } catch (RuntimeException failure) {
            db.close();
            throw failure;
        }
    }

    private long initialize() {
        db.beginTransaction();
        try {
            int version = db.getVersion();
            if (version == 1) {
                // Discard only the two tables of the earlier experimental random allocator.
                db.execSQL("DROP TABLE aliases");
                db.execSQL("DROP TABLE installation");
            }
            if (version == 0 || version == 1) {
                db.execSQL("CREATE TABLE installation (singleton INTEGER PRIMARY KEY CHECK(singleton=1),"
                        + " high INTEGER NOT NULL CHECK(typeof(high)='integer' AND high<>0),"
                        + " next_low INTEGER NOT NULL CHECK(typeof(next_low)='integer'))");
                // Maps groups native pins by the low half alone, including across different providers.
                db.execSQL("CREATE TABLE aliases (low INTEGER PRIMARY KEY CHECK(low<>0),"
                        + " provider TEXT NOT NULL, poi_id TEXT NOT NULL, display_name TEXT, UNIQUE(provider,poi_id))");
                db.execSQL("INSERT INTO installation(singleton,high,next_low) VALUES(1,?,-1)",
                        new Object[]{INSTALL_PREFIX | RANDOM.nextLong()});
                db.setVersion(3);
            } else if (version == 2) {
                db.execSQL("ALTER TABLE aliases ADD COLUMN display_name TEXT");
                db.setVersion(3);
            } else if (version != 3) {
                throw new SQLiteException("Unsupported place alias database version");
            }
            long value = DatabaseUtils.longForQuery(db, "SELECT high FROM installation WHERE singleton=1", null);
            if (!hasAliasPrefix(value)) throw new SQLiteException("Invalid place alias namespace");
            db.setTransactionSuccessful();
            return value;
        } finally {
            db.endTransaction();
        }
    }

    public Alias getOrCreate(Provider provider, String poiId) {
        return getOrCreate(provider, poiId, null);
    }

    public Alias getOrCreate(Provider provider, String poiId, String displayName) {
        if ((provider != Provider.AMAP && provider != Provider.BAIDU)
                || poiId == null || poiId.trim().isEmpty()) {
            throw new IllegalArgumentException("An online provider and a POI ID are required");
        }
        db.beginTransaction();
        try {
            long low;
            try (Cursor row = db.rawQuery("SELECT low FROM aliases WHERE provider=? AND poi_id=?",
                    new String[]{provider.name(), poiId})) {
                low = row.moveToFirst() ? row.getLong(0) : 0;
            }
            if (low == 0) {
                low = DatabaseUtils.longForQuery(db, "SELECT next_low FROM installation WHERE singleton=1", null);
                if (low == 0) throw new SQLiteException("Place alias ID space exhausted");
                db.execSQL("INSERT INTO aliases(low,provider,poi_id,display_name) VALUES(?,?,?,?)",
                        new Object[]{low, provider.name(), poiId, SearchWire.completeDisplayName(displayName)});
                // Decrement the unsigned 64-bit pattern in Java. MIN_VALUE - 1 gives MAX_VALUE.
                // SQL subtraction at that boundary would promote the value to a floating-point number.
                db.execSQL("UPDATE installation SET next_low=? WHERE singleton=1", new Object[]{low - 1L});
            } else {
                rememberDisplayName(new Alias(high, low), displayName);
            }
            db.setTransactionSuccessful();
            return new Alias(high, low);
        } finally {
            // The caller only receives a newly allocated pair after this commit succeeds.
            db.endTransaction();
        }
    }

    /** Update the name when the user selects or receives a new result with this same ID. */
    void rememberDisplayName(Alias alias, String displayName) {
        String name = SearchWire.completeDisplayName(displayName);
        if (alias.high == high && alias.low != 0 && name != null) {
            db.execSQL("UPDATE aliases SET display_name=? WHERE low=? AND display_name IS NOT ?",
                    new Object[]{name, alias.low, name});
        }
    }

    /** A late detail response can fill a legacy blank, but must preserve a newer selected title. */
    void fillMissingDisplayName(Alias alias, String displayName) {
        String name = SearchWire.completeDisplayName(displayName);
        if (alias.high == high && alias.low != 0 && name != null) {
            db.execSQL("UPDATE aliases SET display_name=? WHERE low=? AND display_name IS NULL",
                    new Object[]{name, alias.low});
        }
    }

    /** A miss never allocates a binding. Only the complete pair identifies a place in this store. */
    public PlaceRef resolve(long candidateHigh, long low) {
        if (candidateHigh != high || low == 0) return null;
        try (Cursor row = db.rawQuery("SELECT provider,poi_id,display_name FROM aliases WHERE low=?",
                new String[]{Long.toString(low)})) {
            return row.moveToFirst()
                    ? new PlaceRef(Provider.valueOf(row.getString(0)), row.getString(1), row.getString(2)) : null;
        }
    }

    @Override public void close() {
        db.close();
    }
}
