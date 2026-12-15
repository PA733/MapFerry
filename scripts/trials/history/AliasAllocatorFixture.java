package com.ypemc.mapferry.ipc;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.os.Bundle;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Place;

import java.io.File;

/** Edge cases use private databases under the fixture directory, independently of the native history cache. */
final class AliasAllocatorFixture {
    private static final long FFF = 0xfff0_0000_0000_0000L;
    private static final long LEGACY_HIGH = 0x1234567812345678L;
    private static final long V2_HIGH = 0xfff123456789abcdL;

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

    private static void suggestions(File dir) {
        File file = new File(dir, "reservations.db");
        SuggestionTickets tickets = new SuggestionTickets();
        try (PlaceAliasStore store = new PlaceAliasStore(file); SQLiteDatabase db = open(file)) {
            var a = tickets.issue(store, Provider.AMAP, "one", "广州塔", 1);
            var b = tickets.issue(store, Provider.BAIDU, "one", "广州塔广场", 1);
            require(a.high == b.high && a.low != b.low && store.issued(a) && store.issued(b), "distinct local numbers");
            require(store.resolve(a.high, a.low) == null && store.resolve(b.high, b.low) == null
                    && scalar(db, "SELECT COUNT(*) FROM aliases") == 0, "suggestion display persisted places");
            require(tickets.issue(store, Provider.AMAP, "one", "广州塔", 1).low == a.low, "unstable candidate");
            require(tickets.select(store, new PlaceAliasStore.Alias(a.high ^ 1L, a.low), Provider.AMAP, 1) == null
                    && tickets.select(store, b, Provider.AMAP, 1) == null
                    && tickets.select(store, b, Provider.BAIDU, 2) == null, "wrong namespace, source or generation");
            require("广州塔广场".equals(tickets.select(store, b, Provider.BAIDU, 1).displayName), "selected label");
            require(scalar(db, "SELECT COUNT(*) FROM aliases") == 1 && store.resolve(a.high, a.low) == null,
                    "unselected sibling was committed");
            require(tickets.issue(store, Provider.BAIDU, "one", "另一候选名", 1).low == b.low
                    && "广州塔广场".equals(store.resolve(b.high, b.low).displayName), "display renamed a saved place");
            require(tickets.searchResult(store, Provider.AMAP, "one", "广州塔", 1).low == a.low,
                    "formal submit broke reserved identity");
            require(tickets.issue(store, Provider.AMAP, "", "测试", 1) == null
                    && tickets.issue(store, Provider.BAIDU, "invalid|id", "测试", 1) == null, "incomplete id");
            var revoked = tickets.issue(store, Provider.AMAP, "revoked", "测试", 1);
            tickets.clear();
            require(tickets.select(store, revoked, Provider.AMAP, 1) == null
                    && store.resolve(revoked.high, revoked.low) == null && store.issued(revoked), "revoked selection");
            var displaced = tickets.issue(store, Provider.BAIDU, "old", "测试", 2);
            for (int i = 0; i < 100; i++) tickets.issue(store, Provider.AMAP, "fixed-" + i, "固定地点", 2);
            require(tickets.select(store, displaced, Provider.BAIDU, 2) == null
                    && scalar(db, "SELECT COUNT(*) FROM aliases") == 2, "evicted reservation or leaked response");
            require(!store.issued(new PlaceAliasStore.Alias(a.high, -257)), "unissued pair classified as reserved");
        }
        File edge = new File(dir, "reservations-edges.db");
        try (PlaceAliasStore store = new PlaceAliasStore(edge); SQLiteDatabase db = open(edge)) {
            db.execSQL("UPDATE installation SET next_low=2");
            var first = tickets.issue(store, Provider.BAIDU, "first", "甲", 3);
            var last = tickets.issue(store, Provider.AMAP, "last", "乙", 3);
            require(first.low == 2 && last.low == 1 && store.issued(last), "reservation crossed zero");
            expectExhausted(store);
            require(tickets.select(store, last, Provider.AMAP, 3) != null, "lost the last reserved ID");
        }
    }

    static void write(File dir) {
        try (PlaceAliasStore store = new PlaceAliasStore(new File(dir, "osm.db"))) {
            SuggestionTickets tickets = new SuggestionTickets();
            Place tower = Place.osm("W10", "广州塔", "阅江西路", Coordinates.wgs84(23.1090145, 113.3191477), "塔");
            Place station = Place.osm("N10", "广州塔", "艺苑路", Coordinates.wgs84(23.1090407, 113.3180431), "车站");
            var chosen = tickets.issue(store, Provider.OSM, tower.id, tower.name, 1, tower);
            var ignored = tickets.issue(store, Provider.OSM, station.id, station.name, 1, station);
            require(store.resolve(chosen.high, chosen.low) == null && store.resolve(ignored.high, ignored.low) == null,
                    "stored unselected OSM candidates");
            require(tickets.select(store, chosen, Provider.OSM, 1).poiId.equals("W10"), "OSM selection missing");
            require(store.existing(Provider.OSM, station.id) == null, "other suggestion committed");
            var formal = tickets.searchResult(store, Provider.OSM, station.id, station.name, 1, station);
            require(chosen.low != formal.low && ignored.low == formal.low, "typed OSM identities conflated");
        }
        suggestions(dir);
        File edge = new File(dir, "allocator-edges.db");
        try (PlaceAliasStore store = new PlaceAliasStore(edge); SQLiteDatabase db = open(edge)) {
            require(db.getVersion() == 3, "expected v3 schema");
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
            Bundle withoutAlias = new Bundle();
            SearchWire.putPlaceId(withoutAlias, Provider.BAIDU, "past-end", "固定地点", store::getOrCreate);
            require("past-end".equals(withoutAlias.getString(SearchWire.ID)) && SearchWire.readAlias(withoutAlias) == null,
                    "a failed alias allocation discarded the provider result");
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
        // Seed an installed v2 database with the original ID, cursor and no name column.
        try (SQLiteDatabase db = open(new File(dir, "allocator-v2.db"))) {
            db.execSQL("CREATE TABLE installation (singleton INTEGER PRIMARY KEY CHECK(singleton=1),"
                    + "high INTEGER NOT NULL CHECK(typeof(high)='integer' AND high<>0),"
                    + "next_low INTEGER NOT NULL CHECK(typeof(next_low)='integer'))");
            db.execSQL("CREATE TABLE aliases (low INTEGER PRIMARY KEY CHECK(low<>0),"
                    + "provider TEXT NOT NULL, poi_id TEXT NOT NULL, UNIQUE(provider,poi_id))");
            db.execSQL("INSERT INTO installation VALUES(1,?,-2)", new Object[]{V2_HIGH});
            db.execSQL("INSERT INTO aliases VALUES(-1,'AMAP','v2-place')");
            db.setVersion(2);
        }
    }

    static void read(File dir) {
        try (PlaceAliasStore store = new PlaceAliasStore(new File(dir, "osm.db"))) {
            var way = store.existing(Provider.OSM, "W10");
            var node = store.existing(Provider.OSM, "N10");
            var tower = store.osmCard(way, "W10");
            var station = store.osmCard(node, "N10");
            require(tower.name.equals("广州塔") && tower.address.equals("阅江西路") && tower.details.category.equals("塔"),
                    "OSM selection did not survive restart");
            require(station.details.category.equals("车站") && station.coordinates.crs == Coordinates.Crs.WGS84
                    && Math.abs(station.coordinates.longitude - 113.3180431) < 1e-8, "wrong OSM position");
            require(store.osmCard(way, "N10") == null && store.osmCard(
                    new PlaceAliasStore.Alias(way.high ^ 1, way.low), "W10") == null, "accepted mismatched OSM key");
        }
        try (PlaceAliasStore store = new PlaceAliasStore(new File(dir, "reservations.db"))) {
            var a = store.existing(Provider.AMAP, "one");
            var b = store.existing(Provider.BAIDU, "one");
            require(a.low == -1 && b.low == -2 && a.high == b.high && store.existing(Provider.AMAP, "revoked") == null,
                    "selection did not survive restart");
            require(store.getOrCreate(Provider.AMAP, "fresh").low == -257, "process restart reused a reservation");
        }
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
            require(db.getVersion() == 3 && scalar(db, "SELECT COUNT(*) FROM aliases") == 0,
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
        File migrated = new File(dir, "allocator-v2.db");
        try (PlaceAliasStore store = new PlaceAliasStore(migrated); SQLiteDatabase db = open(migrated)) {
            PlaceAliasStore.PlaceRef old = store.resolve(V2_HIGH, -1L);
            require(db.getVersion() == 3 && old != null && old.provider == Provider.AMAP
                            && "v2-place".equals(old.poiId) && old.displayName == null,
                    "migration lost the v2 binding or invented a name");
            Bundle result = new Bundle();
            SearchWire.putPlaceId(result, Provider.AMAP, "v2-place", "固定地点（东门）", store::getOrCreate);
            PlaceAliasStore.Alias existing = SearchWire.readAlias(result);
            require(existing != null && existing.high == V2_HIGH && existing.low == -1L
                            && "固定地点（东门）".equals(store.resolve(existing.high, existing.low).displayName),
                    "failed to enrich the original v2 binding");
            store.getOrCreate(Provider.AMAP, "v2-place", "固定地点（南门）");
            store.fillMissingDisplayName(existing, "详情中的简称");
            store.getOrCreate(Provider.AMAP, "v2-place");
            store.getOrCreate(Provider.AMAP, "v2-place", " ");
            store.getOrCreate(Provider.AMAP, "v2-place", "字".repeat(257));
            store.rememberDisplayName(new PlaceAliasStore.Alias(V2_HIGH ^ 1, -1L), "另一安装的地点");
            store.rememberDisplayName(new PlaceAliasStore.Alias(V2_HIGH, -2L), "不存在的地点");
            require("固定地点（南门）".equals(store.resolve(V2_HIGH, -1L).displayName),
                    "an ID-only or blank-name result clobbered the last provider name");
            require(store.resolve(V2_HIGH, -2L) == null && store.resolve(V2_HIGH ^ 1, -1L) == null,
                    "a mismatched pair received a local name");
            PlaceAliasStore.Alias next = store.getOrCreate(Provider.BAIDU, "v2-place", "另一固定地点");
            require(next.high == V2_HIGH && next.low == -2L && scalar(db, "SELECT COUNT(*) FROM aliases") == 2,
                    "migration or lookup changed the allocation cursor");
        }
        try (PlaceAliasStore reopened = new PlaceAliasStore(migrated)) {
            require("固定地点（南门）".equals(reopened.resolve(V2_HIGH, -1L).displayName)
                            && "另一固定地点".equals(reopened.resolve(V2_HIGH, -2L).displayName),
                    "updated names were not durable and provider-specific");
        }
        require(SQLiteDatabase.deleteDatabase(migrated), "could not clear the isolated fixture database");
        try (PlaceAliasStore newInstall = new PlaceAliasStore(migrated)) {
            PlaceAliasStore.Alias reusedLow = newInstall.getOrCreate(Provider.AMAP, "new-place", "重装后的地点");
            require(reusedLow.high != V2_HIGH && reusedLow.low == -1L
                            && newInstall.resolve(V2_HIGH, reusedLow.low) == null
                            && "重装后的地点".equals(newInstall.resolve(reusedLow.high, reusedLow.low).displayName),
                    "a reused low half linked two installations");
        }
    }
}
