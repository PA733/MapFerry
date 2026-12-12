package cn.mapsbridge.hook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

import cn.mapsbridge.hook.NativePlaceResponse.Wire;
import cn.mapsbridge.hook.NativeProto.Message;
import dev.mapsbridge.core.RoadTile;

/** The two halves of a single road tile on the reviewed 26.49 GeoXP transport. */
record PaintTile(RoadTile cell, boolean labels) {
    static final int BASE = 1;
    static final int ADDITIVE_LABELS = 57;

    static PaintTile read(byte[] paint, byte[] metadata) {
        if (paint == null || metadata == null || paint.length > 131072 || metadata.length > 2048) return null;
        try {
            Message meta = new Message(ByteBuffer.wrap(metadata));
            long layer = meta.integer(4, -1);
            long reason = meta.integer(1, -1);
            // Cold display (1) and subsequent camera changes (4) both populate the visible map.
            if (layer != BASE && layer != ADDITIVE_LABELS || reason != 1 && reason != 4) return null;
            boolean labels = layer == ADDITIVE_LABELS;
            Message body = new Message(ByteBuffer.wrap(paint));
            // single() rejects batches. Keep alternate encodings, other paint styles,
            // offline requests, 3D coordinates and prefetch on the host path.
            if (body.integer(4, -1) != 1 || body.message(2).integer(1, -1) != (labels ? 2 : 0)) return null;
            Message item = body.message(1);
            if (item.hasAny(3, 4, 8, 26)) return null;
            Message xyz = item.message(1);
            if (xyz.fields.size() != 3) return null;
            RoadTile cell = new RoadTile(Math.toIntExact(xyz.integer(1, -1)), Math.toIntExact(xyz.integer(2, -1)),
                    Math.toIntExact(xyz.integer(3, -1)));
            return cell.zoom() >= 12 && cell.mayBeMainland() ? new PaintTile(cell, labels) : null;
        } catch (RuntimeException unsupported) {
            return null;
        }
    }

    /**
     * Encode one cioy item. The two GeoXP layers get the same complete image.
     * On 26.49 the most visible raster plane is ADDITIVE_STATIC_LABELS.
     */
    static byte[] response(RoadTile cell, byte[] jpeg) throws IOException {
        Wire xyz = new Wire();
        xyz.integer(1, cell.zoom());
        xyz.integer(2, cell.x());
        xyz.integer(3, cell.y());
        Wire projection = new Wire();
        projection.integer(1, 3);
        projection.integer(2, 1);
        Wire vector = new Wire();
        vector.message(1, xyz);
        vector.message(2, projection);
        if (jpeg == null || jpeg.length < 4 || jpeg[0] != (byte) 0xff || jpeg[1] != (byte) 0xd8
                || jpeg[jpeg.length - 2] != (byte) 0xff || jpeg[jpeg.length - 1] != (byte) 0xd9) {
            throw new IOException("Incomplete raster");
        }
        Wire raster = new Wire(), group = new Wire();
        raster.bytes(1, jpeg);
        group.message(1, raster);
        vector.message(11, group);
        vector.integer(14, 2);
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(vector.size() + 256);
        Deflater deflater = new Deflater(Deflater.BEST_SPEED, true);
        try (DeflaterOutputStream stream = new DeflaterOutputStream(buffer, deflater, 16384)) {
            vector.writeTo(stream);
        } finally {
            deflater.end();
        }
        byte[] data = buffer.toByteArray();
        for (int i = 0; i < data.length; i++) data[i] ^= 0x5f;
        Wire item = new Wire(), response = new Wire();
        item.bytes(3, data);
        response.message(1, item);
        return response.toByteArray();
    }
}
