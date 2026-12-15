package com.ypemc.mapferry.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One decoded, reusable OpenMapTiles cell. Source XYZ is WGS84 Web Mercator.
 * The reviewed mainland road grid, including its pins and routes, is GCJ-02.
 */
public final class OsmVectorTile {
    public static final int EXTENT = 4096;
    public static final int MIN_ZOOM = 7;
    public static final int MAX_ZOOM = 14;
    public static final int MAX_BYTES = 3 * 1024 * 1024;
    private static final int MAX_VERTICES = 320_000;
    private static final int LINE_GUTTER = 96;
    // On regional views the inverse shift and margin can straddle both
    // sides of both axes. All nine cells still need independent clearance.
    private static final int MAX_SOURCES = 9;

    public enum Kind { POINT, LINE, POLYGON }
    public record Tags(String layer, String category, String subclass, String structure, String name, int rank) {}
    /** Paths alternate X and Y from the northwest. For areas the first ring encloses the others. */
    public record Feature(Kind kind, Tags tags, List<int[]> paths) {}

    private final RoadTile source;
    private final List<Shape> shapes = new ArrayList<>();
    private int vertices;
    private int bytes = 512;

    private OsmVectorTile(RoadTile source) { this.source = source; }

    public static OsmVectorTile decode(RoadTile source, byte[] data) throws IOException {
        if (data == null || data.length == 0 || data.length > MAX_BYTES || !allowed(source)) {
            throw new IOException("Invalid vector tile");
        }
        OsmVectorTile tile = new OsmVectorTile(source);
        MvtReader.decode(data, tile);
        return tile;
    }

    public static boolean allowed(RoadTile source) {
        return source.zoom() >= MIN_ZOOM && source.zoom() <= MAX_ZOOM
                && new Coverage(Coordinates.Crs.WGS84).contains(source);
    }

    public static boolean coversDisplay(RoadTile target) {
        return target.zoom() >= MIN_ZOOM && new Coverage(Coordinates.Crs.GCJ02).contains(target);
    }

    // An enclosing circle can include a channel or a coast beyond a corner of
    // the rectangle. Prove the same condition on ALL four quadrants instead.
    // This step is entirely local. An unproven quadrant or exhausted budget
    // rejects the whole cell. No device-location or static-map rules change.
    private static final class Coverage {
        private final Coordinates.Crs grid;
        private int remaining = 85;

        Coverage(Coordinates.Crs grid) { this.grid = grid; }

        boolean contains(RoadTile tile) {
            if (--remaining < 0) return false;
            if (tile.insideMainland(grid)) return true;
            if (tile.zoom() >= 17 || !tile.mayBeMainland()) return false;
            Coordinates center = tile.point(.5, .5, grid).toWgs84();
            if (!MainlandRegion.containsLocation(center.latitude, center.longitude, 1)) return false;
            for (int i = 0; i < 4; i++) {
                if (!contains(child(tile, i))) return false;
            }
            return true;
        }
    }

    private static RoadTile child(RoadTile cell, int index) {
        return new RoadTile(cell.zoom() + 1, cell.x() * 2 + index / 2, cell.y() * 2 + index % 2);
    }

    public int estimatedBytes() { return bytes; }

    /** All source cells intersecting this display cell, or none if any footprint is uncertain. */
    public static List<RoadTile> covering(RoadTile target) {
        if (!coversDisplay(target)) return Collections.emptyList();
        int zoom = Math.min(MAX_ZOOM, target.zoom());
        int scale = 1 << zoom;
        double west = scale, east = 0, north = scale, south = 0;
        // Below z9 keep the same geographic sampling interval and safety margin
        // as z9. A fixed fraction of a z7 cell would reach hundreds of metres
        // across both seams and require unrelated neighbours on the coast.
        int regionalScale = 1 << Math.max(0, 9 - zoom);
        int steps = 4 * regionalScale;
        for (int i = 0; i <= steps; i++) {
            for (int j = 0; j <= steps; j++) {
                if (i != 0 && i != steps && j != 0 && j != steps) continue;
                Coordinates wgs = target.point((double) i / steps, (double) j / steps).toWgs84();
                double x = mapX(wgs) * scale, y = mapY(wgs) * scale;
                west = Math.min(west, x);
                east = Math.max(east, x);
                north = Math.min(north, y);
                south = Math.max(south, y);
            }
        }
        double margin = .002 / regionalScale / (1 << (target.zoom() - zoom));
        Bounds bounds = new Bounds(west - margin, east + margin, north - margin, south + margin);
        List<RoadTile> result = new ArrayList<>(4);
        for (int x = (int) bounds.west; x <= (int) bounds.east; x++) {
            for (int y = (int) bounds.north; y <= (int) bounds.south; y++) {
                RoadTile cell = new RoadTile(zoom, x, y);
                if (!bounds.collect(cell, result, 2)) return Collections.emptyList();
            }
        }
        return result;
    }

    private record Bounds(double west, double east, double north, double south) {
        // The inverse shift may need just a thin strip of a coastal neighbour.
        // Refine only that intersection. Never request an unconfirmed parent
        // or mix parent and child data over the same part of the display.
        boolean collect(RoadTile source, List<RoadTile> result, int depth) {
            if (source.x() > east || source.x() + 1 <= west
                    || source.y() > south || source.y() + 1 <= north) return true;
            if (result.size() >= MAX_SOURCES) return false;
            if (allowed(source)) {
                result.add(source);
                return true;
            }
            if (depth == 0 || source.zoom() == MAX_ZOOM) return false;
            Bounds finer = new Bounds(west * 2, east * 2, north * 2, south * 2);
            for (int i = 0; i < 4; i++) {
                if (!finer.collect(child(source, i), result, depth - 1)) return false;
            }
            return true;
        }
    }

    private static double mapX(Coordinates point) {
        return (point.longitude + 180) / 360;
    }

    private static double mapY(Coordinates point) {
        double rad = Math.toRadians(point.latitude);
        return .5 - Math.log(Math.tan(rad / 2 + Math.PI / 4)) / (2 * Math.PI);
    }

    // Remove the MVT buffer in source space before reprojection. Otherwise the
    // adjoining cell's features would be drawn twice, especially overzoomed POIs.
    void add(Kind kind, Tags tags, int extent, List<double[]> paths) throws IOException {
        List<double[]> clipped = new ArrayList<>();
        for (double[] path : paths) {
            switch (kind) {
                case POINT -> {
                    if (path[0] >= 0 && path[0] < extent && path[1] >= 0 && path[1] < extent) clipped.add(path);
                }
                case LINE -> OsmPaths.lines(path, 0, extent, clipped);
                case POLYGON -> {
                    double[] ring = OsmPaths.ring(path, 0, extent);
                    if (ring.length >= 6) clipped.add(ring);
                    else if (clipped.isEmpty()) return;
                }
            }
        }
        if (clipped.isEmpty()) return;
        Shape shape = new Shape(kind, tags);
        for (double[] path : clipped) {
            OsmPaths.Buffer world = new OsmPaths.Buffer();
            // Long straight segments also need the non-linear coordinate shift.
            int previous = kind == Kind.POLYGON ? path.length - 2 : 0;
            for (int i = 0; i < path.length; i += 2) {
                double x = path[previous], y = path[previous + 1];
                double dx = path[i] - x, dy = path[i + 1] - y;
                int steps = Math.max(1, (int) Math.ceil(16 * Math.max(Math.abs(dx), Math.abs(dy)) / extent));
                if ((vertices += steps) > MAX_VERTICES) throw new IOException("Oversized vector geometry");
                for (int j = 1; j <= steps; j++) {
                    Coordinates display = source.point((x + dx * j / steps) / extent, (y + dy * j / steps) / extent,
                            Coordinates.Crs.WGS84).toGcj02();
                    double u = mapX(display), v = mapY(display);
                    world.add(u, v);
                    shape.west = Math.min(shape.west, u);
                    shape.north = Math.min(shape.north, v);
                    shape.east = Math.max(shape.east, u);
                    shape.south = Math.max(shape.south, v);
                }
                previous = i;
            }
            shape.paths.add(world.get());
            bytes += 32 + world.size * Double.BYTES;
        }
        shapes.add(shape);
        bytes += 256 + tags.name.length() * 2;
    }

    private static final class Shape {
        final Kind kind;
        final Tags tags;
        final List<double[]> paths = new ArrayList<>();
        double west = 1, north = 1, south, east;
        Shape(Kind kind, Tags tags) {
            this.kind = kind;
            this.tags = tags;
        }
    }

    /** Each call uses fresh arrays. A shared parent is safe for concurrent display-cell requests. */
    public List<Feature> clip(RoadTile target) {
        List<Feature> features = new ArrayList<>();
        double scale = 1 << target.zoom();
        for (Shape shape : shapes) {
            int gutter = shape.kind == Kind.LINE ? LINE_GUTTER : 0;
            double margin = (double) gutter / EXTENT;
            if (shape.east * scale < target.x() - margin || shape.south * scale < target.y() - margin
                    || shape.west * scale >= target.x() + 1 + margin
                    || shape.north * scale >= target.y() + 1 + margin) continue;
            List<int[]> parts = new ArrayList<>();
            for (double[] path : shape.paths) {
                double[] xy = new double[path.length];
                for (int i = 0; i < xy.length; i += 2) {
                    xy[i] = (path[i] * scale - target.x()) * EXTENT;
                    xy[i + 1] = (path[i + 1] * scale - target.y()) * EXTENT;
                }
                switch (shape.kind) {
                    case POINT -> {
                        if (xy[0] >= 0 && xy[0] < EXTENT && xy[1] >= 0 && xy[1] < EXTENT) {
                            parts.add(OsmPaths.round(xy, false));
                        }
                    }
                    case LINE -> {
                        List<double[]> lines = new ArrayList<>();
                        OsmPaths.lines(xy, -gutter, EXTENT + gutter, lines);
                        for (double[] line : lines) {
                            int[] points = OsmPaths.round(line, false);
                            if (points.length >= 4) parts.add(points);
                        }
                    }
                    case POLYGON -> {
                        int[] ring = OsmPaths.round(OsmPaths.ring(xy, 0, EXTENT), true);
                        if (ring.length >= 6 && OsmPaths.area(ring) != 0) parts.add(ring);
                    }
                }
                if (shape.kind == Kind.POLYGON && parts.isEmpty()) break;
            }
            if (!parts.isEmpty()) features.add(new Feature(shape.kind, shape.tags, parts));
        }
        return features;
    }
}
