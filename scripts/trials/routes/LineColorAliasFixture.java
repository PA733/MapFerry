package com.ypemc.mapferry.ipc;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.util.List;

import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;
import com.ypemc.mapferry.core.TransitLineIdentity;

/** Exercises the production identity, palette and database through realistic successive route responses. */
final class LineColorAliasFixture {
    static void verify(File db) {
        RoutePlan.Step idOnly = ride("", "test-id"), gz = ride("广州", "test-id"), sh = ride("上海", "test-id");
        RoutePlan.Step saved = ride("天津", "distinct-id");
        // A user can update the app between first seeing a provider ID and learning its city-scoped name.
        String idKey = TransitLineIdentity.key(Provider.AMAP, idOnly);
        String savedKey = TransitLineIdentity.key(Provider.AMAP, saved);
        try (SQLiteDatabase old = SQLiteDatabase.openDatabase(db.getPath(), null, SQLiteDatabase.CREATE_IF_NECESSARY
                | SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
            old.execSQL("CREATE TABLE colors (line_hash TEXT NOT NULL PRIMARY KEY, rgb INTEGER NOT NULL,"
                    + " observed INTEGER NOT NULL)");
            old.execSQL("CREATE UNIQUE INDEX generated_rgb ON colors(rgb) WHERE observed=0");
            old.execSQL("CREATE INDEX known_rgb ON colors(rgb)");
            old.execSQL("INSERT INTO colors VALUES(?,?,0)", new Object[]{TransitColorStore.digest(idKey), 0x467abc});
            old.execSQL("INSERT INTO colors VALUES(?,?,1)", new Object[]{TransitColorStore.digest(savedKey), 0xefab23});
            old.setVersion(1);
        }

        require(color(db, Provider.AMAP, gz) == 0x467abc, "Binding a city lost the original ID-only color");
        require(color(db, Provider.AMAP, idOnly) == 0x467abc && color(db, Provider.AMAP, saved) == 0xefab23,
                "Upgrade lost previously saved colors");

        // Someone else's identically formatted provider ID cannot resolve via AMap's alias.
        require(color(db, Provider.BAIDU, idOnly) != 0x467abc, "Provider ID namespace leaked across sources");

        int other = color(db, Provider.AMAP, sh);
        require(other != 0x467abc, "Conflicting provider ID merged city-specific identities");
        require(color(db, Provider.AMAP, gz) == 0x467abc && color(db, Provider.AMAP, sh) == other,
                "Ambiguity changed a city-specific line");
        int unscoped = color(db, Provider.AMAP, idOnly);
        require(unscoped != 0x467abc && unscoped != other, "Ambiguous ID-only response inherited a city's color");

        RoutePlan.Step namedFirst = ride("南京", "only-later-without-city");
        int named = color(db, Provider.AMAP, namedFirst);
        require(named == color(db, Provider.AMAP, ride("", "only-later-without-city")),
                "ID-only reply did not reuse previously learned city association");

        // A fresh provider ID that points at two cities even within its first reply is permanently ambiguous.
        RoutePlan.Step ab = ride("北京", "same-batch-id"), cd = ride("成都", "same-batch-id");
        List<RoutePlan.Step> both = apply(db, Provider.AMAP, ab, cd);
        require(both.get(0).lineColorRgb != both.get(1).lineColorRgb, "Intra-batch collision merged two cities");
        color(db, Provider.AMAP, ab);
        int ambiguous = color(db, Provider.AMAP, ride("", "same-batch-id"));
        require(ambiguous != both.get(0).lineColorRgb && ambiguous != both.get(1).lineColorRgb,
                "A later observation treated an ambiguous ID as unique");

        try (SQLiteDatabase actual = SQLiteDatabase.openDatabase(db.getPath(), null, SQLiteDatabase.OPEN_READONLY);
             Cursor rows = actual.rawQuery("SELECT * FROM aliases", null)) {
            require(actual.getVersion() == 2 && rows.getColumnCount() == 2 && rows.getCount() > 0,
                    "Wrong alias schema after upgrade");
            int id = rows.getColumnIndexOrThrow("alias_hash"), key = rows.getColumnIndexOrThrow("line_hash");
            while (rows.moveToNext()) {
                require(rows.getString(id).matches("[a-f0-9]{64}"), "Raw ID persisted");
                String target = rows.getString(key);
                require(target == null || target.isEmpty() || target.matches("[a-f0-9]{64}"), "Raw line key persisted");
            }
        }
    }

    private static RoutePlan.Step ride(String city, String id) {
        return TransitColorStoreFixture.ride(city, "测试公交九路", id, RoutePlan.Vehicle.BUS);
    }

    private static int color(File db, Provider provider, RoutePlan.Step step) {
        return apply(db, provider, step).get(0).lineColorRgb;
    }

    private static List<RoutePlan.Step> apply(File db, Provider provider, RoutePlan.Step... steps) {
        RoutePlan route = new RoutePlan(provider, RoutePlan.Mode.TRANSIT, 2000, 360, List.of(steps));
        return TransitLineColors.apply(db, null, List.of(route)).get(0).steps;
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
