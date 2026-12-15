package com.ypemc.mapferry.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.ypemc.mapferry.core.OsmVectorTile.Feature;
import com.ypemc.mapferry.core.OsmVectorTile.Kind;

final class OsmTileTest {
    private static final RoadTile CELL = VectorFixture.CELL;

    static void run() throws Exception {
        String root = "https://tiles.openfreemap.org/planet";
        check(OpenFreeMap.prefix(metadata(root + "/test-2")).equals(root + "/test-2"));
        for (String unknown : new String[]{"https://unrelated.example", "http://tiles.openfreemap.org/planet",
                root + "/../outside", root + "/v?x", root + "/v/extra", root + "/%2f"}) {
            try {
                OpenFreeMap.prefix(metadata(unknown));
                throw new AssertionError("Untrusted tile URL");
            } catch (IOException expected) { }
        }

        List<RoadTile> covered = OsmVectorTile.covering(CELL);
        check(covered.size() == 4 && covered.contains(CELL));
        check(covered.contains(new RoadTile(14, CELL.x() - 1, CELL.y() + 1)));
        check(OsmVectorTile.covering(new RoadTile(14, 13387, 7151)).isEmpty());
        // Pearl River channels. An enclosing circle can cross the coast even
        // when the entire rectangular tile has a verified mainland footprint.
        RoadTile east = new RoadTile(12, 3338, 1777);
        check(!east.insideMainland() && OsmVectorTile.coversDisplay(east));
        check(OsmVectorTile.allowed(east));
        check(!OsmVectorTile.coversDisplay(new RoadTile(12, 3339, 1778)));
        check(!OsmVectorTile.allowed(new RoadTile(12, 3338, 1778)));
        check(OsmVectorTile.covering(new RoadTile(12, 3346, 1787)).isEmpty());
        check(OsmVectorTile.covering(east).size() == 4);
        List<RoadTile> refined = OsmVectorTile.covering(new RoadTile(12, 3338, 1779));
        check(refined.size() == 5 && refined.stream().allMatch(OsmVectorTile::allowed));
        check(refined.contains(new RoadTile(13, 6676, 3557)) && refined.contains(new RoadTile(13, 6677, 3557)));
        check(refined.stream().noneMatch(tile -> refined.contains(tile.parent())));
        check(OsmVectorTile.covering(new RoadTile(12, 3338, 1778)).isEmpty());
        check(!OsmVectorTile.covering(new RoadTile(10, 843, 388)).isEmpty());
        lowZoom();

        OsmVectorTile data = OsmVectorTile.decode(CELL, VectorFixture.data());
        List<Feature> features = data.clip(CELL);
        check(features.size() == 5);
        Feature poi = find(features, "poi");
        check(poi.tags().name().equals("测试馆") && poi.tags().rank() == 1);
        check(poi.kind() == Kind.POINT && poi.paths().size() == 1);
        int[] xy = poi.paths().get(0);
        Coordinates raw = CELL.point(800. / 4096, 1800. / 4096);
        Coordinates wgs = Coordinates.wgs84(raw.latitude, raw.longitude);
        check(CELL.point(xy[0] / 4096., xy[1] / 4096.).distanceMetersTo(wgs.toGcj02()) < .5);
        check(xy[0] != 800 && xy[1] != 1800);
        for (int z = 15; z <= 22; z++) {
            int scale = 1 << (z - 14);
            int x = CELL.x() * scale + xy[0] * scale / 4096;
            int y = CELL.y() * scale + xy[1] * scale / 4096;
            RoadTile child = new RoadTile(z, x, y);
            check(OsmVectorTile.covering(child).contains(CELL));
            int[] pos = find(data.clip(child), "poi").paths().get(0);
            check(child.point(pos[0] / 4096., pos[1] / 4096.).distanceMetersTo(wgs.toGcj02()) < .5 / scale);
        }
        Feature lake = find(features, "water");
        check(lake.kind() == Kind.POLYGON && lake.paths().size() == 2);
        check(OsmPaths.area(lake.paths().get(0)) > 0 && OsmPaths.area(lake.paths().get(1)) < 0);
        check(find(features, "transportation").paths().size() == 2);
        int[] left = find(features, "transportation_name").paths().get(0);
        int[] right = find(data.clip(new RoadTile(14, CELL.x() + 1, CELL.y())), "transportation_name").paths().get(0);
        check(left[left.length - 2] == 4192 && right[0] == -96);
        check(Math.abs(left[left.length - 1] - right[1]) <= 2);
        List<double[]> lines = new ArrayList<>();
        OsmPaths.lines(new double[]{-1, 5, 15, 5, 15, 8, -1, 8}, 0, 10, lines);
        check(lines.size() == 2 && Arrays.equals(lines.get(1), new double[]{10, 8, 0, 8}));
        lines.clear();
        OsmPaths.lines(new double[]{3, 1, 10, 1, 12, 1, 12, 9, 10, 9, 4, 9}, 0, 10, lines);
        check(lines.size() == 2 && Arrays.equals(lines.get(0), new double[]{3, 1, 10, 1})
                && Arrays.equals(lines.get(1), new double[]{10, 9, 4, 9}));
        reject(new byte[]{26, -1, -1});
        reject(Arrays.copyOf(VectorFixture.data(), VectorFixture.data().length - 1));
        reject(new byte[OsmVectorTile.MAX_BYTES + 1]);
        reject(VectorFixture.malformed(1, 9, 1));
        reject(VectorFixture.malformed(2, 9, 1, 1, 15));
        reject(VectorFixture.malformed(2, 9, 0, 0, 0x7ffffffa));
        reject(VectorFixture.malformed(3, 9, 1, 1, 18, 4, 0, 0, 4));
        System.out.println("OsmTileTest passed (MVT, clipping, projection, coverage and malformed tiles)");
    }

    private static void lowZoom() {
        // Two 3 x 5 views around an inland bridge, including cells that used
        // to reach an irrelevant, unverified neighbour at z7.
        for (RoadTile center : List.of(new RoadTile(7, 100, 50), new RoadTile(8, 201, 100))) {
            RoadViewport viewport = RoadViewport.at(36.066, 103.819, center.zoom());
            check(viewport != null && viewport.includes(center) && viewport.markers() == null);
            for (int dx = -1; dx <= 1; dx++) for (int dy = -2; dy <= 2; dy++) {
                RoadTile target = new RoadTile(center.zoom(), center.x() + dx, center.y() + dy);
                var cells = OsmVectorTile.covering(target);
                check(!cells.isEmpty() && cells.size() <= 9 && cells.stream().allMatch(OsmVectorTile::allowed));
                check(!target.supportsMarkers() && !target.overview());
                for (int i = 0; i <= 64; i++) {
                    double t = i / 64.;
                    for (var point : List.of(target.point(0, t), target.point(t, 1),
                            target.point(1, t), target.point(t, 0))) {
                        Coordinates wgs = point.toWgs84();
                        check(cells.stream().anyMatch(cell -> covers(cell, wgs)));
                    }
                }
            }
        }
        RoadViewport street = RoadViewport.at(39.9087, 116.3974, 22);
        check(street.markers().equals(MarkerWindow.at(39.9087, 116.3974, 18)));
        for (int level = 18; level <= 22; level++) {
            int shift = 24 - level;
            check(street.includes(new RoadTile(level, street.x() >> shift, street.y() >> shift)));
        }
        check(!street.includes(CELL) && RoadViewport.at(39.9087, 116.3974, 6) == null);
        // The shift and seam allowance can still straddle both sides of both axes.
        for (var target : List.of(new RoadTile(7, 95, 45), new RoadTile(8, 184, 100), new RoadTile(9, 362, 195))) {
            var cells = OsmVectorTile.covering(target);
            check(cells.size() == 9 && cells.stream().allMatch(OsmVectorTile::allowed));
        }
        // These public z9 views previously contained 12 and 15 holes respectively.
        nineSourceView(40.14, 94.66, 12);
        nineSourceView(36.40, 94.90, 15);
        check(OsmVectorTile.covering(new RoadTile(6, 50, 25)).isEmpty());
        for (int z = 7; z <= 10; z++) {
            // Hong Kong, Taiwan, Japan and the open sea must not be sent to OSM.
            for (var cell : List.of(new RoadTile(14, 13387, 7151), new RoadTile(14, 13721, 7014),
                    new RoadTile(14, 14551, 6452), new RoadTile(14, 13953, 6901))) {
                var area = new RoadTile(z, cell.x() >> (14 - z), cell.y() >> (14 - z));
                check(!OsmVectorTile.allowed(area) && OsmVectorTile.covering(area).isEmpty());
            }
        }
    }

    private static void nineSourceView(double latitude, double longitude, int expected) {
        var view = RoadViewport.at(latitude, longitude, 9);
        int nine = 0;
        for (int dx = -1; dx <= 1; dx++) for (int dy = -2; dy <= 2; dy++) {
            var target = new RoadTile(9, view.x() / 4 + dx, view.y() / 4 + dy);
            var cells = OsmVectorTile.covering(target);
            check(!cells.isEmpty() && cells.stream().allMatch(OsmVectorTile::allowed));
            if (cells.size() == 9) nine++;
        }
        check(nine == expected);
    }

    private static boolean covers(RoadTile source, Coordinates point) {
        Coordinates nw = source.point(0, 0, Coordinates.Crs.WGS84);
        Coordinates se = source.point(1, 1, Coordinates.Crs.WGS84);
        return nw.latitude >= point.latitude && point.latitude >= se.latitude
                && nw.longitude <= point.longitude && point.longitude <= se.longitude;
    }

    private static String metadata(String prefix) {
        return "{\"tiles\":[\"" + prefix + "/{z}/{x}/{y}.pbf\"],\"maxzoom\":14}";
    }

    private static Feature find(List<Feature> list, String layer) {
        return list.stream().filter(f -> f.tags().layer().equals(layer)).findFirst().orElseThrow();
    }

    private static void reject(byte[] bytes) throws Exception {
        try { OsmVectorTile.decode(CELL, bytes); }
        catch (IOException expected) { return; }
        throw new AssertionError("Accepted broken vector data");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("OSM vector projection");
    }
}
