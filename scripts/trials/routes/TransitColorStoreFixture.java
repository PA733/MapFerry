package com.ypemc.mapferry.ipc;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.SystemClock;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.MetroColorCatalog;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;
import com.ypemc.mapferry.core.TransitLineIdentity;
import com.ypemc.mapferry.core.TransitPalette;

/** Each phase runs in a fresh Android shell process against the same disposable database. */
public final class TransitColorStoreFixture {
    private static String line(String city, String name, String id) {
        return TransitLineIdentity.key(Provider.AMAP, ride(city, name, id, RoutePlan.Vehicle.BUS));
    }

    static RoutePlan.Step ride(String city, String name, String id, RoutePlan.Vehicle vehicle) {
        return new RoutePlan.Step(RoutePlan.Mode.TRANSIT, "乘车",
                List.of(Coordinates.gcj02(23.10, 113.31), Coordinates.gcj02(23.11, 113.32)),
                name, "示例甲站", "示例乙站", 1000, 180, vehicle, -1, "终点方向", 2,
                180, List.of(), city, id);
    }

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static void run(String[] args) throws Exception {
        String phase = args[0];
        File directory = new File(args[1]);
        File database = new File(directory, "test-colors.db");
        String forward = line("广州市", "测试一路(甲站--乙站)", "sample-outbound");
        String reverse = line("广州", "测试一路(乙站--甲站)", "sample-inbound");
        String guangzhou = line("广州", "测试二路", "sample-one-city");
        String otherCity = line("上海市", "测试二路", "sample-other-city");
        require(forward.equals(reverse) && !guangzhou.equals(otherCity), "Incorrect transport identity");
        String collision = collidingKey(guangzhou);
        if (phase.equals("write-1") || phase.equals("write-2")) {
            String ownKey = phase.equals("write-1") ? guangzhou : collision;
            String shared = phase.equals("write-1") ? forward : reverse;
            String otherPhase = phase.equals("write-1") ? "write-2" : "write-1";
            require(new File(directory, phase).createNewFile(), "Duplicate worker");
            long deadline = SystemClock.elapsedRealtime() + 25_000;
            while (!new File(directory, otherPhase).exists()) {
                require(SystemClock.elapsedRealtime() < deadline, "Second worker did not start");
                Thread.sleep(20);
            }
            try (TransitColorStore store = new TransitColorStore(database)) {
                Map<String, Integer> colors = store.assign(Set.of(shared, ownKey), Map.of(), Set.of(), Map.of());
                require(colors.size() == 2, "Incomplete write");
                System.out.println("OK " + android.os.Process.myPid() + " " + colors.get(shared)
                        + " " + colors.get(ownKey));
            }
            return;
        }
        if (!phase.equals("verify") || args.length != 5) throw new IllegalArgumentException("Unexpected phase");
        int sharedColor = Integer.parseInt(args[2]);
        int firstColor = Integer.parseInt(args[3]);
        int secondColor = Integer.parseInt(args[4]);
        Set<String> keys = new HashSet<>(Arrays.asList(forward, guangzhou, collision, otherCity));
        try (TransitColorStore store = new TransitColorStore(database)) {
            // Existing lines retain their assigned colors, even if now visible alongside an
            // official line of that color. New lines must avoid colors reserved by this response.
            Map<String, Integer> colors = store.assign(keys, Map.of(), Set.of(sharedColor), Map.of());
            require(colors.keySet().equals(keys), "Wrong identities after reopen");
            require(colors.get(forward) == sharedColor && colors.get(guangzhou) == firstColor
                    && colors.get(collision) == secondColor, "Stored color changed");
            require(new HashSet<>(colors.values()).size() == keys.size(), "Generated colors collided");
            for (int rgb : colors.values()) require(rgb >= 0 && rgb <= 0xffffff, "Invalid RGB");
            require(store.assign(Set.of(otherCity), Map.of(), Set.of(), Map.of()).get(otherCity).equals(colors.get(otherCity)),
                    "Route alternatives affected assignment");
            for (int i = 0; i < 4096; i++) {
                String newLine = "测试铁路/" + i;
                int preferred = firstCandidate(newLine);
                if (colors.containsValue(preferred)) continue;
                require(store.assign(Set.of(newLine), Map.of(), Set.of(preferred), Map.of()).get(newLine) != preferred,
                        "Official color reused for a new line");
                keys.add(newLine);
                break;
            }
            require(keys.size() == 5, "Could not probe reservation of an unused color");
            int official = firstColor ^ 0xff00;
            Set<String> seen = Set.of(guangzhou, otherCity);
            Map<String, Integer> observed = Map.of(guangzhou, official, otherCity, official);
            require(store.assign(seen, observed, Set.of(official), Map.of()).equals(observed), "Observed colors did not win");
        }
        try (TransitColorStore store = new TransitColorStore(database)) {
            int official = firstColor ^ 0xff00;
            require(store.assign(Set.of(guangzhou, otherCity), Map.of(), Set.of(), Map.of())
                    .equals(Map.of(guangzhou, official, otherCity, official)), "Upgrade lost on reopen");
        }
        Set<String> hashes = new HashSet<>();
        for (String key : keys) hashes.add(digest(key));
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(database.getPath(), null, SQLiteDatabase.OPEN_READONLY);
             Cursor rows = db.rawQuery("SELECT * FROM colors", null)) {
            require(rows.getColumnCount() == 3, "Unexpected stored metadata");
            int hash = rows.getColumnIndexOrThrow("line_hash");
            int rgb = rows.getColumnIndexOrThrow("rgb");
            int observed = rows.getColumnIndexOrThrow("observed");
            Set<String> updated = Set.of(digest(guangzhou), digest(otherCity));
            while (rows.moveToNext()) {
                require(rows.getInt(observed) == (updated.contains(rows.getString(hash)) ? 1 : 0),
                        "Unexpected source indicator");
                require(rows.getType(rgb) == Cursor.FIELD_TYPE_INTEGER && hashes.remove(rows.getString(hash)),
                        "Unexpected or repeated stored line key");
            }
            require(hashes.isEmpty(), "Missing persisted line");
        }
        verifyServiceColors(new File(directory, "service-colors.db"));
        LineColorAliasFixture.verify(new File(directory, "upgrade-colors.db"));
        System.out.println("OK " + android.os.Process.myPid());
    }

    private static void verifyServiceColors(File db) throws Exception {
        // Fixed synthetic catalog entry; equal displayed names must not cross vehicle types.
        String name = "示例一号线";
        RoutePlan.Step metro = ride("广州市", name, "test-metro-id", RoutePlan.Vehicle.METRO);
        RoutePlan.Step bus = ride("广州市", name, "test-bus-id", RoutePlan.Vehicle.BUS);
        List<RoutePlan.Step> initial = apply(db, null, metro, bus);
        int generated = initial.get(0).lineColorRgb;
        int busColor = initial.get(1).lineColorRgb;
        require(generated >= 0 && busColor >= 0 && busColor != generated, "Missing generated service colors");
        int supplied = generated ^ 0xff;
        int reference = supplied ^ 0xff00;
        String row = "440100\t广州\t" + name + "\t" + String.format(java.util.Locale.ROOT, "%06X", reference) + "\n";
        MetroColorCatalog catalog = MetroColorCatalog.read(new ByteArrayInputStream(row.getBytes(StandardCharsets.UTF_8)));
        require(apply(db, null, metro.withLineColor(supplied), bus).get(0).lineColorRgb == supplied,
                "Supplier color did not supersede a generated color");
        List<RoutePlan.Step> matched = apply(db, catalog, metro.withLineColor(supplied), bus);
        require(matched.get(0).lineColorRgb == reference && matched.get(1).lineColorRgb == busColor,
                "Wrong catalog precedence or vehicle scope");
        RoutePlan.Step remembered = apply(db, null, metro, bus).get(0);
        require(remembered.lineColorRgb == reference, "Missing source color erased the latest known mapping");
        require(remembered.geometry.equals(metro.geometry) && remembered.lineId.equals(metro.lineId)
                && remembered.lineCity.equals(metro.lineCity) && remembered.durationSeconds == metro.durationSeconds
                && remembered.headsign.equals(metro.headsign) && remembered.stopCount == metro.stopCount,
                "Color assignment changed unrelated ride details");
    }

    private static List<RoutePlan.Step> apply(File db, MetroColorCatalog catalog, RoutePlan.Step... steps) {
        RoutePlan route = new RoutePlan(Provider.AMAP, RoutePlan.Mode.TRANSIT, 2000, 360, Arrays.asList(steps));
        RoutePlan result = TransitLineColors.apply(db, catalog, List.of(route)).get(0);
        require(result.distanceMeters == route.distanceMeters && result.durationSeconds == route.durationSeconds,
                "Color assignment changed the plan summary");
        return result.steps;
    }

    private static int firstCandidate(String key) throws Exception {
        return TransitPalette.choose(digest(key), unused -> false);
    }

    private static String collidingKey(String first) throws Exception {
        int target = firstCandidate(first);
        for (int i = 0; i < 4096; i++) {
            String other = "广州/公交/测试支线" + i;
            if (firstCandidate(other) == target) return other;
        }
        throw new AssertionError("Could not construct controlled palette collision");
    }

    private static String digest(String key) throws Exception {
        byte[] bytes = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(64);
        for (byte value : bytes) {
            hex.append(Character.forDigit((value >>> 4) & 15, 16));
            hex.append(Character.forDigit(value & 15, 16));
        }
        return hex.toString();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
