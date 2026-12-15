package com.ypemc.mapferry.core;

/** One north-origin XYZ cell of the 26.49 road map, independent of the phone and search settings. */
public record RoadTile(int zoom, int x, int y) {
    public RoadTile {
        if (zoom < 0 || zoom > 22 || x < 0 || y < 0 || x >= (1 << zoom) || y >= (1 << zoom)) {
            throw new IllegalArgumentException("Invalid tile");
        }
    }

    public RoadTile parent() {
        return new RoadTile(zoom - 1, x >> 1, y >> 1);
    }

    /** GeoXP reuses the z18 label layer while the camera zooms farther in. */
    public boolean supportsMarkers() { return zoom >= 9 && zoom <= 18; }

    /** Maps 26.49 can display these OSM levels without requesting a separate label plane. */
    public boolean overview() { return zoom >= 9 && zoom <= 11; }

    /** Half-open GCJ-02 cell. Round only after choosing the unique owner. */
    public int[] anchor(Coordinates point) {
        if (point.crs != Coordinates.Crs.GCJ02) throw new IllegalArgumentException("Expected a display point");
        double scale = 1 << zoom;
        double u = (point.longitude + 180) / 360 * scale - x;
        double v = (1 - Math.log(Math.tan(Math.PI / 4 + Math.toRadians(point.latitude) / 2))
                / Math.PI) * scale / 2 - y;
        if (!(u >= 0 && u < 1 && v >= 0 && v < 1)) return null;
        return new int[]{Math.min(4095, (int) Math.round(u * 4096)), Math.min(4095, (int) Math.round(v * 4096))};
    }

    // The existing Maps road renderer, including its location dot, uses shifted display
    // coordinates in mainland China. Retain the same grid on both sides of a fallback.
    Coordinates point(double u, double v) {
        return point(u, v, Coordinates.Crs.GCJ02);
    }

    Coordinates point(double u, double v, Coordinates.Crs grid) {
        double n = 1 << zoom;
        double lat = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * (y + v) / n))));
        double lon = (x + u) * 360 / n - 180;
        return grid == Coordinates.Crs.WGS84 ? Coordinates.wgs84(lat, lon) : Coordinates.gcj02(lat, lon);
    }

    /** A cheap rejection only. The offline polygon check is performed on a worker. */
    public boolean mayBeMainland() {
        if (zoom < 6) return false;
        Coordinates center = point(.5, .5);
        return center.latitude >= 17 && center.latitude <= 54
                && center.longitude >= 73 && center.longitude <= 135.5;
    }

    public boolean insideMainland() {
        return insideMainland(Coordinates.Crs.GCJ02);
    }

    /** OSM's source cells and the host's display cells are different geographic footprints. */
    boolean insideMainland(Coordinates.Crs grid) {
        if (!mayBeMainland()) return false;
        Coordinates wgs = point(.5, .5, grid).toWgs84();
        // Enclose the entire rectangle, including indentations in the coastline and holes.
        // The highest ground resolution in a northern-hemisphere tile is at its south edge.
        // Allow for ellipsoid scale, inverse-shift variation and projection rounding as well.
        double south = point(0, 1).latitude;
        double side = 360.0 / (1 << zoom) * 112_000 * Math.cos(Math.toRadians(south));
        double radius = side * Math.sqrt(.5) * 1.02 + 25;
        return MainlandRegion.containsLocation(wgs.latitude, wgs.longitude, radius);
    }
}
