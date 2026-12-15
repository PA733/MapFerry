package com.ypemc.mapferry.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import com.ypemc.mapferry.core.OsmVectorTile.Kind;
import com.ypemc.mapferry.core.OsmVectorTile.Tags;

/** Bounded reader for the OpenMapTiles subset of Mapbox Vector Tile 2.x. */
final class MvtReader {
    private static final int MAX_FEATURES = 30_000;
    private static final int MAX_COORDINATES = 320_000;
    private static final int MAX_TABLE = 65_536;
    private final OsmVectorTile output;
    private int features, coordinates;

    private MvtReader(OsmVectorTile output) { this.output = output; }

    static void decode(byte[] data, OsmVectorTile output) throws IOException {
        MvtReader reader = new MvtReader(output);
        Cursor tile = new Cursor(data, 0, data.length);
        int layers = 0;
        while (tile.more()) {
            int field = tile.tag();
            if (field == 26) {
                check(++layers <= 64);
                reader.layer(tile.part());
            } else tile.skip(field);
        }
        check(layers > 0);
    }

    private void layer(Cursor in) throws IOException {
        String name = "";
        int extent = 4096, version = 1;
        List<String> keys = new ArrayList<>(), values = new ArrayList<>();
        List<Cursor> rows = new ArrayList<>();
        while (in.more()) {
            int field = in.tag();
            switch (field) {
                case 10 -> name = in.text();
                case 18 -> {
                    check(++features <= MAX_FEATURES);
                    rows.add(in.part());
                }
                case 26 -> {
                    check(keys.size() < MAX_TABLE);
                    keys.add(in.text());
                }
                case 34 -> {
                    check(values.size() < MAX_TABLE);
                    values.add(value(in.part()));
                }
                case 40 -> extent = in.positive();
                case 120 -> version = in.positive();
                default -> in.skip(field);
            }
        }
        check(!name.isEmpty() && version == 2 && extent >= 256 && extent <= 65_536);
        switch (name) {
            case "transportation", "transportation_name", "aeroway", "water", "waterway", "water_name",
                 "landuse", "landcover", "park", "building", "place", "poi", "aerodrome_label",
                 "mountain_peak", "housenumber" -> {
                for (Cursor row : rows) feature(name, extent, row, keys, values);
            }
        }
    }

    private static String value(Cursor in) throws IOException {
        String value = "";
        while (in.more()) {
            int field = in.tag();
            switch (field) {
                case 10 -> value = in.text();
                case 32, 40, 56 -> value = Long.toString(in.varint());
                case 48 -> value = Integer.toString(in.signed());
                default -> in.skip(field);
            }
        }
        return value;
    }

    private void feature(String layer, int extent, Cursor in, List<String> keys, List<String> values)
            throws IOException {
        int type = 0, rank = 0;
        String name = "", chinese = "", ref = "", category = "", subclass = "", structure = "";
        Cursor geometry = null;
        while (in.more()) {
            int field = in.tag();
            switch (field) {
                case 18 -> {
                    Cursor tags = in.part();
                    while (tags.more()) {
                        int key = tags.index(keys.size());
                        String value = values.get(tags.index(values.size()));
                        switch (keys.get(key)) {
                            case "name" -> name = value;
                            case "name:zh-Hans", "name:zh-Hans-CN" -> chinese = value;
                            case "name:zh", "name:zh-CN" -> { if (chinese.isEmpty()) chinese = value; }
                            case "ref", "housenumber" -> ref = value;
                            case "class" -> category = value;
                            case "subclass" -> subclass = value;
                            case "brunnel" -> structure = value;
                            case "rank" -> {
                                try { rank = Integer.parseInt(value); }
                                catch (NumberFormatException ignored) { rank = 0; }
                            }
                        }
                    }
                }
                case 24 -> type = in.positive();
                case 34 -> {
                    check(geometry == null);
                    geometry = in.part();
                }
                default -> in.skip(field);
            }
        }
        check(geometry != null && geometry.more() && type >= 1 && type <= 3);
        if (!chinese.isEmpty()) name = chinese;
        if (name.isEmpty()) name = ref;
        name = name.trim();
        if (name.length() > 96 || name.chars().anyMatch(Character::isISOControl)) name = "";
        if (type == 1 && name.isEmpty() && !"poi".equals(layer)) return;
        Tags tags = new Tags(layer, category, subclass, structure, name, rank);
        geometry(geometry, extent, type, tags);
    }

    // The cursor is shared by all MoveTo/LineTo commands, even after ClosePath.
    private void geometry(Cursor in, int extent, int type, Tags tags) throws IOException {
        int x = 0, y = 0;
        Kind kind = type == 1 ? Kind.POINT : type == 2 ? Kind.LINE : Kind.POLYGON;
        List<double[]> paths = new ArrayList<>();
        while (in.more()) {
            int move = in.positive(), count = move >>> 3;
            check((move & 7) == 1 && count > 0 && (type == 1 ? count <= 4096 : count == 1));
            check(count <= MAX_COORDINATES - coordinates);
            coordinates += count;
            for (int i = 0; i < count; i++) {
                x = next(in, x, extent);
                y = next(in, y, extent);
                if (type == 1) paths.add(new double[]{x, y});
            }
            if (type == 1) continue;

            int draw = in.positive();
            count = draw >>> 3;
            check((draw & 7) == 2 && count >= type - 1 && count <= MAX_COORDINATES - coordinates);
            coordinates += count;
            OsmPaths.Buffer path = new OsmPaths.Buffer();
            path.add(x, y);
            long winding = 0;
            int firstX = x, firstY = y;
            for (int i = 0; i < count; i++) {
                int nx = next(in, x, extent), ny = next(in, y, extent);
                winding += (long) x * ny - (long) y * nx;
                x = nx;
                y = ny;
                path.add(x, y);
            }
            if (type == 3) {
                check(in.positive() == 15);
                path.unclose();
                winding += (long) x * firstY - (long) y * firstX;
                if (winding == 0 || path.size < 6) continue;
                if (winding > 0 && !paths.isEmpty()) {
                    output.add(kind, tags, extent, paths);
                    paths.clear();
                } else if (winding < 0 && paths.isEmpty()) continue;
            }
            if (path.size >= 4) paths.add(path.get());
        }
        if (!paths.isEmpty()) output.add(kind, tags, extent, paths);
    }

    private static int next(Cursor in, int coordinate, int extent) throws IOException {
        long next = (long) coordinate + in.signed();
        check(next >= -extent && next <= 2L * extent);
        return (int) next;
    }

    private static void check(boolean valid) throws IOException {
        if (!valid) throw new IOException("Invalid vector data");
    }

    private static final class Cursor {
        final byte[] data;
        final int end;
        int at;

        Cursor(byte[] data, int at, int end) {
            this.data = data;
            this.at = at;
            this.end = end;
        }

        boolean more() { return at < end; }

        long varint() throws IOException {
            long result = 0;
            for (int shift = 0; shift <= 63; shift += 7) {
                check(more());
                int b = data[at++] & 255;
                check(shift < 63 || b <= 1);
                result |= (long) (b & 127) << shift;
                if (b < 128) return result;
            }
            throw new IOException("Invalid vector integer");
        }

        int positive() throws IOException {
            long value = varint();
            check(value >= 0 && value <= Integer.MAX_VALUE);
            return (int) value;
        }

        int signed() throws IOException {
            long value = varint();
            check(value >= 0 && value <= 0xffffffffL);
            return ((int) value >>> 1) ^ -((int) value & 1);
        }

        int index(int size) throws IOException {
            int value = positive();
            check(value < size);
            return value;
        }

        int tag() throws IOException {
            int value = positive();
            check(value >= 8);
            return value;
        }

        Cursor part() throws IOException {
            int size = positive();
            check(size <= end - at);
            int start = at;
            at += size;
            return new Cursor(data, start, at);
        }

        String text() throws IOException {
            Cursor text = part();
            if (text.end - text.at > 1024) return "";
            return new String(data, text.at, text.end - text.at, StandardCharsets.UTF_8);
        }

        void skip(int field) throws IOException {
            switch (field & 7) {
                case 0 -> varint();
                case 1 -> at += 8;
                case 2 -> part();
                case 5 -> at += 4;
                default -> throw new IOException("Invalid vector field");
            }
            check(at <= end);
        }
    }
}
