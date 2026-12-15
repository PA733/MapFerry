package com.ypemc.mapferry.hook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.Inflater;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

import com.ypemc.mapferry.hook.NativePlaceResponse.Wire;
import com.ypemc.mapferry.hook.NativeProto.Message;
import com.ypemc.mapferry.core.RoadTile;
import com.ypemc.mapferry.core.OsmVectorTile;

/** Single-cell requests on the verified GeoXP road transport. */
record PaintTile(RoadTile cell, Kind kind) {
    static final int BASE = 1;
    static final int ADDITIVE_LABELS = 57;
    private static final int LOCAL_RECOMMENDATIONS = 29;
    private static final int BASEMAP_PHOTOS = 42;
    enum Kind { ROADS, LABELS, ROAD_PREFETCH }
    enum Action { LOAD, CACHE_ONLY, ORIGINAL }

    PaintTile(RoadTile cell, boolean labels) {
        this(cell, labels ? Kind.LABELS : Kind.ROADS);
    }

    boolean labels() { return kind == Kind.LABELS; }

    /** Independent of the static-label request. These two optional Maps layers can arrive
     * as a batch. Do not change personal places, category searches, traffic or alerts. */
    record Recommendations(List<RoadTile> cells) {
        Set<RoadTile> covered() {
            Set<RoadTile> eligible = new HashSet<>();
            for (RoadTile cell : cells) {
                if (!OsmVectorTile.covering(cell).isEmpty()) eligible.add(cell);
            }
            return eligible;
        }

        byte[] empty() throws IOException {
            Wire batch = new Wire();
            for (RoadTile cell : cells) {
                byte[] item = wrap(header(cell));
                batch.write(item, 0, item.length);
            }
            return batch.toByteArray();
        }

        /** A border batch can include both suppliers. Verify each returned XYZ against the
         * request before copying any bytes. Keep the complete envelope for unmatched cells. */
        byte[] filter(byte[] raw, Set<RoadTile> eligible) throws IOException {
            if (eligible.isEmpty() || raw.length > 2 * 1024 * 1024) return null;
            Message batch = new Message(ByteBuffer.wrap(raw));
            if (batch.all(1).size() != cells.size()) return null;
            Wire filtered = new Wire();
            int start = 0, n = 0;
            for (int i = 0; i < batch.fields.size(); i++) {
                var field = batch.fields.get(i);
                if (field.number != 1) continue;
                RoadTile expected = cells.get(n++);
                Message item = new Message(field.bytes(2));
                var data = item.single(3);
                if (data == null) continue;
                if (!matches(data.bytes(2), expected)) return null;
                if (!eligible.contains(expected)) continue;
                filtered.write(raw, start, field.offset - start);
                byte[] empty = wrap(header(expected));
                filtered.write(empty, 0, empty.length);
                start = i + 1 == batch.fields.size() ? raw.length : batch.fields.get(i + 1).offset;
            }
            if (start == 0) return null;
            filtered.write(raw, start, raw.length - start);
            return filtered.toByteArray();
        }

        private static boolean matches(ByteBuffer data, RoadTile expected) {
            // Only decode the leading XYZ field, never POI text or feature IDs.
            byte[] prefix = new byte[Math.min(data.remaining(), 512)];
            data.get(prefix);
            for (int i = 0; i < prefix.length; i++) prefix[i] ^= 0x5f;
            Inflater inflater = new Inflater(true);
            try {
                inflater.setInput(prefix);
                byte[] header = new byte[96];
                int read = inflater.inflate(header);
                if (read < 2 || header[0] != 10 || header[1] <= 0 || header[1] > read - 2) return false;
                Message xyz = new Message(ByteBuffer.wrap(header, 2, header[1]));
                return xyz.integer(1, -1) == expected.zoom() && xyz.integer(2, -1) == expected.x()
                        && xyz.integer(3, -1) == expected.y();
            } catch (java.util.zip.DataFormatException invalid) {
                return false;
            } finally {
                inflater.end();
            }
        }
    }

    static Recommendations recommendations(byte[] paint, byte[] metadata) {
        if (paint == null || metadata == null || paint.length > 131072 || metadata.length > 2048) return null;
        try {
            Message meta = new Message(ByteBuffer.wrap(metadata));
            long layer = meta.integer(4, -1), reason = meta.integer(1, -1);
            if (layer != LOCAL_RECOMMENDATIONS && layer != BASEMAP_PHOTOS || reason != 1 && reason != 4) return null;
            Message body = new Message(ByteBuffer.wrap(paint));
            if (body.integer(4, -1) != 1 || body.message(2).integer(1, -1) != 2) return null;
            var rows = body.all(1);
            if (rows.isEmpty() || rows.size() > 8) return null;
            List<RoadTile> cells = new ArrayList<>(rows.size());
            for (var row : rows) {
                Message item = new Message(row.bytes(2));
                var extra = item.single(25);
                if (item.fields.size() != (extra == null ? 1 : 2) || extra != null && extra.type != 2) return null;
                Message xyz = item.message(1);
                if (xyz.fields.size() != 3) return null;
                RoadTile cell = new RoadTile(Math.toIntExact(xyz.integer(1, -1)), Math.toIntExact(xyz.integer(2, -1)),
                        Math.toIntExact(xyz.integer(3, -1)));
                if (!cell.supportsMarkers() || !cells.isEmpty() && cell.zoom() != cells.get(0).zoom()) return null;
                cells.add(cell);
            }
            for (RoadTile cell : cells) if (cell.mayBeMainland()) return new Recommendations(cells);
            return null;
        } catch (RuntimeException unsupported) {
            return null;
        }
    }

    /** Tile worker only. Selection can still be pending when the factory first calls read(). */
    Action action(boolean vector) {
        if (kind == Kind.ROAD_PREFETCH) {
            // A successful Google prefetch masks the later visible OSM request.
            // Never start provider downloads for a speculative viewport.
            return vector && !OsmVectorTile.covering(cell).isEmpty() ? Action.CACHE_ONLY : Action.ORIGINAL;
        }
        return vector || cell.zoom() >= 12 ? Action.LOAD : Action.ORIGINAL;
    }

    static PaintTile read(byte[] paint, byte[] metadata) {
        return read(paint, metadata, false);
    }

    static PaintTile read(byte[] paint, byte[] metadata, boolean vector) {
        if (paint == null || metadata == null || paint.length > 131072 || metadata.length > 2048) return null;
        try {
            Message meta = new Message(ByteBuffer.wrap(metadata));
            long layer = meta.integer(4, -1);
            long reason = meta.integer(1, -1);
            if (layer != BASE && layer != ADDITIVE_LABELS) return null;
            // Display (1), camera change (4), or the observed online road prefetch (3).
            boolean prefetch = reason == 3;
            if (prefetch) {
                if (!vector || layer != BASE || meta.integer(2, -1) != 8 || meta.integer(3, -1) != 4) return null;
            } else if (reason != 1 && reason != 4) return null;
            boolean labels = layer == ADDITIVE_LABELS;
            Message body = new Message(ByteBuffer.wrap(paint));
            // single() rejects batches. Keep alternate encodings, other paint styles,
            // offline requests and 3D coordinates on the host path.
            if (body.integer(4, -1) != 1 || body.message(2).integer(1, -1) != (labels ? 2 : 0)) return null;
            Message item = body.message(1);
            if (item.hasAny(3, 4, 8, 26)) return null;
            if (prefetch) {
                // The only optional field alongside XYZ is an opaque string.
                // Do not interpret it, retain it, or send it to the provider.
                var extra = item.single(25);
                if (item.fields.size() != (extra == null ? 1 : 2) || extra != null && extra.type != 2) return null;
            }
            Message xyz = item.message(1);
            if (xyz.fields.size() != 3) return null;
            RoadTile cell = new RoadTile(Math.toIntExact(xyz.integer(1, -1)), Math.toIntExact(xyz.integer(2, -1)),
                    Math.toIntExact(xyz.integer(3, -1)));
            if (cell.zoom() < (vector ? OsmVectorTile.MIN_ZOOM : 12) || !cell.mayBeMainland()) return null;
            return prefetch ? new PaintTile(cell, Kind.ROAD_PREFETCH) : new PaintTile(cell, labels);
        } catch (RuntimeException unsupported) {
            return null;
        }
    }

    /** Local coordinates are alternating signed deltas, extent 4096 from the northwest. */
    static Wire header(RoadTile cell) {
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
        return vector;
    }

    /** The two raster planes get the same image. OSM supplies separate native drawing operations. */
    static byte[] response(RoadTile cell, byte[] jpeg) throws IOException {
        if (jpeg == null || jpeg.length < 4 || jpeg[0] != (byte) 0xff || jpeg[1] != (byte) 0xd8
                || jpeg[jpeg.length - 2] != (byte) 0xff || jpeg[jpeg.length - 1] != (byte) 0xd9) {
            throw new IOException("Incomplete raster");
        }
        Wire vector = header(cell);
        raster(vector, jpeg);
        return wrap(vector);
    }

    private static void raster(Wire vector, byte[] jpeg) {
        Wire raster = new Wire(), group = new Wire();
        raster.bytes(1, jpeg);
        group.message(1, raster);
        vector.message(11, group);
    }

    /** The optional plane replaces only OSM's POIs. Raster labels still carry the original JPEG. */
    static byte[] withMarkers(RoadTile cell, byte[] jpeg, byte[] markers) throws IOException {
        if (markers.length > 64 * 1024) throw new IOException("Oversized marker plane");
        Message body = new Message(ByteBuffer.wrap(markers)), xyz = body.message(1);
        if (xyz.integer(1, -1) != cell.zoom() || xyz.integer(2, -1) != cell.x()
                || xyz.integer(3, -1) != cell.y() || !body.message(10).hasAny(1)
                || body.hasAny(6, 7, 8, 11, 14)) throw new IOException("Wrong marker plane");
        Wire vector = new Wire();
        vector.write(markers, 0, markers.length);
        if (jpeg != null) raster(vector, jpeg);
        return wrap(vector);
    }

    static byte[] wrap(Wire vector) throws IOException {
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

    /** Module-private shared-memory envelope. The enclosed Paint responses are independent. */
    record Planes(byte[] base, byte[] labels) {
        private static final int MAGIC = 0x4f534d01;

        int size() { return base == labels ? base.length : base.length + labels.length; }

        byte[] pack(RoadTile cell) {
            return ByteBuffer.allocate(20 + base.length + labels.length).putInt(MAGIC).putInt(cell.zoom()).putInt(cell.x())
                    .putInt(cell.y()).putInt(base.length).put(base).put(labels).array();
        }

        static Planes read(RoadTile cell, byte[] bytes, boolean vector) throws IOException {
            if (!vector) {
                byte[] image = response(cell, bytes);
                return new Planes(image, image);
            }
            ByteBuffer input = ByteBuffer.wrap(bytes);
            if (input.remaining() < 20 || input.getInt() != MAGIC || input.getInt() != cell.zoom()
                    || input.getInt() != cell.x() || input.getInt() != cell.y()) throw new IOException("Wrong vector tile");
            int split = input.getInt();
            if (split < 4 || split > input.remaining() - 4) throw new IOException("Missing vector plane");
            byte[] base = new byte[split], labels = new byte[input.remaining() - split];
            input.get(base).get(labels);
            return new Planes(base, labels);
        }
    }
}
