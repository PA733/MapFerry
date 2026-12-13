package cn.mapsbridge.hook;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import cn.mapsbridge.hook.NativePlaceResponse.Wire;
import dev.mapsbridge.core.OsmVectorTile;
import dev.mapsbridge.core.OsmVectorTile.Feature;
import dev.mapsbridge.core.RoadTile;

/** Builds the two Paint network responses in the module. No Maps classes, views or renderer calls. */
public final class OsmPaint {
    static final String ATTRIBUTION = "© OpenStreetMap 贡献者 · © OpenMapTiles";
    private static final int MAX_PLANE = 2 * 1024 * 1024;
    private static final int MAX_FEATURES = 20_000;

    private OsmPaint() {}

    public static byte[] render(RoadTile cell, List<OsmVectorTile> sources, boolean night) throws IOException {
        Plane roads = new Plane(cell, night), labels = new Plane(cell, night);
        OsmStyle style = new OsmStyle(roads, labels, cell.zoom());
        int remaining = MAX_FEATURES;
        for (OsmVectorTile source : sources) {
            for (Feature feature : source.clip(cell)) {
                if (--remaining < 0) throw new IOException("Too many vector features");
                style.draw(feature);
                if (roads.size() > MAX_PLANE || labels.size() > MAX_PLANE) throw new IOException("Oversized Paint");
            }
        }
        style.finish();
        return new PaintTile.Planes(roads.finish(), labels.finish()).pack(cell);
    }

    private record Style(int type, int argb, int size) {}

    static final class Plane {
        final boolean night;
        private final Wire vector;
        private final Map<Style, Integer> styles = new HashMap<>();
        private final Wire pointOps = new Wire(), lineOps = new Wire(), areaOps = new Wire(), labelOps = new Wire();

        Plane(RoadTile cell, boolean night) {
            vector = PaintTile.header(cell);
            this.night = night;
        }

        int color(int day, int dark) {
            return 0xff000000 | (night ? dark : day);
        }

        int size() {
            return vector.size() + pointOps.size() + lineOps.size() + areaOps.size() + labelOps.size();
        }

        // Use the per-tile style table, never installation-specific Google style IDs.
        // Shape sizes are in eighths of a dp, while text sizes are in dp.
        private int style(int type, int argb, int size) {
            Style key = new Style(type, argb, size);
            Integer found = styles.get(key);
            if (found != null) return found;
            Wire entry = new Wire(), zoom = new Wire(), paint = new Wire();
            int halo = color(0xffffff, 0x1d2330);
            switch (type) {
                case 2 -> paint.fixed32(2, argb);
                case 4 -> {
                    Wire stroke = new Wire();
                    stroke.fixed32(1, argb);
                    stroke.integer(2, size);
                    paint.message(1, stroke);
                }
                case 9 -> {
                    paint.fixed32(1, argb);
                    paint.integer(2, size);
                    paint.fixed32(3, halo);
                    paint.integer(4, 8);
                }
                case 3 -> {
                    Wire font = new Wire();
                    font.integer(1, size);
                    font.integer(6, 16);
                    paint.fixed32(1, argb);
                    paint.fixed32(2, halo);
                    paint.message(4, font);
                }
                default -> throw new IllegalArgumentException();
            }
            zoom.integer(1, 0);
            zoom.message(type, paint);
            entry.fixed64(1, 0x4f53000000000000L | (long) type << 44 | (long) size << 32 | Integer.toUnsignedLong(argb));
            entry.message(2, zoom);
            vector.message(3, entry);
            int index = styles.size();
            styles.put(key, index);
            return index;
        }

        void area(List<int[]> paths, int color, int layer) {
            Wire op = new Wire();
            if (paths == null) {
                op.integer(7, 1); // full background, including cells with little OSM coverage
            } else {
                Wire polygon = new Wire();
                Vertices vertices = new Vertices();
                int[] exterior = paths.get(0);
                vertices.add(exterior);
                // GeoXP treats separate loops as independent fills. Join each counter-wound
                // hole with a retraced edge, preserving the winding on both sides of it.
                for (int i = 1; i < paths.size(); i++) {
                    int[] hole = paths.get(i);
                    vertices.add(exterior[0], exterior[1]);
                    vertices.add(hole);
                    vertices.add(hole[0], hole[1]);
                    vertices.add(exterior[0], exterior[1]);
                }
                polygon.message(1, vertices.bytes);
                polygon.integer(7, 0); // tessellate the outline, including non-convex rings
                op.message(1, polygon);
            }
            op.integer(3, style(2, color, 0));
            op.fixed32(5, 0x82000000 + (layer << 16));
            areaOps.message(1, op);
        }

        void line(List<int[]> paths, int color, int width, int layer) {
            Wire op = new Wire(), breaks = new Wire();
            Vertices vertices = new Vertices();
            int count = 0;
            for (int[] path : paths) {
                if (count != 0) breaks.varint(count);
                vertices.add(path);
                count += path.length / 2;
            }
            op.message(1, vertices.bytes);
            if (breaks.size() > 0) op.message(2, breaks);
            op.integer(3, style(4, color, width));
            op.fixed32(5, 0x8c000000 + (layer << 12));
            op.integer(7, count);
            lineOps.message(1, op);
        }

        void point(int[] xy, int color) {
            Wire op = new Wire();
            op.message(1, location(xy));
            op.integer(4, style(9, color, 24));
            op.fixed32(7, 0x8d000000);
            pointOps.message(1, op);
        }

        private Wire location(int[] xy) {
            Vertices anchor = new Vertices();
            anchor.add(xy);
            Wire location = new Wire();
            location.message(1, anchor.bytes);
            return location;
        }

        private Wire text(String value, int style) {
            Wire run = new Wire(), group = new Wire();
            run.text(1, value);
            run.integer(2, style);
            group.message(1, run);
            return group;
        }

        void label(int[] xy, String name, int color, int size, int priority, boolean marker) {
            Wire op = new Wire(), anchor = new Wire();
            int font = style(3, color, size);
            if (xy.length > 2) {
                Vertices baseline = new Vertices();
                baseline.add(xy);
                anchor.message(1, baseline.bytes);
                op.message(4, anchor);
            } else {
                anchor.message(1, location(xy));
                if (marker) anchor.integer(2, 4);
                op.message(3, anchor);
            }
            if (marker) {
                // The 26.49 GeoXP surface can omit standalone PointOps. A small
                // anchored glyph remains visible and participates in label collision.
                int symbol = style(3, color, 9);
                op.message(1, text("●", symbol));
                Wire title = text(name, font);
                title.integer(4, 2);
                op.message(2, title);
                op.integer(8, symbol);
            } else {
                op.message(1, text(name, font));
                op.integer(8, font);
            }
            op.fixed32(10, 0x8c61ecc0);
            op.integer(11, priority);
            labelOps.message(1, op);
        }

        byte[] finish() throws IOException {
            if (size() > MAX_PLANE) throw new IOException("Oversized Paint");
            if (pointOps.size() > 0) vector.message(6, pointOps);
            if (lineOps.size() > 0) vector.message(7, lineOps);
            if (areaOps.size() > 0) vector.message(8, areaOps);
            if (labelOps.size() > 0) vector.message(10, labelOps);
            Wire credits = new Wire(), item = new Wire();
            item.text(1, ATTRIBUTION);
            credits.message(1, item);
            vector.message(13, credits);
            return PaintTile.wrap(vector);
        }
    }

    private static final class Vertices {
        final Wire bytes = new Wire();
        int x, y;

        void add(int[] path) {
            for (int i = 0; i < path.length; i += 2) add(path[i], path[i + 1]);
        }

        void add(int nx, int ny) {
            int dx = nx - x, dy = ny - y;
            bytes.varint((dx << 1) ^ (dx >> 31));
            bytes.varint((dy << 1) ^ (dy >> 31));
            x = nx;
            y = ny;
        }
    }
}
