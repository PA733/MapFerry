package com.ypemc.mapferry.ipc;

import android.annotation.SuppressLint;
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

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.MainlandRegion;
import com.ypemc.mapferry.core.Place;
import com.ypemc.mapferry.core.Provider;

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
            // The API 33 constant inlines to "FULL", already supported by OpenParams on API 28.
            @SuppressLint("InlinedApi")
            SQLiteDatabase.OpenParams params = new SQLiteDatabase.OpenParams.Builder()
                    .setOpenFlags(flags).setSynchronousMode(SQLiteDatabase.SYNC_MODE_FULL)
                    .setErrorHandler(ON_CORRUPTION).build();
            db = SQLiteDatabase.openDatabase(file, params);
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

    /** A read-only lookup must not overwrite a selected label just because a suggestion was shown. */
    Alias existing(Provider provider, String poiId) {
        try (Cursor row = db.rawQuery("SELECT low FROM aliases WHERE provider=? AND poi_id=?",
                new String[]{provider.name(), poiId})) {
            return row.moveToFirst() ? new Alias(high, row.getLong(0)) : null;
        }
    }

    private long nextLow() {
        return DatabaseUtils.longForQuery(db, "SELECT next_low FROM installation WHERE singleton=1", null);
    }

    // Only a counter moves when reserving a batch. No POI, text or coordinates
    // are stored. A crash or a discarded page can leave gaps but never recycle IDs.
    static final class Reservation {
        private final long high, end;
        private long next;

        private Reservation(long high, long next, long end) {
            this.high = high;
            this.next = next;
            this.end = end;
        }

        Alias take(PlaceAliasStore store) {
            return high == store.high && next != end ? new Alias(high, next--) : null;
        }
    }

    Reservation reserveNumbers() {
        db.beginTransaction();
        try {
            long first = nextLow();
            if (first == 0) throw new SQLiteException("Place alias ID space exhausted");
            long end = Long.compareUnsigned(first, 256L) < 0 ? 0 : first - 256L;
            advance(end);
            db.setTransactionSuccessful();
            return new Reservation(high, first, end);
        } finally {
            db.endTransaction();
        }
    }

    private void advance(long next) {
        // Subtract in Java. SQL subtraction at MIN_VALUE would change the value to a float.
        db.execSQL("UPDATE installation SET next_low=? WHERE singleton=1", new Object[]{next});
    }

    /** Unclaimed numbers in our previously issued interval must never go to Google. */
    boolean issued(Alias alias) {
        return alias.high == high && alias.low != 0 && Long.compareUnsigned(alias.low, nextLow()) > 0;
    }

    public Alias getOrCreate(Provider provider, String poiId, String displayName) {
        return bind(provider, poiId, displayName, null);
    }

    // Only a verified in-memory ticket can supply a reservation. Never bind
    // a number taken straight from a host request or a Messenger message.
    Alias bind(Provider provider, String poiId, String displayName, Alias reservation) {
        return bind(provider, poiId, displayName, reservation, null);
    }

    Alias bind(Provider provider, String poiId, String displayName, Alias reservation, Place osm) {
        if (!Provider.online(provider) || poiId == null || poiId.trim().isEmpty()
                || osm != null && (provider != Provider.OSM || osm.provider != provider || !poiId.equals(osm.id))) {
            throw new IllegalArgumentException("An online provider and a POI ID are required");
        }
        db.beginTransaction();
        try {
            Alias result = existing(provider, poiId);
            if (result == null) {
                if (reservation == null) {
                    long low = nextLow();
                    if (low == 0) throw new SQLiteException("Place alias ID space exhausted");
                    result = new Alias(high, low);
                } else {
                    if (!issued(reservation)) throw new SQLiteException("Stale place reservation");
                    result = reservation;
                }
                db.execSQL("INSERT INTO aliases(low,provider,poi_id,display_name) VALUES(?,?,?,?)",
                        new Object[]{result.low, provider.name(), poiId, SearchWire.completeDisplayName(displayName)});
                if (reservation == null) advance(result.low - 1L);
            } else {
                if (reservation != null && (reservation.high != high || result.low != reservation.low)) {
                    throw new SQLiteException("Place was bound elsewhere");
                }
                rememberDisplayName(result, displayName);
            }
            if (osm != null) {
                // Photon has no lookup-by-ID service. Only committed objects get a
                // local snapshot, in the same transaction as their history binding.
                db.execSQL("CREATE TABLE IF NOT EXISTS osm_cards (low INTEGER PRIMARY KEY,"
                        + " address TEXT NOT NULL, category TEXT NOT NULL, lat_e7 INTEGER NOT NULL, lon_e7 INTEGER NOT NULL)");
                db.execSQL("INSERT OR REPLACE INTO osm_cards(low,address,category,lat_e7,lon_e7) VALUES(?,?,?,?,?)",
                        new Object[]{result.low, osm.address, osm.details.category,
                                Math.round(osm.coordinates.latitude * 1e7), Math.round(osm.coordinates.longitude * 1e7)});
            }
            db.setTransactionSuccessful();
            return result;
        } finally {
            db.endTransaction();
        }
    }

    Place osmCard(Alias alias, String id) {
        if (alias.high != high || alias.low == 0) return null;
        try (Cursor row = db.rawQuery("SELECT display_name,address,category,lat_e7,lon_e7 FROM aliases"
                + " JOIN osm_cards USING(low) WHERE low=? AND provider=? AND poi_id=?",
                new String[]{Long.toString(alias.low), Provider.OSM.name(), id})) {
            if (!row.moveToFirst() || row.getString(0) == null) return null;
            double lat = row.getLong(3) / 1e7, lon = row.getLong(4) / 1e7;
            if (!MainlandRegion.containsLocation(lat, lon, 1)) return null;
            return Place.osm(id, row.getString(0), row.getString(1), Coordinates.wgs84(lat, lon), row.getString(2));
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
