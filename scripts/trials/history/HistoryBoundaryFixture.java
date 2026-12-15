package com.ypemc.mapferry.hook;

import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteDatabase;
import android.os.Looper;
import com.ypemc.mapferry.ipc.PlaceAliasStore;
import dalvik.system.PathClassLoader;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.util.Collection;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

/** Loads the installed Maps code read-only and uses a synthetic shell-owned cache and database. */
public final class HistoryBoundaryFixture {
    private static final long TOWER_HIGH = 0x3402ff718c5ff213L;
    private static final long TOWER_LOW = 0x881f42b46d6c3c0fL;
    private final ClassLoader host;
    private final HistoryDispatchFixture history;
    private final Class<?> feature;
    private final Method dedupeKey;
    private final SQLiteDatabase database;

    HistoryBoundaryFixture(ClassLoader host, SQLiteDatabase database) throws ReflectiveOperationException {
        this.host = host;
        this.database = database;
        history = new HistoryDispatchFixture(host);
        feature = host.loadClass("bkal");
        dedupeKey = host.loadClass("aytg").getDeclaredMethod("w", host.loadClass("cjyz"));
        dedupeKey.setAccessible(true);
    }

    private static void require(boolean check, String message) {
        if (!check) throw new AssertionError(message);
    }

    private Object parse(String raw) throws ReflectiveOperationException {
        return feature.getMethod("f", String.class).invoke(null, raw);
    }

    private static Object field(Object value, String name) throws ReflectiveOperationException {
        return value.getClass().getField(name).get(value);
    }

    private String format(Object value) throws ReflectiveOperationException {
        return (String) feature.getMethod("m").invoke(value);
    }

    private String format(long high, long low) throws ReflectiveOperationException {
        return format(feature.getConstructor(long.class, long.class).newInstance(high, low));
    }

    private boolean acceptsSql(String sql, long part) {
        database.beginTransaction();
        try {
            database.execSQL(sql, new Object[]{part});
            return true;
        } catch (SQLiteConstraintException expected) {
            return false;
        } finally {
            // Each numeric probe uses the same pristine schema, even for accepted values.
            database.endTransaction();
        }
    }

    private JSONObject pair(String label, long high, long low) throws Exception {
        String canonical = format(high, low);
        Object decoded = parse(canonical);
        require(decoded != null && (long) field(decoded, "b") == high && (long) field(decoded, "c") == low,
                "Formatter/parser changed the 128-bit pair: " + label);
        boolean usable = (boolean) feature.getMethod("s", feature).invoke(null, decoded);
        require(usable == (low != 0), "Unexpected native low-half validity: " + label);
        Object row = history.nativeRecord(canonical);
        Object place = field(row, "d");
        String saved = (String) field(place, "f");
        Object reopened = history.reopenModel(place);
        String card = format(reopened.getClass().getMethod("t").invoke(reopened));
        JSONObject details = history.detailRequest(reopened);
        if (low != 0) {
            require(canonical.equals(saved) && canonical.equals(card)
                    && canonical.equals(details.getString("cftsRootId"))
                    && canonical.equals(details.getString("cftsNestedId")), "Feature lost: " + label);
        }
        boolean sqliteHigh = acceptsSql("UPDATE installation SET high=? WHERE singleton=1", high);
        boolean sqliteLow = acceptsSql("INSERT INTO aliases(low,provider,poi_id) VALUES(?,'AMAP','fixture-low')", low);
        require(sqliteHigh == (high != 0) && sqliteLow == (low != 0), "Unexpected v2 SQLite constraint: " + label);
        return new JSONObject().put("case", label).put("highUnsignedDecimal", Long.toUnsignedString(high))
                .put("lowUnsignedDecimal", Long.toUnsignedString(low)).put("canonical", canonical)
                .put("nativeLowNonzero", usable).put("history", saved).put("historyKey", dedupeKey.invoke(null, row))
                .put("card", card).put("details", details).put("sqliteHighAccepted", sqliteHigh)
                .put("sqliteLowAccepted", sqliteLow);
    }

    private JSONObject raw(String label, String input, String expected) throws Exception {
        Object parsed = parse(input);
        String canonical = parsed == null ? null : format(parsed);
        require(expected == null ? canonical == null : expected.equals(canonical), "Unexpected parse: " + label);
        return new JSONObject().put("case", label).put("raw", input)
                .put("canonical", canonical == null ? JSONObject.NULL : canonical);
    }

    private JSONObject insertSequence(long[][] sequence, int... expectedCounts) throws Exception {
        Class<?> cache = host.loadClass("aytg");
        Constructor<?> constructor = cache.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        Object account = host.loadClass("ayzn").getField("a").get(null);
        Object cacheInstance = constructor.newInstance(20, null, account, (Executor) Runnable::run,
                false, (BooleanSupplier) () -> false, null);
        Method entries = cache.getMethod("d");
        Method add = cache.getMethod("h", host.loadClass("cjyz"));
        JSONArray counts = new JSONArray();
        JSONArray retained = new JSONArray();
        JSONArray inserted = new JSONArray();
        JSONArray keys = new JSONArray();
        for (long[] pair : sequence) {
            String formatted = format(pair[0], pair[1]);
            inserted.put(formatted);
            Object row = history.nativeRecord(formatted);
            keys.put(dedupeKey.invoke(null, row));
            add.invoke(cacheInstance, row);
            Collection<?> recents = (Collection<?>) entries.invoke(cacheInstance);
            counts.put(recents.size());
            JSONArray ids = new JSONArray();
            for (Object entry : recents) ids.put(field(field(entry, "d"), "f"));
            retained.put(ids);
        }
        for (int i = 0; i < expectedCounts.length; i++) {
            require(counts.getInt(i) == expectedCounts[i], "Unexpected native cache size on insertion " + i);
            require(inserted.getString(i).equals(retained.getJSONArray(i).getString(0)), "Lost newest place");
        }
        return new JSONObject().put("insertedInOrder", inserted).put("nativeHistoryKeys", keys)
                .put("nativeCacheSizeAfterEachInsert", counts).put("nativeHistoryFeaturesAfterEachInsert", retained);
    }

    private JSONObject countdown(long first) throws Exception {
        long[][] sequence = new long[4][2];
        for (int n = 0; n < sequence.length; n++) {
            sequence[n][0] = Long.MAX_VALUE;
            sequence[n][1] = first - n;
        }
        return insertSequence(sequence, 1, 2, 3, 4);
    }

    private JSONObject run() throws Exception {
        require(database.getVersion() == 3, "Boundary checks require v3 allocator schema");
        long nines18 = 999999999999999999L;
        long nines19 = Long.parseUnsignedLong("9999999999999999999");
        long hexNines = 0x9999999999999999L;
        long top = Long.MAX_VALUE;
        JSONArray pairs = new JSONArray();
        pairs.put(pair("eighteen decimal nines", nines18, nines18));
        pairs.put(pair("nineteen decimal nines", nines19, nines19));
        pairs.put(pair("signed maximum", top, top));
        pairs.put(pair("signed maximum low minus one", top, top - 1));
        pairs.put(pair("first unsigned value above signed maximum", Long.MIN_VALUE, Long.MIN_VALUE));
        pairs.put(pair("sixteen hexadecimal nines", hexNines, hexNines));
        pairs.put(pair("unsigned maximum", -1L, -1L));
        pairs.put(pair("unsigned maximum low minus one", -1L, -2L));
        pairs.put(pair("unsigned maximum high, zero low", -1L, 0));
        pairs.put(pair("both zero", 0, 0));
        pairs.put(pair("public Guangzhou tower", TOWER_HIGH, TOWER_LOW));
        pairs.put(pair("signed-maximum high, same public low", top, TOWER_LOW));
        pairs.put(pair("signed-maximum high, adjacent public low", top, TOWER_LOW - 1));
        String nines64 = "9".repeat(64);
        JSONArray inputs = new JSONArray();
        inputs.put(raw("standalone decimal eighteen nines", Long.toString(nines18), format(0, nines18)));
        inputs.put(raw("standalone decimal nineteen nines", "9999999999999999999", format(0, nines19)));
        inputs.put(raw("standalone unsigned maximum", "18446744073709551615", format(0, -1L)));
        inputs.put(raw("standalone signed minus one", "-1", format(0, -1L)));
        inputs.put(raw("standalone decimal sixty-four nines", nines64, null));
        inputs.put(raw("decimal high and low without hex prefixes", "999999999999999999:1", null));
        inputs.put(raw("sixty-four decimal nines as unprefixed high", nines64 + ":1", null));
        inputs.put(raw("sixty-four hexadecimal nines as high", "0x" + nines64 + ":0x1", null));
        inputs.put(raw("sixty-four hexadecimal nines as low", "0x1:0x" + nines64, null));
        // Deliberately reduce the oversized number in the caller; do not attribute this to Maps.
        long decimalNarrowed = new BigInteger(nines64, 10).longValue();
        long hexNarrowed = new BigInteger(nines64, 16).longValue();
        inputs.put(raw("external decimal modulo 2^64, then formatted", format(decimalNarrowed, 1),
                "0xffffffffffffffff:0x1"));
        inputs.put(raw("external hexadecimal modulo 2^64, then formatted", format(hexNarrowed, 1),
                "0x9999999999999999:0x1"));
        int validLows = 0;
        int validModulePairs = 0;
        for (int i = 0; i < pairs.length(); i++) {
            JSONObject entry = pairs.getJSONObject(i);
            if (entry.getBoolean("nativeLowNonzero")) validLows++;
            if (entry.getBoolean("sqliteHighAccepted") && entry.getBoolean("sqliteLowAccepted")) validModulePairs++;
        }
        int rejected = 0;
        for (int i = 0; i < inputs.length(); i++) {
            if (inputs.getJSONObject(i).isNull("canonical")) rejected++;
        }
        long[][] collision = {{TOWER_HIGH, TOWER_LOW}, {top, TOWER_LOW}, {top, TOWER_LOW - 1}};
        JSONObject summary = new JSONObject().put("formatterParserExactPairs", pairs.length())
                .put("nativeNonzeroLowsPreservedThroughDetails", validLows)
                .put("nativeZeroLows", pairs.length() - validLows)
                .put("pairsAcceptedByBothProductionSqlChecks", validModulePairs)
                .put("rawParserAccepted", inputs.length() - rejected).put("rawParserRejected", rejected);
        return new JSONObject().put("aliasSchemaVersion", database.getVersion()).put("summary", summary)
                .put("pairs", pairs).put("rawParserInputs", inputs)
                .put("publicLowCollision", insertSequence(collision, 1, 1, 2))
                .put("signedMaxLowCountdown", countdown(top)).put("unsignedMaxLowCountdown", countdown(-1L))
                .put("pid", android.os.Process.myPid());
    }

    public static void main(String[] args) {
        try {
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
            ClassLoader host = new PathClassLoader(args[1] + ":" + args[2], HistoryBoundaryFixture.class.getClassLoader());
            File file = new File(args[0], "boundary.db");
            Constructor<PlaceAliasStore> init = PlaceAliasStore.class.getDeclaredConstructor(File.class);
            init.setAccessible(true);
            try (PlaceAliasStore store = init.newInstance(file);
                 SQLiteDatabase database = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
                System.out.println(new HistoryBoundaryFixture(host, database).run());
            }
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
            System.exit(1);
        }
    }
}
