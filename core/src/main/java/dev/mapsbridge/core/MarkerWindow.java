package dev.mapsbridge.core;

/** A coarse display-grid reference for grouping labels, never a device fix.
 * The centre is quantized to a quarter of a display tile. Only the grid key crosses IPC.
 */
public record MarkerWindow(RoadTile center) {
    public MarkerWindow {
        if (center.zoom() < 11 || center.zoom() > 20 || !center.mayBeMainland()) {
            throw new IllegalArgumentException("Invalid viewing area");
        }
    }

    public int zoom() { return center.zoom() - 2; }

    /** GeoXP may keep a displayed overview in memory through several later zoom changes.
     * Give all lower-resolution cells in this burst the same coarse reference. */
    public MarkerWindow forOverview() {
        if (zoom() <= 11) return this;
        int shift = center.zoom() - 12;
        return new MarkerWindow(new RoadTile(12, center.x() >> shift, center.y() >> shift));
    }

    public static MarkerWindow at(double latitude, double longitude, float zoom) {
        if (!(latitude >= 17 && latitude <= 54 && longitude >= 73 && longitude <= 135.5
                && zoom >= 8.5f && zoom <= 24)) return null;
        int level = Math.min(18, Math.round(zoom)) + 2;
        int scale = 1 << level;
        int x = (int) ((longitude + 180) / 360 * scale);
        int y = (int) ((1 - Math.log(Math.tan(Math.PI / 4 + Math.toRadians(latitude) / 2)) / Math.PI)
                * scale / 2);
        return new MarkerWindow(new RoadTile(level, x, y));
    }

    public boolean includes(RoadTile cell) {
        // GeoXP can serve z12 labels to the z13 camera or z14 to z16. Reject unrelated
        // grid requests and the distant transition frames of a cross-city animation.
        int difference = zoom() - cell.zoom();
        if (difference < -1 || difference > 2 || !cell.supportsMarkers()) return false;
        double scale = Math.scalb(1.0, center.zoom() - cell.zoom());
        double x = (center.x() + .5) - (cell.x() + .5) * scale;
        double y = (center.y() + .5) - (cell.y() + .5) * scale;
        return Math.abs(x) <= 7 + scale / 2 && Math.abs(y) <= 7 + scale / 2;
    }

    Coordinates point() { return center.point(.5, .5); }

    /** Try smaller concentric circles near a boundary. No calls with uncertain coverage. */
    public int radius() {
        Coordinates gcj = point(), wgs = gcj.toWgs84();
        int radius = Math.min(50_000, (int) (gcj.distanceMetersTo(center.point(1, .5)) * 11));
        for (int i = 0; i < 4; i++, radius /= 2) {
            if (MainlandRegion.containsLocation(wgs.latitude, wgs.longitude, radius * 1.03 + 25)) return radius;
        }
        return 0;
    }
}
