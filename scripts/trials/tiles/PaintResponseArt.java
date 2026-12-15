package com.ypemc.mapferry.hook;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import dalvik.system.PathClassLoader;
import com.ypemc.mapferry.hook.NativePlaceResponse.Wire;
import com.ypemc.mapferry.core.OsmVectorTile;
import com.ypemc.mapferry.core.RoadTile;
import com.ypemc.mapferry.core.VectorFixture;

/** Parse the identical synthetic MVT through both actual Maps APK codecs. No RPCs or live hooks. */
public final class PaintResponseArt {
    private final ClassLoader loader;
    private final Method parse, serialize;
    private final boolean archive;

    private PaintResponseArt(String path, boolean archive) throws Exception {
        this.archive = archive;
        loader = new PathClassLoader(path, getClass().getClassLoader());
        Class<?> proto = loader.loadClass(archive ? "cnov" : "cnrh");
        parse = proto.getMethod("parseFrom", proto, byte[].class);
        serialize = proto.getMethod("toByteArray");
    }

    private Object decode(String name, byte[] bytes) throws Exception {
        Object instance = loader.loadClass(name).getField("a").get(null);
        return parse.invoke(null, instance, bytes);
    }

    private static Object field(Object owner, String field) throws Exception {
        return owner.getClass().getField(field).get(owner);
    }

    private static Object first(Object owner, String name) throws Exception {
        return ((List<?>) field(owner, name)).get(0);
    }

    // Exercise the extension copy used by bkym.f, without rendering or sending an ID.
    private void verifyFeatureId(long high, long low, boolean present) throws Exception {
        Class<?> registryType = loader.loadClass("com.google.protobuf.ExtensionRegistryLite");
        Object registry = registryType.getConstructor().newInstance();
        Object source = loader.loadClass("ciik").getField("V").get(null);
        Object target = loader.loadClass("cilk").getField("w").get(null);
        registryType.getMethod("c", loader.loadClass("cnrf")).invoke(registry, source);
        Wire data = new Wire();
        data.fixed64(3, high);
        data.fixed64(4, low);
        data.integer(7, 1);
        Class<?> proto = loader.loadClass("cnrh");
        Object parsed;
        if (present) {
            byte[] vector = OsmPaint.markers(new RoadTile(17, 107914, 49664),
                    Collections.singletonList(new OsmPaint.Marker(1100, 1700, "测试馆", "公园", high, low)),
                    false, "测试来源");
            Object instance = loader.loadClass("ciij").getField("a").get(null);
            Object tile = proto.getMethod("parseFrom", proto, byte[].class, registryType)
                    .invoke(null, instance, vector, registry);
            parsed = first(field(tile, "j"), "c");
            check("测试馆".equals(field(first(field(parsed, "f"), "c"), "c")));
        } else {
            parsed = loader.loadClass("cikj").getField("a").get(null);
        }

        Class<?> copy = loader.loadClass("cbbb"), feature = loader.loadClass("cilh");
        Class<?> extension = loader.loadClass("cnqr");
        Object mapper = copy.getConstructor(loader.loadClass("cnrc"), feature)
                .newInstance(parsed, feature.getField("a").get(null));
        copy.getMethod("e", extension, extension).invoke(mapper, source, target);
        Object result = copy.getMethod("d").invoke(mapper);
        Wire expected = new Wire();
        if (present) expected.message(25000019, data);
        check(Arrays.equals(expected.toByteArray(), (byte[]) serialize.invoke(result)));
        if (!present) return;
        Object payload = feature.getMethod("q", extension).invoke(result, target);
        Object id = loader.loadClass("bkal").getMethod("d", loader.loadClass("ciju"))
                .invoke(null, payload);
        check((long) field(id, "b") == high && (long) field(id, "c") == low);
    }

    private void verify() throws Exception {
        if (!archive) {
            verifyFeatureId(0x123456789L, -7L, true);
            verifyFeatureId(-9L, 0x987654321L, true);
            verifyFeatureId(0, 0, false);
        }
        GeoXpTiles bridge = new GeoXpTiles(loader, archive ? GeoXpTiles.Revision.MAPS_26_48 : GeoXpTiles.Revision.MAPS_26_49);
        Class<?> status = loader.loadClass(archive ? "azvu" : "azyd");
        for (GeoXpTiles.Failure error : GeoXpTiles.Failure.values()) {
            Object entry = Arrays.stream(status.getEnumConstants())
                    .filter(v -> ((Enum<?>) v).name().equals(error.name())).findFirst().orElseThrow();
            check((int) field(entry, "t") == error.code);
        }
        Wire config = new Wire(), fetcher = new Wire(), storage = new Wire();
        storage.text(1, "online");
        storage.text(2, "other");
        fetcher.message(3, storage);
        config.message(1, fetcher);
        Object original = decode(archive ? "cdzz" : "cecm", config.toByteArray());
        Object updated = bridge.isolatedConfig(original);
        Object disk = field(field(updated, "c"), "e");
        check(field(disk, "c").equals("") && field(disk, "d").equals("other"));
        check(Arrays.equals((byte[]) serialize.invoke(original), config.toByteArray()));

        // Preserve both the reason and the single-cell shape across the host's own codec.
        for (var area : List.of(new RoadTile(7, 100, 50), new RoadTile(8, 201, 100), new RoadTile(10, 843, 388))) {
            byte[] overview = PaintTileTest.request(0, 1, area.zoom(), area.x(), area.y(), 25).toByteArray();
            Object overviewRequest = decode(archive ? "cimd" : "cioq", overview);
            for (int reason : new int[]{3, 1, 4}) {
                Object meta = decode(archive ? "cieb" : "cigp", PaintTileTest.metadata(reason, 1));
                PaintTile parsed = PaintTile.read((byte[]) serialize.invoke(overviewRequest),
                        (byte[]) serialize.invoke(meta), true);
                check(parsed != null && parsed.cell().equals(area) && parsed.action(true) == (reason == 3
                        ? PaintTile.Action.CACHE_ONLY : PaintTile.Action.LOAD));
            }
            var data = OsmVectorTile.decode(area, VectorFixture.data());
            var planes = PaintTile.Planes.read(area, OsmPaint.render(area, List.of(data), true), true);
            Object tile = unpack(planes.base());
            check(field(tile, "k") == null && ((List<?>) field(field(tile, "h"), "b")).size() == 2);
            check(field(tile, "f") == null && (field(tile, "g") != null) == (area.zoom() >= 8));
            Object label = first(field(tile, "j"), "c");
            check(field(first(field(label, "e"), "c"), "c").equals("测试市"));
        }

        var cell = VectorFixture.CELL;
        OsmVectorTile source = OsmVectorTile.decode(cell, VectorFixture.data());
        byte[] packed = OsmPaint.render(cell, Collections.singletonList(source), false);
        var pair = PaintTile.Planes.read(cell, packed, true);
        for (boolean labels : new boolean[]{false, true}) {
            byte[] request = PaintTileTest.request(labels ? 2 : 0, 1, cell.zoom(), cell.x(), cell.y()).toByteArray();
            byte[] meta = PaintTileTest.metadata(1, labels ? 57 : 1);
            Object decoded = decode(archive ? "cimd" : "cioq", request);
            Object metadata = decode(archive ? "cieb" : "cigp", meta);
            check(new PaintTile(cell, labels).equals(PaintTile.read(
                    (byte[]) serialize.invoke(decoded), (byte[]) serialize.invoke(metadata))));
            byte[] response = labels ? pair.labels() : pair.base();
            Object tile = unpack(response);
            check(field(tile, "k") == null && !((List<?>) field(tile, "d")).isEmpty());
            Object label = first(field(tile, "j"), "c");
            String text = (String) field(first(field(label, labels ? "f" : "e"), "c"), "c");
            check(text.equals(labels ? "测试馆" : "测试路"));
            if (!labels) {
                check(field(first(field(tile, "f"), "b"), "c") != null); // PointOps
                check(field(first(field(tile, "g"), "b"), "c") != null); // LineOps
                check(((List<?>) field(field(tile, "h"), "b")).size() == 2); // AreaOps
            }
        }
    }

    private Object unpack(byte[] response) throws Exception {
        Object envelope = decode(archive ? "ciml" : "cioy", response);
        Object item = first(envelope, "b");
        ByteBuffer encoded = new NativeProto.Message(ByteBuffer.wrap((byte[]) serialize.invoke(item))).single(3).bytes(2);
        byte[] body = new byte[encoded.remaining()];
        encoded.get(body);
        for (int i = 0; i < body.length; i++) body[i] ^= 0x5f;
        Inflater inflater = new Inflater(true);
        try (var in = new InflaterInputStream(new ByteArrayInputStream(body), inflater)) {
            return decode(archive ? "cifu" : "ciij", in.readAllBytes());
        } finally {
            inflater.end();
        }
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Incompatible Paint contract");
    }

    public static void main(String[] args) {
        try {
            new PaintResponseArt(args[0], args[1].equals("26.48")).verify();
            System.out.println("OK Paint " + args[1]);
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
            System.exit(1);
        }
    }
}
