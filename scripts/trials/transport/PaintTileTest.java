package cn.mapsbridge.hook;

import cn.mapsbridge.hook.NativePlaceResponse.Wire;
import cn.mapsbridge.hook.NativeProto.Message;
import dev.mapsbridge.core.RoadTile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

final class PaintTileTest {
    static final RoadTile CELL = new RoadTile(14, 13489, 6208);
    static byte[] metadata(int kind, int layer) {
        Wire meta = new Wire();
        meta.integer(1, kind);
        meta.integer(2, 8);
        meta.integer(3, 4);
        meta.integer(4, layer);
        return meta.toByteArray();
    }

    static Wire request(int kind, int n, int zoom, int x, int y) {
        Wire xyz = new Wire(), cell = new Wire(), layer = new Wire(), body = new Wire();
        xyz.integer(1, zoom);
        xyz.integer(2, x);
        xyz.integer(3, y);
        cell.message(1, xyz);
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

    public static void main(String[] args) throws Exception {
        byte[] base = request(0, 1, 14, 13489, 6208).toByteArray();
        byte[] labels = request(2, 1, 14, 13489, 6208).toByteArray();
        for (int i = 0; i < 128; i++) {
            check((PaintTile.read(base, metadata(1, i)) != null) == (i == 1));
            check((PaintTile.read(labels, metadata(1, i)) != null) == (i == 57));
        }
        check(new PaintTile(CELL, false).equals(PaintTile.read(base, metadata(1, 1))));
        check(new PaintTile(CELL, true).equals(PaintTile.read(labels, metadata(1, 57))));
        check(PaintTile.read(base, metadata(3, 1)) == null);
        check(PaintTile.read(base, metadata(2, 1)) == null);
        check(PaintTile.read(labels, metadata(4, 2)) == null); // Real-time traffic
        check(PaintTile.read(labels, metadata(4, 53)) == null); // Wayfinding
        check(PaintTile.read(request(0, 1, 10, 843, 388).toByteArray(), metadata(1, 1)) == null);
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
