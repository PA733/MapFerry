package com.ypemc.mapferry.hook;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.ypemc.mapferry.hook.NativePlaceResponse.Wire;
import com.ypemc.mapferry.core.OsmVectorTile;
import com.ypemc.mapferry.core.OsmVectorTile.Feature;
import com.ypemc.mapferry.core.RoadTile;

/** Builds the two Paint network responses in the module. No Maps classes, views or renderer calls. */
public final class OsmPaint {
    static final String ATTRIBUTION = "© OpenStreetMap 贡献者 · © OpenMapTiles";
    private static final int MAX_PLANE = 2 * 1024 * 1024;
    private static final int MAX_FEATURES = 20_000;

    private OsmPaint() {}

    public static byte[] render(RoadTile cell, List<OsmVectorTile> sources, boolean night) throws IOException {
        return render(cell, sources, night, false);
    }

    public static byte[] render(RoadTile cell, List<OsmVectorTile> sources, boolean night, boolean separatePois)
            throws IOException {
        return render(cell, sources, night, separatePois, Collections.emptyList());
    }

    public static byte[] render(RoadTile cell, List<OsmVectorTile> sources, boolean night, boolean separatePois,
                                List<Marker> landmarks) throws IOException {
        Plane roads = new Plane(cell, night), labels = new Plane(cell, night);
        OsmStyle style = new OsmStyle(roads, labels, cell.zoom(), separatePois);
        int remaining = MAX_FEATURES;
        for (OsmVectorTile source : sources) {
            for (Feature feature : source.clip(cell)) {
                if (--remaining < 0) throw new IOException("Too many vector features");
                style.draw(feature);
                if (roads.size() > MAX_PLANE || labels.size() > MAX_PLANE) throw new IOException("Oversized Paint");
            }
        }
        style.finish(separatePois);
        if (cell.overview() && !landmarks.isEmpty()) drawMarkers(roads, cell.zoom(), landmarks);
        return new PaintTile.Planes(roads.finish(), labels.finish()).pack(cell);
    }

    /** Only tile-local geometry, label text and the module-issued handle enter Paint. */
    public record Marker(int x, int y, String name, String category, long high, long low) {}

    public static byte[] markers(RoadTile cell, List<Marker> places, boolean night, String credit) throws IOException {
        if (places.isEmpty() || places.size() > 25 || !cell.supportsMarkers()) return null;
        Plane labels = new Plane(cell, night);
        if (!drawMarkers(labels, cell.zoom(), places)) return null;
        return labels.vector(credit).toByteArray();
    }

    private static boolean drawMarkers(Plane labels, int zoom, List<Marker> places) throws IOException {
        int limit = zoom <= 9 ? 4 : zoom <= 11 ? 6 : zoom <= 13 ? 10 : zoom <= 15 ? 14 : 25;
        List<Marker> shown = new ArrayList<>(limit);
        for (Marker place : places) {
            if (place.x < 0 || place.y < 0 || place.x >= 4096 || place.y >= 4096 || place.name.isEmpty()
                    || place.name.length() > 120 || place.high == 0 || place.low == 0) throw new IOException("Invalid marker");
            if (zoom <= 15 && !visibleAtScale(place, zoom, shown)) continue;
            Kind kind = Kind.of(place.category);
            int priority = (zoom <= 15 ? 11400 : 10900) - shown.size();
            labels.label(new int[]{place.x, place.y}, place.name, labels.color(kind.day, kind.dark),
                    zoom <= 13 ? 14 : 13, priority, true, place);
            shown.add(place);
            if (shown.size() == limit) break;
        }
        return !shown.isEmpty();
    }

    private static boolean visibleAtScale(Marker place, int zoom, List<Marker> shown) {
        String type = place.category;
        if (type.contains("入口") || type.contains("出口") || type.contains("售票")
                || type.contains("站台") || type.contains("候车") || type.contains("停车")
                || type.contains("货运") || type.contains("内部设施")) return false;
        if (zoom <= 14 && (place.name.length() > 16 || place.name.contains("候机楼")
                || place.name.contains("航站楼") || place.name.contains("社区卫生")
                || place.name.contains("门诊") || place.name.contains("住院部") || place.name.contains("地铁站-")
                || place.name.contains("停车场") || place.name.endsWith("售票处"))) return false;
        int spacing = zoom <= 11 ? 600 : zoom <= 13 ? 230 : 170;
        for (Marker previous : shown) {
            if (previous.name.equals(place.name) || Math.hypot(previous.x - place.x, previous.y - place.y) < spacing)
                return false;
        }
        return true;
    }

    /** Local, font-based symbols participate in the same collision and click target as the title. */
    private enum Kind {
        TRANSPORT("◆", 0x1554b0, 0x82bdff), HEALTH("✚", 0xaf2e49, 0xff94ac),
        PARK("▲", 0x12603f, 0x72de98), SIGHT("★", 0x884624, 0xf2b387),
        SCHOOL("◆", 0x006787, 0x78ddf1), SHOP("■", 0x8033aa, 0xdab0ff),
        FOOD("●", 0x9c4b00, 0xffb76b), OTHER("●", 0x3b617d, 0xabcbea);

        final String symbol;
        final int day, dark;
        Kind(String symbol, int day, int dark) { this.symbol = symbol; this.day = day; this.dark = dark; }

        static Kind of(String type) {
            if (type.contains("站") || type.contains("机场") || type.contains("码头")) return TRANSPORT;
            if (type.contains("医院") || type.contains("药房") || type.contains("医疗")) return HEALTH;
            if (type.contains("公园") || type.contains("植物园") || type.contains("动物园")) return PARK;
            if (type.contains("景点") || type.contains("景区") || type.contains("名胜")
                    || type.contains("遗产") || type.contains("博物馆") || type.contains("古迹")) return SIGHT;
            if (type.contains("学校") || type.contains("院校") || type.contains("大学")) return SCHOOL;
            if (type.contains("购物") || type.contains("商场") || type.contains("酒店") || type.contains("宾馆")) return SHOP;
            if (type.contains("餐") || type.contains("咖啡") || type.contains("美食")) return FOOD;
            return OTHER;
        }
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
            label(xy, name, color, size, priority, marker, null);
        }

        private void label(int[] xy, String name, int color, int size, int priority, boolean marker, Marker place) {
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
                int symbol = style(3, color, place == null ? 9 : 12);
                op.message(1, text(place == null ? "●" : Kind.of(place.category).symbol, symbol));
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
            if (place != null) {
                Wire feature = new Wire();
                feature.fixed64(3, place.high);
                feature.fixed64(4, place.low);
                feature.integer(7, 1);
                op.message(53863091, feature);
            }
            labelOps.message(1, op);
        }

        byte[] finish() throws IOException {
            return PaintTile.wrap(vector(ATTRIBUTION));
        }

        private Wire vector(String credit) throws IOException {
            if (size() > MAX_PLANE) throw new IOException("Oversized Paint");
            if (pointOps.size() > 0) vector.message(6, pointOps);
            if (lineOps.size() > 0) vector.message(7, lineOps);
            if (areaOps.size() > 0) vector.message(8, areaOps);
            if (labelOps.size() > 0) vector.message(10, labelOps);
            Wire credits = new Wire(), item = new Wire();
            item.text(1, credit);
            credits.message(1, item);
            vector.message(13, credits);
            return vector;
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
