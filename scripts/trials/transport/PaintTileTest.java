package com.ypemc.mapferry.hook;

import com.ypemc.mapferry.hook.NativePlaceResponse.Wire;
import com.ypemc.mapferry.hook.NativeProto.Message;
import com.ypemc.mapferry.core.RoadTile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

final class PaintTileTest {
    static final RoadTile CELL = new RoadTile(14, 13489, 6208);
    static byte[] metadata(int kind, int layer) {
        return metadata(kind, layer, 8, 4);
    }

    private static byte[] metadata(int kind, int layer, int source, int target) {
        Wire meta = new Wire();
        meta.integer(1, kind);
        meta.integer(2, source);
        meta.integer(3, target);
        meta.integer(4, layer);
        return meta.toByteArray();
    }

    static Wire request(int kind, int n, int zoom, int x, int y) {
        return request(kind, n, zoom, x, y, 0);
    }

    // The city overview's background request has one XYZ and a string in
    // item field 25. The test value is synthetic, no opaque host data is kept.
    static Wire request(int kind, int n, int zoom, int x, int y, int extra) {
        Wire xyz = new Wire(), cell = new Wire(), layer = new Wire(), body = new Wire();
        xyz.integer(1, zoom);
        xyz.integer(2, x);
        xyz.integer(3, y);
        cell.message(1, xyz);
        if (extra == 25) cell.text(25, "fixture");
        else if (extra == 26) cell.integer(26, 1);
        else if (extra != 0) cell.message(extra, new Wire());
        for (int i = 0; i < n; i++) body.message(1, cell);
        layer.integer(1, kind);
        body.message(2, layer);
        body.integer(4, 1);
        return body;
    }

    private static Message unpack(byte[] response) throws IOException {
        Message result = new Message(ByteBuffer.wrap(response));
        ByteBuffer tile = result.message(1).single(3).bytes(2);
        byte[] bytes = new byte[tile.remaining()];
        tile.get(bytes);
        for (int i = 0; i < bytes.length; i++) bytes[i] ^= 0x5f;
        Inflater decoder = new Inflater(true);
        try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(bytes), decoder)) {
            return new Message(ByteBuffer.wrap(in.readAllBytes()));
        } finally {
            decoder.end();
        }
    }

    static void check(boolean accepted) {
        if (!accepted) throw new AssertionError();
    }

    private static void mapRecommendations() throws Exception {
        RoadTile foreign = new RoadTile(14, 8192, 8192);
        var mixed = new PaintTile.Recommendations(java.util.List.of(CELL, foreign));
        check(mixed.covered().equals(java.util.Set.of(CELL)));
        byte[] jpeg = {(byte) 0xff, (byte) 0xd8, 1, (byte) 0xff, (byte) 0xd9};
        byte[] first = PaintTile.response(CELL, jpeg), outside = PaintTile.response(foreign, jpeg);
        Wire payload = new Wire(), expected = new Wire();
        payload.write(first);
        payload.write(outside);
        payload.integer(2, 42);
        expected.write(PaintTile.wrap(PaintTile.header(CELL)));
        expected.write(outside);
        expected.integer(2, 42);
        check(Arrays.equals(expected.toByteArray(), mixed.filter(payload.toByteArray(), mixed.covered())));
        check(mixed.filter(first, mixed.covered()) == null);
        var reversed = new PaintTile.Recommendations(java.util.List.of(foreign, CELL));
        check(reversed.filter(payload.toByteArray(), mixed.covered()) == null);
        for (int layer : new int[]{29, 42}) {
            byte[] meta = metadata(4, layer);
            byte[] multi = request(2, 8, 14, 13489, 6208, 25).toByteArray();
            var batch = PaintTile.recommendations(multi, meta);
            check(batch != null && batch.cells().size() == 8 && batch.covered().contains(CELL));
            Message response = new Message(ByteBuffer.wrap(batch.empty()));
            check(response.all(1).size() == 8);
            for (var item : response.all(1)) {
                ByteBuffer in = item.bytes(2);
                byte[] bytes = new byte[in.remaining()];
                in.get(bytes);
                Wire row = new Wire();
                row.bytes(1, bytes);
                Message empty = unpack(row.toByteArray());
                check(!empty.hasAny(6, 7, 8, 10, 11) && empty.message(1).integer(2, -1) == CELL.x());
            }
            check(PaintTile.recommendations(request(2, 9, 14, 13489, 6208).toByteArray(), meta) == null);
            check(PaintTile.recommendations(request(2, 1, 14, 13489, 6208, 26).toByteArray(), meta) == null);
            check(PaintTile.recommendations(request(2, 1, 6, 52, 24).toByteArray(), meta) == null);
            check(PaintTile.recommendations(request(0, 1, 14, 13489, 6208).toByteArray(), meta) == null);
            check(PaintTile.recommendations(multi, metadata(3, layer)) == null);
            check(PaintTile.recommendations(new byte[]{-1}, meta) == null);
            for (int untouched : new int[]{1, 2, 24, 30, 33, 40, 44, 57, 61}) {
                check(PaintTile.recommendations(multi, metadata(1, untouched)) == null);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        mapRecommendations();
        byte[] base = request(0, 1, 14, 13489, 6208).toByteArray();
        byte[] labels = request(2, 1, 14, 13489, 6208).toByteArray();
        for (int i = 0; i < 128; i++) {
            check((PaintTile.read(base, metadata(1, i)) != null) == (i == 1));
            check((PaintTile.read(labels, metadata(1, i)) != null) == (i == 57));
        }
        check(new PaintTile(CELL, false).equals(PaintTile.read(base, metadata(1, 1))));
        check(new PaintTile(CELL, true).equals(PaintTile.read(labels, metadata(1, 57))));
        check(PaintTile.read(base, metadata(3, 1)) == null);
        byte[] overview = request(0, 1, 10, 843, 388, 25).toByteArray();
        PaintTile warm = PaintTile.read(overview, metadata(3, 1), true);
        check(warm != null && warm.kind() == PaintTile.Kind.ROAD_PREFETCH);
        check(warm.action(true) == PaintTile.Action.CACHE_ONLY);
        check(warm.action(false) == PaintTile.Action.ORIGINAL); // raster provider selected after startup
        check(PaintTile.read(overview, metadata(3, 1, 0, 4), true) == null);
        check(PaintTile.read(overview, metadata(3, 1, 8, 0), true) == null);
        check(PaintTile.read(request(0, 1, 14, 13387, 7151, 25).toByteArray(), metadata(3, 1), true)
                .action(true) == PaintTile.Action.ORIGINAL); // Hong Kong
        check(PaintTile.read(request(0, 1, 12, 3338, 1778, 25).toByteArray(), metadata(3, 1), true)
                .action(true) == PaintTile.Action.ORIGINAL); // an uncertain source footprint
        check(PaintTile.read(base, metadata(3, 1), true).action(true) == PaintTile.Action.CACHE_ONLY);
        check(PaintTile.read(overview, metadata(1, 1), true).action(false) == PaintTile.Action.ORIGINAL);
        check(PaintTile.read(overview, metadata(3, 1), false) == null);
        check(PaintTile.read(labels, metadata(3, 57), true) == null);
        for (int extra : new int[]{3, 4, 8, 26, 30}) {
            check(PaintTile.read(request(0, 1, 10, 843, 388, extra).toByteArray(), metadata(3, 1), true) == null);
        }
        check(PaintTile.read(request(0, 2, 10, 843, 388, 25).toByteArray(), metadata(3, 1), true) == null);
        check(PaintTile.read(request(0, 1, 8, 210, 97, 25).toByteArray(), metadata(3, 1), true)
                .action(true) == PaintTile.Action.CACHE_ONLY);
        check(PaintTile.read(request(2, 1, 10, 843, 388, 25).toByteArray(), metadata(3, 1), true) == null);
        for (int i = 0; i < 128; i++) {
            check((PaintTile.read(overview, metadata(3, i), true) != null) == (i == 1));
            check((PaintTile.read(overview, metadata(i, 1), true) != null) == (i == 1 || i == 3 || i == 4));
        }
        check(PaintTile.read(base, metadata(2, 1)) == null);
        check(PaintTile.read(labels, metadata(4, 2)) == null); // Real-time traffic
        check(PaintTile.read(labels, metadata(4, 53)) == null); // Wayfinding
        check(PaintTile.read(request(0, 1, 10, 843, 388).toByteArray(), metadata(1, 1)) == null);
        check(PaintTile.read(request(0, 1, 10, 843, 388).toByteArray(), metadata(1, 1), true) != null);
        for (var cell : java.util.List.of(new RoadTile(8, 210, 97), new RoadTile(7, 100, 50))) {
            byte[] low = request(0, 1, cell.zoom(), cell.x(), cell.y()).toByteArray();
            check(PaintTile.read(low, metadata(1, 1)) == null);
            check(PaintTile.read(low, metadata(1, 1), true).action(true) == PaintTile.Action.LOAD);
            check(PaintTile.read(low, metadata(4, 1), true).action(false) == PaintTile.Action.ORIGINAL);
        }
        check(PaintTile.read(request(0, 1, 5, 25, 12).toByteArray(), metadata(1, 1), true) == null);
        Wire custom = request(0, 1, 14, 13489, 6208);
        custom.integer(4, 2);
        check(PaintTile.read(custom.toByteArray(), metadata(1, 1)) == null);
        check(PaintTile.read(request(0, 1, -1, 0, 0).toByteArray(), metadata(1, 1)) == null);
        check(PaintTile.read(request(0, 2, 14, 13489, 6208).toByteArray(), metadata(1, 1)) == null);
        check(PaintTile.read(request(0, 1, 23, 0, 0).toByteArray(), metadata(1, 1)) == null);
        check(PaintTile.read(request(0, 1, 14, 16384, 0).toByteArray(), metadata(1, 1)) == null);
        check(PaintTile.read(request(0, 1, 14, 8192, 8192).toByteArray(), metadata(1, 1)) == null);
        check(PaintTile.read(new byte[]{10, -1, 1}, metadata(1, 1)) == null);
        check(PaintTile.read(new byte[131073], metadata(1, 1)) == null);
        check(PaintTile.read(base, new byte[0]) == null);
        check(PaintTile.read(null, null) == null);
        byte[] jpeg = {(byte) 0xff, (byte) 0xd8, 1, 2, 3, (byte) 0xff, (byte) 0xd9};
        Message image = unpack(PaintTile.response(CELL, jpeg));
        check(image.message(1).integer(1, -1) == CELL.zoom());
        check(image.message(1).integer(2, -1) == CELL.x());
        check(image.message(1).integer(3, -1) == CELL.y());
        check(image.message(11).message(1).single(1).bytes(2).equals(ByteBuffer.wrap(jpeg)));
        check(PaintTile.read(labels, metadata(4, 57)) != null);
        try {
            PaintTile.response(CELL, null);
            throw new AssertionError("Empty tile accepted");
        } catch (IOException expected) {}
        try {
            PaintTile.response(CELL, Arrays.copyOf(jpeg, jpeg.length - 1));
            throw new AssertionError("Truncated JPEG accepted");
        } catch (IOException expected) {}
        System.out.println("PaintTileTest passed");
    }
}
