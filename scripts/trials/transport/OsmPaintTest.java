package com.ypemc.mapferry.hook;

import android.os.Handler;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import com.ypemc.mapferry.hook.NativeProto.Message;
import com.ypemc.mapferry.core.OsmVectorTile;
import com.ypemc.mapferry.core.RoadTile;
import com.ypemc.mapferry.core.RoadViewport;
import com.ypemc.mapferry.core.VectorFixture;

/** Verify the bytes accepted by the Paint callback independently of the module's pair codec. */
final class OsmPaintTest {
    private static final RoadTile CELL = VectorFixture.CELL;

    private static Message unpack(byte[] reply) throws IOException {
        return unpack(reply, CELL, false);
    }

    private static Message unpack(byte[] reply, RoadTile expected, boolean raster) throws IOException {
        ByteBuffer field = new Message(ByteBuffer.wrap(reply)).message(1).single(3).bytes(2);
        byte[] payload = new byte[field.remaining()];
        field.get(payload);
        for (int i = 0; i < payload.length; i++) payload[i] ^= 0x5f;
        Inflater deflate = new Inflater(true);
        try (var stream = new InflaterInputStream(new ByteArrayInputStream(payload), deflate)) {
            Message tile = new Message(ByteBuffer.wrap(stream.readAllBytes()));
            Message cell = tile.message(1);
            check(cell.integer(1, 0) == expected.zoom() && cell.integer(2, 0) == expected.x()
                    && cell.integer(3, 0) == expected.y());
            check(tile.message(2).integer(1, 0) == 3 && tile.message(2).integer(2, 0) == 1);
            check(tile.integer(14, 0) == 2 && tile.hasAny(11) == raster);
            if (expected.equals(CELL)) check(string(tile.message(13).message(1), 1).contains("OpenStreetMap"));
            return tile;
        } finally {
            deflate.end();
        }
    }

    private static String string(Message msg, int tag) {
        return StandardCharsets.UTF_8.decode(msg.single(tag).bytes(2)).toString();
    }

    private static Message op(Message tile, int group, int i) {
        return new Message(tile.message(group).all(1).get(i).bytes(2));
    }

    private static void style(Message tile, Message op, int index, int kind) {
        int id = Math.toIntExact(op.integer(index, -1));
        Message style = new Message(tile.all(3).get(id).bytes(2));
        check(style.message(2).hasAny(kind));
    }

    private static void operations(byte[] packed) throws Exception {
        var pair = PaintTile.Planes.read(CELL, packed, true);
        Message base = unpack(pair.base()), labels = unpack(pair.labels());
        check(!labels.hasAny(6, 7, 8));
        Message point = op(base, 6, 0);
        style(base, point, 4, 9);
        check(base.message(7).all(1).size() == 2); // casing and carriageway
        Message line = op(base, 7, 1);
        style(base, line, 3, 4);
        check(line.hasAny(2) && line.integer(7, 0) >= 4);
        check(op(base, 8, 0).integer(7, 0) == 1);
        Message lake = op(base, 8, 1);
        style(base, lake, 3, 2);
        check(lake.message(1).integer(7, -1) == 0);
        Message roadLabel = op(base, 10, 0);
        style(base, roadLabel, 8, 3);
        check(roadLabel.hasAny(4) && string(roadLabel.message(1).message(1), 1).equals("测试路"));
        Message city = op(base, 10, 1);
        check(city.hasAny(3) && string(city.message(1).message(1), 1).equals("测试市"));
        Message marker = op(labels, 10, 0);
        style(labels, marker, 8, 3);
        check(string(marker.message(2).message(1), 1).equals("测试馆"));
        check(marker.message(3).message(1).single(1).bytes(2).equals(point.message(1).single(1).bytes(2)));
    }

    private static void queue(byte[] packed, boolean firstLabels) throws Exception {
        Handler.reset();
        List<Consumer<byte[]>> loaders = new ArrayList<>();
        List<byte[]> roads = new ArrayList<>(), names = new ArrayList<>();
        PaintQueue queue = new PaintQueue(new Handler(null), () -> true, (t, done) -> loaders.add(done), true);
        PaintTile prefetch = new PaintTile(CELL, PaintTile.Kind.ROAD_PREFETCH);
        queue.submit(prefetch, 10, data -> check(data == null));
        check(loaders.isEmpty());
        queue.submit(new PaintTile(CELL, firstLabels), 1, (firstLabels ? names : roads)::add);
        queue.submit(prefetch, 11, data -> check(data == null));
        loaders.get(0).accept(packed);
        // Independently drawable. Even a base-only navigation view must not
        // wait on the raster-only static-label timeout.
        check(names.size() + roads.size() == 1);
        Handler.advance(1200);
        queue.submit(new PaintTile(CELL, !firstLabels), 2, (firstLabels ? roads : names)::add);
        check(loaders.size() == 1 && names.size() == 1 && roads.size() == 1);
        queue.submit(prefetch, 12, data -> check(data == roads.get(0)));
        queue.submit(new PaintTile(CELL.parent(), PaintTile.Kind.ROAD_PREFETCH), 13, data -> check(data == null));
        check(unpack(roads.get(0)).hasAny(8) && !unpack(names.get(0)).hasAny(8));
        Handler.advance(16_000);
        queue.submit(new PaintTile(CELL, false), 3, roads::add);
        check(loaders.size() == 1 && roads.get(1) == roads.get(0));
        queue.clear();
        queue.submit(prefetch, 14, data -> check(data == null));
        queue.submit(new PaintTile(CELL, false), 4, roads::add);
        check(loaders.size() == 2);
        queue.clear();
        loaders.get(1).accept(packed);
        Handler.advance(16000);
        check(roads.size() == 3 && roads.get(2) == null && names.size() == 1);
    }

    private static void retry(byte[] bad, byte[] good) throws Exception {
        Handler.reset();
        List<Consumer<byte[]>> loaders = new ArrayList<>();
        List<byte[]> delivered = new ArrayList<>();
        PaintQueue queue = new PaintQueue(new Handler(null), () -> true, (t, done) -> loaders.add(done), true);
        PaintTile base = new PaintTile(CELL, false), labels = new PaintTile(CELL, true);
        queue.submit(base, 1, delivered::add);
        queue.submit(base, 1, delivered::add);
        loaders.get(0).accept(bad);
        check(delivered.size() == 1 && delivered.get(0) == null);
        queue.submit(labels, 2, delivered::add);
        queue.submit(base, 3, delivered::add);
        check(loaders.size() == 2);
        loaders.get(0).accept(bad);
        loaders.get(1).accept(good);
        check(delivered.size() == 3 && !unpack(delivered.get(1)).hasAny(8) && unpack(delivered.get(2)).hasAny(8));
        Handler.advance(301_000);
        queue.submit(base, 4, delivered::add);
        check(loaders.size() == 3);
    }

    private static void rapidPan(byte[] packed) {
        Handler.reset();
        int[] starts = {0};
        List<byte[]> delivered = new ArrayList<>();
        PaintQueue queue = new PaintQueue(new Handler(null), () -> true, (cell, done) -> {
            starts[0]++;
            done.accept(new PaintTile.Planes(packed, packed).pack(cell));
        }, true);
        // City views often request only the base. These completed cells must
        // not fill up the quota for outstanding downloads while panning.
        for (int i = 0; i < 220; i++) {
            RoadTile tile = new RoadTile(17, (CELL.x() << 3) + i % 20, (CELL.y() << 3) + i / 20);
            queue.submit(new PaintTile(tile, false), i, delivered::add);
        }
        check(starts[0] == 220 && delivered.size() == 220 && !delivered.contains(null));
    }

    private static void regional() throws Exception {
        for (RoadTile cell : List.of(new RoadTile(7, 100, 50), new RoadTile(8, 201, 100))) {
            var src = OsmVectorTile.decode(cell, VectorFixture.data());
            var pair = PaintTile.Planes.read(cell, OsmPaint.render(cell, List.of(src), true), true);
            Message base = unpack(pair.base(), cell, false);
            check(base.hasAny(8) && !base.hasAny(6) && base.hasAny(7) == (cell.zoom() == 8));
            check(string(op(base, 10, 0).message(1).message(1), 1).equals("测试市"));
            check(!unpack(pair.labels(), cell, false).hasAny(6, 7, 8, 10));
        }
    }

    private static void recovery(byte[] packed) {
        Handler.reset();
        Handler worker = new Handler(null);
        var view = new RoadViewport(14, CELL.x() * 4 + 2, CELL.y() * 4 + 2);
        List<Consumer<RoadViewport>> samples = new ArrayList<>();
        List<byte[]> results = new ArrayList<>();
        var recovery = new OsmRecovery(worker, samples::add, (cell, window, done) -> {
            check(cell.equals(CELL) && window == view);
            done.accept(packed);
        });
        RoadTile moved = new RoadTile(14, CELL.x() + 10, CELL.y());
        List<byte[]> first = new ArrayList<>();
        recovery.defer(CELL, 60_000, first::add);
        recovery.defer(moved, 60_000, first::add);
        check(recovery.affects(view) && !recovery.affects(null));
        check(!recovery.affects(RoadViewport.at(23.1091, 113.325, 14)));
        check(!recovery.affects(RoadViewport.at(39.9087, 116.3974, 16)));
        Handler.advance(8_000);
        recovery.defer(CELL, 52_000, first::add); // still too early
        Handler.advance(40_000);
        check(first.size() == 3 && first.stream().allMatch(data -> data == null) && samples.isEmpty());
        recovery.defer(CELL, 12_000, results::add);
        Handler.advance(2_000);
        recovery.defer(moved, 10_000, results::add);
        Handler.advance(9_999);
        check(samples.isEmpty() && results.isEmpty());
        Handler.advance(101);
        check(samples.size() == 1);
        check(!recovery.affects(view));
        samples.remove(0).accept(view);
        check(results.size() == 2 && results.get(0) == packed && results.get(1) == null);
        recovery.defer(CELL, 12_000, first::add); // a new cooldown must release the first attempt again
        check(first.size() == 4 && first.get(3) == null);
        Handler.advance(11_500);
        recovery.defer(CELL, 500, results::add);
        Handler.advance(600);
        samples.remove(0).accept(null);
        check(results.size() == 3 && results.get(2) == null);
        recovery.defer(CELL, 500, first::add);
        recovery.defer(CELL, 500, results::add);
        Handler.advance(600);
        recovery.defer(CELL, 500, first::add);
        recovery.defer(CELL, 500, results::add);
        recovery.cancel();
        samples.remove(0).accept(view);
        Handler.advance(5000);
        check(samples.isEmpty() && results.size() == 3);
    }

    private static void resume(byte[] packed) {
        Handler.reset();
        boolean[] visible = {false};
        List<byte[]> delivered = new ArrayList<>();
        PaintQueue queue = new PaintQueue(new Handler(null), () -> visible[0], (t, done) -> done.accept(packed), true);
        queue.submit(new PaintTile(CELL, false), 1, delivered::add);
        Handler.advance(1550); // the final layer-controller attachment attempt
        check(delivered.isEmpty());
        visible[0] = true;
        Handler.advance(200);
        check(delivered.size() == 1 && delivered.get(0) != null);
        visible[0] = false;
        queue.submit(new PaintTile(CELL, true), 2, delivered::add);
        Handler.advance(3000);
        check(delivered.size() == 2 && delivered.get(1) == null);
    }

    private static void markers(boolean vector) throws Exception {
        Handler.reset();
        RoadTile cell = new RoadTile(17, 107914, 49664);
        byte[] jpeg = {(byte) 0xff, (byte) 0xd8, 1, 2, 3, (byte) 0xff, (byte) 0xd9};
        OsmPaint.Plane base = new OsmPaint.Plane(cell, false), labels = new OsmPaint.Plane(cell, false);
        base.label(new int[]{22, 23}, "测试区", -1, 12, 12000, false);
        labels.label(new int[]{33, 44}, "旧标记", -1, 12, 9000, true);
        var pair = new PaintTile.Planes(base.finish(), labels.finish());
        byte[] plain = vector ? pair.labels() : PaintTile.response(cell, jpeg);
        long high = 0xfff10123456789abL;
        var first = new OsmPaint.Marker(100, 200, "测试馆", "博物馆", high, -1);
        var second = new OsmPaint.Marker(400, 500, "测试馆", "公园", high, -2);
        byte[] extra = OsmPaint.markers(cell, List.of(first, second), false, "测试来源");
        check(OsmPaint.markers(cell, List.of(), false, "测试来源") == null);
        List<Consumer<byte[]>> overlays = new ArrayList<>();
        List<byte[]> roads = new ArrayList<>(), shown = new ArrayList<>();
        var queue = new PaintQueue(new Handler(null), () -> true,
                (c, done) -> done.accept(vector ? pair.pack(cell) : jpeg), vector, (c, done) -> overlays.add(done));
        if (!vector) queue.presented(cell);
        queue.submit(new PaintTile(cell, false), 1, roads::add);
        check(overlays.isEmpty() && roads.size() == 1);
        check(Arrays.equals(roads.get(0), vector ? pair.base() : plain));
        queue.submit(new PaintTile(cell, true), 2, shown::add);
        check(overlays.size() == 1 && shown.isEmpty());
        overlays.get(0).accept(extra);
        overlays.get(0).accept(null);
        check(shown.size() == 1);
        Message result = unpack(shown.get(0), cell, !vector);
        if (!vector) check(result.message(11).message(1).single(1).bytes(2).equals(ByteBuffer.wrap(jpeg)));
        check(result.message(10).all(1).size() == 2 && !result.hasAny(6, 7, 8));
        for (int i = 0; i < 2; i++) {
            Message op = op(result, 10, i), identity = op.message(53863091);
            check(string(op.message(2).message(1), 1).equals("测试馆"));
            check(identity.single(3).bytes(1).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong() == high);
            check(identity.single(4).bytes(1).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong() == -1L - i);
        }
        for (byte[] missing : new byte[][]{null, new byte[]{1},
                OsmPaint.markers(cell.parent(), List.of(first), true, "测试来源")}) {
            int index = overlays.size();
            queue.submit(new PaintTile(cell, true), index + 2, shown::add);
            overlays.get(index).accept(missing);
            check(Arrays.equals(shown.get(index), plain));
        }
        queue.submit(new PaintTile(cell, true), 12, shown::add);
        queue.clear();
        overlays.get(4).accept(extra);
        check(shown.size() == 5 && shown.get(4) == null);
    }

    private static void overview() throws Exception {
        RoadTile overview = new RoadTile(10, 843, 388);
        List<OsmPaint.Marker> landmarks = List.of(
                new OsmPaint.Marker(256, 200, "测试站入口", "地铁出入口", -66, -1),
                new OsmPaint.Marker(308, 224, "测试公园", "公园", -66, -2),
                new OsmPaint.Marker(310, 226, "测试馆", "博物馆", -66, -3),
                new OsmPaint.Marker(2400, 1760, "测试站", "火车站", -66, -4));
        var pair = PaintTile.Planes.read(overview, OsmPaint.render(overview, List.of(), true, true, landmarks), true);
        Message base = unpack(pair.base(), overview, false);
        check(base.hasAny(8) && base.message(10).all(1).size() == 2);
        check(!unpack(pair.labels(), overview, false).hasAny(10));
        check(string(op(base, 10, 0).message(2).message(1), 1).equals("测试公园"));
        check(string(op(base, 10, 1).message(2).message(1), 1).equals("测试站"));
        check(op(base, 10, 1).message(53863091).single(4).bytes(1)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong() == -4);
    }

    public static void main(String[] args) throws Exception {
        List<OsmVectorTile> tiles = List.of(OsmVectorTile.decode(CELL, VectorFixture.data()));
        byte[] light = OsmPaint.render(CELL, tiles, false), dark = OsmPaint.render(CELL, tiles, true);
        check(!Arrays.equals(light, dark));
        operations(light);
        operations(dark);
        var separate = PaintTile.Planes.read(CELL, OsmPaint.render(CELL, tiles, false, true), true);
        Message geometry = unpack(separate.base()), fallback = unpack(separate.labels());
        check(!geometry.hasAny(6) && geometry.hasAny(7) && geometry.hasAny(8) && geometry.hasAny(10));
        check(fallback.hasAny(6) && string(op(fallback, 10, 0).message(2).message(1), 1).equals("测试馆"));
        markers(false);
        markers(true);
        overview();
        regional();
        recovery(light);
        rapidPan(light);
        resume(light);
        queue(light, false);
        queue(dark, true);
        retry(null, light);
        retry(Arrays.copyOf(light, 19), light);
        byte[] wrong = dark.clone();
        wrong[11] ^= 1;
        retry(wrong, dark);
        System.out.println("OsmPaintTest passed (LineOps, AreaOps, PointOps, LabelOps, pairing and cancellation)");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Invalid OSM Paint response");
    }
}
