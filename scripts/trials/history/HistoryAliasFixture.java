package com.ypemc.mapferry.ipc;

import android.os.Bundle;
import android.os.Parcel;
import dalvik.system.PathClassLoader;
import com.ypemc.mapferry.core.Provider;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/** Synthetic history in a disposable shell directory. Does not open the Maps app, store, or backend. */
public final class HistoryAliasFixture {
    private static final Provider[] SOURCES = {Provider.AMAP, Provider.BAIDU};
    private static final String SHARED_ID = "fixture-same-raw-id";
    private static String displayName(Provider provider) {
        return provider == Provider.AMAP ? "固定地点（展馆）" : "固定地点（书店）";
    }

    public static void main(String[] args) {
        try {
            String phase = args[0];
            File dir = new File(args[1]);
            File database = new File(dir, "aliases.db");
            if (phase.startsWith("bind-")) {
                contend(dir, database, phase.equals("bind-1") ? 1 : 2);
            } else if ("allocator-write".equals(phase)) {
                AliasAllocatorFixture.write(dir);
            } else if ("allocator-read".equals(phase)) {
                AliasAllocatorFixture.read(dir);
            } else {
                ClassLoader host = new PathClassLoader(args[2], HistoryAliasFixture.class.getClassLoader());
                try (PlaceAliasStore store = new PlaceAliasStore(database)) {
                    File history = new File(dir, "synthetic-history.pb");
                    if ("write".equals(phase)) write(host, store, history);
                    else if ("read".equals(phase)) read(host, store, history, dir);
                    else throw new IllegalArgumentException("Unknown phase");
                }
            }
            System.out.println("OK " + phase + " " + android.os.Process.myPid());
        } catch (Throwable cause) {
            cause.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static void contend(File dir, File database, int worker) throws Exception {
        require(new File(dir, "ready-" + worker).createNewFile(), "unexpected fixture state");
        File peer = new File(dir, "ready-" + (3 - worker));
        long deadline = android.os.SystemClock.elapsedRealtime() + 30000;
        while (!peer.exists()) {
            require(android.os.SystemClock.elapsedRealtime() < deadline, "second worker absent");
            Thread.sleep(25);
        }
        try (PlaceAliasStore store = new PlaceAliasStore(database);
             DataOutputStream out = new DataOutputStream(new FileOutputStream(new File(dir, "worker-" + worker)))) {
            PlaceAliasStore.Alias alias = store.getOrCreate(Provider.AMAP, "fixture-concurrent");
            require(AliasAllocatorFixture.tagged(alias.high) && alias.low == -1L,
                    "first concurrent allocation was not the unsigned maximum");
            out.writeLong(alias.high);
            out.writeLong(alias.low);
        }
    }

    private static void write(ClassLoader host, PlaceAliasStore store, File history) throws Exception {
        // 26.49 aywz.c (tag 1) contains cjyz rows. Its place arm (tag 4)
        // contains cjza.f (tag 4), the serialized native bkal feature ID.
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Class<?> point = host.loadClass("bkas"), proto = host.loadClass("cnrh");
        Object coordinates = point.getMethod("p").invoke(point.getConstructor(double.class, double.class)
                .newInstance(23.106, 113.325));
        byte[] sharedCoordinates = (byte[])proto.getMethod("toByteArray").invoke(coordinates);
        long expectedLow = -2L; // The two first-open workers consumed exactly one low.
        for (Provider source : SOURCES) {
            Bundle row = new Bundle();
            SearchWire.putPlaceId(row, source, SHARED_ID, displayName(source), store::getOrCreate);
            PlaceAliasStore.Alias alias = SearchWire.readAlias(transport(row));
            require(alias != null && SHARED_ID.equals(row.getString(SearchWire.ID)), "missing wire identity");
            require(AliasAllocatorFixture.tagged(alias.high) && alias.low == expectedLow,
                    "wrong unsigned countdown on wire");
            expectedLow--;
            Class<?> fidType = host.loadClass("bkal");
            String encoded = (String)fidType.getMethod("o", long.class, long.class).invoke(null, alias.high, alias.low);
            // Use the same ooi.t().m() identity accessor as the place-history writer.
            String text = (String)fidType.getMethod("m").invoke(featureFromText(host, encoded));
            ByteArrayOutputStream place = new ByteArrayOutputStream();
            place.write(field(1, displayName(source).getBytes(StandardCharsets.UTF_8)));
            place.write(field(4, text.getBytes(StandardCharsets.UTF_8)));
            place.write(field(5, sharedCoordinates));
            bytes.write(field(1, field(4, place.toByteArray())));
        }
        Bundle legacy = new Bundle(), oversize = new Bundle();
        SearchWire.putPlaceId(legacy, Provider.AMAP, SHARED_ID, null, null);
        SearchWire.putPlaceId(oversize, Provider.AMAP, new String(new char[201]).replace('\0', 'x'), "固定地点", store::getOrCreate);
        require(SHARED_ID.equals(legacy.getString(SearchWire.ID)) && SearchWire.readAlias(transport(legacy)) == null,
                "legacy result unexpectedly has alias");
        require("".equals(oversize.getString(SearchWire.ID)) && SearchWire.readAlias(transport(oversize)) == null,
                "oversize identity was issued or truncated");
        // A text recent is cjyz's other oneof arm, independently of either POI.
        bytes.write(field(1, field(5, field(2, "广州塔".getBytes(StandardCharsets.UTF_8)))));
        Object cache = parseCache(host, bytes.toByteArray());
        Files.write(history.toPath(), (byte[])host.loadClass("cnrh").getMethod("toByteArray").invoke(cache));
    }

    private static void read(ClassLoader host, PlaceAliasStore store, File history, File dir) throws Exception {
        Object cache = parseCache(host, Files.readAllBytes(history.toPath()));
        List<?> rows = (List<?>)host.loadClass("aywz").getField("c").get(cache);
        require(rows.size() == SOURCES.length + 1, "incorrect host cache size");
        Class<?> rowType = host.loadClass("cjyz");
        Method dedup = host.loadClass("aytg").getDeclaredMethod("w", rowType);
        dedup.setAccessible(true);
        Object firstKey = null;
        Object firstPoint = null;
        for (int i = 0; i < SOURCES.length; i++) {
            Object row = rows.get(i);
            require(rowType.getField("c").getInt(row) == 4, "not a place history row");
            Object key = dedup.invoke(null, row);
            require(key != null && !key.equals(firstKey), "history dedup collapsed distinct providers");
            firstKey = key;
            Object place = rowType.getField("d").get(row);
            Class<?> historyPlace = host.loadClass("cjza");
            Object coords = historyPlace.getField("h").get(place);
            require(coords != null && (i == 0 || coords.equals(firstPoint)), "expected colocated fixture stores");
            firstPoint = coords;
            String text = (String)historyPlace.getField("f").get(place);
            Object fid = featureFromText(host, text);
            Class<?> idType = host.loadClass("bkal");
            long high = idType.getField("b").getLong(fid);
            long low = idType.getField("c").getLong(fid);
            require(AliasAllocatorFixture.tagged(high) && low == -2L - i, "host history changed an unsigned ID");
            PlaceAliasStore.PlaceRef placeRef = SearchWire.readResolution(transport(
                    SearchWire.aliasResolution(store.resolve(high, low))));
            require(placeRef != null && placeRef.provider == SOURCES[i] && SHARED_ID.equals(placeRef.poiId)
                            && displayName(SOURCES[i]).equals(placeRef.displayName),
                    "history resolved to a different provider or place");
            PlaceAliasStore.Alias again = store.getOrCreate(SOURCES[i], SHARED_ID);
            require(again.high == high && again.low == low, "alias changed on restart");
            require(SearchWire.readResolution(transport(SearchWire.aliasResolution(store.resolve(high ^ 1L, low)))) == null
                    && store.resolve(high, 0) == null, "foreign alias claimed");
        }
        Object textRow = rows.get(SOURCES.length);
        require(rowType.getField("c").getInt(textRow) == 5, "not a text history row");
        Object textValue = rowType.getField("d").get(textRow);
        require("广州塔".equals(host.loadClass("cjzb").getField("d").get(textValue)), "changed text history");
        PlaceAliasStore.Alias concurrent = store.getOrCreate(Provider.AMAP, "fixture-concurrent");
        for (int worker = 1; worker <= 2; worker++) {
            try (DataInputStream in = new DataInputStream(new FileInputStream(new File(dir, "worker-" + worker)))) {
                require(in.readLong() == concurrent.high && in.readLong() == concurrent.low,
                        "concurrent first open assigned a different ID");
            }
        }
    }

    private static Object featureFromText(ClassLoader host, String text) throws Exception {
        // Native history click places the encoded feature ID on its builder.
        Class<?> builderType = host.loadClass("ool");
        Object builder = builderType.getConstructor().newInstance();
        builderType.getMethod("n", String.class).invoke(builder, text);
        return host.loadClass("ooi").getMethod("t").invoke(builderType.getMethod("a").invoke(builder));
    }

    private static Bundle transport(Bundle input) {
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeBundle(input);
            parcel.setDataPosition(0);
            return parcel.readBundle(HistoryAliasFixture.class.getClassLoader());
        } finally {
            parcel.recycle();
        }
    }

    private static Object parseCache(ClassLoader host, byte[] bytes) throws Exception {
        Class<?> proto = host.loadClass("cnrh");
        Object empty = host.loadClass("aywz").getField("a").get(null);
        return proto.getMethod("parseFrom", proto, byte[].class).invoke(null, empty, bytes);
    }

    private static byte[] field(int number, byte[] content) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        varint(out, number * 8 + 2);
        varint(out, content.length);
        out.write(content);
        return out.toByteArray();
    }

    private static void varint(ByteArrayOutputStream out, int n) {
        while (n >= 128) {
            out.write(128 | (n & 127));
            n >>>= 7;
        }
        out.write(n);
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
