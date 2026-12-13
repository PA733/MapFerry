package cn.mapsbridge.hook;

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

import cn.mapsbridge.hook.NativeProto.Message;
import dev.mapsbridge.core.OsmVectorTile;
import dev.mapsbridge.core.RoadTile;
import dev.mapsbridge.core.VectorFixture;

/** Verify the bytes accepted by the Paint callback independently of the module's pair codec. */
final class OsmPaintTest {
    private static final RoadTile CELL = VectorFixture.CELL;

    private static Message unpack(byte[] reply) throws IOException {
        ByteBuffer field = new Message(ByteBuffer.wrap(reply)).message(1).single(3).bytes(2);
        byte[] payload = new byte[field.remaining()];
        field.get(payload);
        for (int i = 0; i < payload.length; i++) payload[i] ^= 0x5f;
        Inflater deflate = new Inflater(true);
        try (var stream = new InflaterInputStream(new ByteArrayInputStream(payload), deflate)) {
            Message tile = new Message(ByteBuffer.wrap(stream.readAllBytes()));
            Message cell = tile.message(1);
            check(cell.integer(1, 0) == CELL.zoom() && cell.integer(2, 0) == CELL.x() && cell.integer(3, 0) == CELL.y());
            check(tile.message(2).integer(1, 0) == 3 && tile.message(2).integer(2, 0) == 1);
            check(tile.integer(14, 0) == 2 && !tile.hasAny(11));
            check(string(tile.message(13).message(1), 1).contains("OpenStreetMap"));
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
        queue.submit(new PaintTile(CELL, firstLabels), 1, (firstLabels ? names : roads)::add);
        loaders.get(0).accept(packed);
        // Independently drawable. Even a base-only navigation view must not
        // wait on the raster-only static-label timeout.
        check(names.size() + roads.size() == 1);
        Handler.advance(1200);
        queue.submit(new PaintTile(CELL, !firstLabels), 2, (firstLabels ? roads : names)::add);
        check(loaders.size() == 1 && names.size() == 1 && roads.size() == 1);
        check(unpack(roads.get(0)).hasAny(8) && !unpack(names.get(0)).hasAny(8));
        Handler.advance(16_000);
        queue.submit(new PaintTile(CELL, false), 3, roads::add);
        check(loaders.size() == 1 && roads.get(1) == roads.get(0));
        queue.clear();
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

    public static void main(String[] args) throws Exception {
        List<OsmVectorTile> tiles = List.of(OsmVectorTile.decode(CELL, VectorFixture.data()));
        byte[] light = OsmPaint.render(CELL, tiles, false), dark = OsmPaint.render(CELL, tiles, true);
        check(!Arrays.equals(light, dark));
        operations(light);
        operations(dark);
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
