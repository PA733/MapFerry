package com.ypemc.mapferry.hook;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.ypemc.mapferry.core.OsmVectorTile.Feature;
import com.ypemc.mapferry.core.OsmVectorTile.Tags;

/** OpenMapTiles classes to a local road-map style. No external fonts, sprites or style tables. */
final class OsmStyle {
    private record Fill(List<int[]> paths, int color, int level) {}
    private record Stroke(List<int[]> paths, int color, int width, int level) {}
    private record Name(int[] position, String value, int color, int size, int priority, boolean marker) {}
    private record Baseline(int[] path, double length, int color, int size, int priority) {}
    private final List<Fill> fills = new ArrayList<>();
    private final List<Stroke> strokes = new ArrayList<>();
    private final List<Name> names = new ArrayList<>();
    private final Map<String, Baseline> baselines = new LinkedHashMap<>();
    private final OsmPaint.Plane base, labels;
    private final int zoom;
    private final boolean providerLabels;
    private final int water, green, road, border, text;

    OsmStyle(OsmPaint.Plane base, OsmPaint.Plane labels, int zoom, boolean providerLabels) {
        this.providerLabels = providerLabels;
        this.base = base;
        this.labels = labels;
        this.zoom = zoom;
        water = base.color(0xa4d7f5, 0x163453);
        green = base.color(0xc7e9cb, 0x254438);
        road = base.color(0xffffff, 0x536074);
        border = base.color(0xd4d9e0, 0x212937);
        text = base.color(0x4b5664, 0xe3e8ee);
        base.area(null, base.color(0xf1f3f5, 0x252d38), 0);
    }

    void draw(Feature feature) {
        switch (feature.kind()) {
            case POLYGON -> area(feature.paths(), feature.tags());
            case LINE -> line(feature.paths(), feature.tags());
            case POINT -> {
                for (int[] xy : feature.paths()) point(xy, feature.tags());
            }
        }
    }

    private void area(List<int[]> paths, Tags t) {
        int level = 2;
        int color;
        switch (t.layer()) {
            case "landcover", "landuse" -> {
                switch (t.category()) {
                    case "wood", "forest" -> color = base.color(0xb7dfbf, 0x1f4037);
                    case "grass", "meadow", "park", "garden", "recreation_ground", "cemetery",
                         "pitch", "stadium", "golf_course", "farmland", "wetland" -> color = green;
                    case "sand", "beach" -> color = base.color(0xffedc6, 0x4a4234);
                    case "education", "school", "university", "college", "library" ->
                            color = base.color(0xeee7d8, 0x383538);
                    case "hospital" -> color = base.color(0xf8e2e6, 0x42313a);
                    case "commercial", "retail" -> color = base.color(0xf8f1e5, 0x35323b);
                    case "industrial", "railway" -> color = base.color(0xe4e7ed, 0x2c3240);
                    case "residential", "suburb", "neighbourhood" -> {
                        if (zoom > 13) return;
                        color = base.color(0xe5eaef, 0x333d4d);
                    }
                    default -> { return; }
                }
                level = t.layer().equals("landcover") ? 4 : 2;
            }
            case "park" -> { level = 3; color = green; }
            case "water" -> { level = 6; color = water; }
            case "transportation", "aeroway" -> { level = 7; color = base.color(0xe2e5e9, 0x384454); }
            case "building" -> {
                if (zoom < 15) return;
                level = 9;
                color = base.color(0xe0e3e8, 0x333d4b);
            }
            default -> { return; }
        }
        fills.add(new Fill(paths, color, level));
    }

    private static int roadClass(String category) {
        return switch (category) {
            case "motorway", "trunk" -> 5;
            case "primary" -> 4;
            case "secondary", "tertiary" -> 3;
            case "minor", "residential", "unclassified", "living_street" -> 2;
            case "service", "track" -> 1;
            default -> 0;
        };
    }

    private void line(List<int[]> paths, Tags t) {
        int rank = roadClass(t.category());
        int scale = Math.min(6, Math.max(0, zoom - 13));
        switch (t.layer()) {
            case "waterway" -> {
                boolean river = "river".equals(t.category());
                if (zoom < 9 && !river) return;
                int width = (river ? 18 : 8) + scale * 3;
                strokes.add(new Stroke(paths, water, zoom < 9 ? 9 : width, 2));
                if (zoom >= 16) along(paths, t.name(), base.color(0x206b97, 0x8ac8ee), 11, 6100);
            }
            case "water_name" -> along(paths, t.name(), base.color(0x206b97, 0x8ac8ee), 12, 7500);
            case "transportation_name" -> {
                if (zoom >= 9 && (rank == 5 || zoom + rank >= 17)) {
                    along(paths, t.name(), text, zoom >= 12 && rank > 2 ? 12 : 11, 7000 + rank * 320);
                }
            }
            case "transportation", "aeroway" -> {
                if ("rail".equals(t.category()) || "transit".equals(t.category())) {
                    if (zoom >= 14 && !"tunnel".equals(t.structure())) {
                        strokes.add(new Stroke(paths, base.color(0xadb8c9, 0x626f83), 10 + scale * 2, 8));
                        strokes.add(new Stroke(paths, border, 4 + scale, 9));
                    }
                    return;
                }
                if ("ferry".equals(t.category()) || t.category().endsWith("_construction")) return;
                if (zoom < 12) {
                    if (rank < 3 || zoom <= 9 && rank < 4 || zoom == 7 && rank < 5) return;
                } else if (zoom + rank < 15 && !"bridge".equals(t.structure())) return;
                int layer = switch (t.structure()) {
                    case "tunnel" -> 4;
                    case "bridge" -> 40;
                    default -> 20;
                };
                int width = switch (rank) {
                    case 5 -> 33 + scale * 12;
                    case 4 -> 29 + scale * 11;
                    case 3 -> 23 + scale * 10;
                    case 2 -> 17 + scale * 9;
                    case 1 -> 10 + scale * 6;
                    default -> 7 + scale * 2;
                };
                if (zoom == 7) width = 7;
                else if (zoom == 8) width = rank == 5 ? 11 : 6;
                else if (zoom < 12) width = 7 + (rank - 3) * 5 + (zoom - 9) * 3;
                int color = switch (rank) {
                    case 5 -> base.color(0xffd17d, 0xab8154);
                    case 4 -> base.color(0xffecc1, 0x8c785b);
                    case 0 -> base.color(0xc5ccd4, 0x596578);
                    default -> road;
                };
                if (layer == 4) color = base.color(0xe5e8ed, 0x353e4d);
                if (rank > 0) strokes.add(new Stroke(paths, border, width + (zoom < 12 ? 5 : 10), layer));
                strokes.add(new Stroke(paths, color, width, layer + rank + 1));
            }
        }
    }

    private void along(List<int[]> paths, String name, int color, int size, int priority) {
        if (name.isEmpty()) return;
        for (int[] path : paths) {
            double length = 0;
            for (int i = 2; i < path.length; i += 2) {
                length += Math.hypot(path[i] - path[i - 2], path[i + 1] - path[i - 1]);
            }
            // Data for divided roads and bridges often contains several parallel
            // baselines. Prefer the longest readable one per name in this cell.
            Baseline current = baselines.get(name);
            if (length >= Math.max(1120, 145 * name.length()) && (current == null || current.length < length)) {
                baselines.put(name, new Baseline(path, length, color, size, priority));
            }
        }
    }

    private void point(int[] xy, Tags t) {
        String name = t.name();
        int color = text, priority = 7500, size = 12;
        boolean marker = false;
        switch (t.layer()) {
            case "poi" -> {
                int rank = Math.max(t.rank(), 1);
                if (zoom < 14 || zoom < 17 && rank > (zoom == 14 ? 3 : zoom == 15 ? 8 : 18)) return;
                if (providerLabels && zoom < 16 && (rank > 1 || t.category().equals("bus"))) return;
                marker = true;
                color = switch (t.category()) {
                    case "bus", "railway", "ferry_terminal" -> base.color(0x186ac2, 0x8cbcff);
                    case "restaurant", "cafe", "fast_food", "bakery", "bar", "ice_cream" ->
                            base.color(0xa7570b, 0xffbf7a);
                    case "park", "garden", "pitch" -> base.color(0x1e7446, 0x80d6ac);
                    case "hospital", "pharmacy", "clinic" -> base.color(0xb3445b, 0xff91a7);
                    case "museum", "attraction", "monument", "theatre", "lodging" ->
                            base.color(0x7754a9, 0xcdb0ff);
                    default -> base.color(0x536b7c, 0xc3cfdf);
                };
                priority = 10000 - Math.min(160, rank) * 25;
            }
            case "place" -> {
                if (zoom < 9 && !t.category().equals("city") && !t.category().equals("state")
                        && !(zoom == 8 && (name.endsWith("县") || name.endsWith("市")))) return;
                // At city scale the source also contains whole grids of villages, towns and
                // neighbourhoods. Keep administrative labels ahead of nearby landmarks.
                if (providerLabels && zoom <= 15) {
                    boolean admin = name.endsWith("区") || name.endsWith("县") || name.endsWith("市");
                    boolean city = "city".equals(t.category());
                    if (!admin && !city && zoom <= 13) return;
                    if (!admin && !city && (t.rank() > 22 || name.endsWith("街道"))) return;
                    if (zoom >= 13 && city && name.endsWith("市")) return;
                    if (zoom == 9 && t.rank() > 14) return;
                }
                size = switch (t.category()) {
                    case "city" -> 16;
                    case "town" -> 13;
                    case "suburb", "district" -> 14;
                    default -> 12;
                };
                if (zoom > 15 && size >= 16) return;
                priority = 11000 + 80 * size;
            }
            case "water_name" -> color = base.color(0x206b97, 0x8ac8ee);
            case "park", "mountain_peak" -> {
                if (zoom < 9) return;
                if (providerLabels && zoom < 14 && t.layer().equals("mountain_peak") && t.rank() > 1) return;
                color = base.color(0x1e7446, 0x80d6ac);
            }
            case "housenumber" -> {
                if (zoom < 18) return;
                size = 10;
                priority = 3500;
            }
            case "aerodrome_label" -> {
                if (zoom < 9) return;
                priority = 11000;
            }
            default -> { return; }
        }
        if (!name.isEmpty() || marker && zoom >= 17) names.add(new Name(xy, name, color, size, priority, marker));
    }

    void finish(boolean separatePois) {
        fills.sort(Comparator.comparingInt(Fill::level));
        for (Fill fill : fills) base.area(fill.paths, fill.color, fill.level);
        strokes.sort(Comparator.comparingInt(Stroke::level));
        for (Stroke line : strokes) base.line(line.paths, line.color, line.width, line.level);
        baselines.forEach((name, line) -> base.label(line.path, name, line.color, line.size, line.priority, false));
        names.sort(Comparator.comparingInt(Name::priority).reversed());
        for (int i = 0; i < Math.min(180, names.size()); i++) {
            Name name = names.get(i);
            // A successful replacement can then drop both the original glyph and PointOps together.
            if (name.marker) (separatePois ? labels : base).point(name.position, name.color);
            if (!name.value.isEmpty()) {
                // Overview requests can omit the additive plane entirely. Keep
                // towns, districts and water names on the base with the roads.
                OsmPaint.Plane plane = name.marker ? labels : base;
                plane.label(name.position, name.value, name.color, name.size, name.priority, name.marker);
            }
        }
    }
}
