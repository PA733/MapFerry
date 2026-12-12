package dev.mapsbridge.core;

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

    // The existing Maps road renderer, including its location dot, uses shifted display
    // coordinates in mainland China. Retain the same grid on both sides of a fallback.
    Coordinates point(double u, double v) {
        double n = 1 << zoom;
        double lat = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * (y + v) / n))));
        return Coordinates.gcj02(lat, (x + u) * 360 / n - 180);
    }

    /** A cheap rejection only. The offline polygon check is performed on a worker. */
    public boolean mayBeMainland() {
        if (zoom < 6) return false;
        Coordinates center = point(.5, .5);
        return center.latitude >= 17 && center.latitude <= 54
                && center.longitude >= 73 && center.longitude <= 135.5;
    }

    public boolean insideMainland() {
        if (!mayBeMainland()) return false;
        Coordinates center = point(.5, .5);
        Coordinates wgs = center.toWgs84();
        // Enclose the entire rectangle, including indentations in the coastline and holes.
        // The highest ground resolution in a northern-hemisphere tile is at its south edge.
        // Allow for ellipsoid scale, inverse-shift variation and projection rounding as well.
        double south = point(0, 1).latitude;
        double side = 360.0 / (1 << zoom) * 112_000 * Math.cos(Math.toRadians(south));
        double radius = side * Math.sqrt(.5) * 1.02 + 25;
        return MainlandRegion.containsLocation(wgs.latitude, wgs.longitude, radius);
    }
}
