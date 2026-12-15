package com.ypemc.mapferry.core;

/** The visible map centre in quarter-tile units. Local to the host, never a device fix. */
public record RoadViewport(int zoom, int x, int y) {
    public static RoadViewport at(double latitude, double longitude, float zoom) {
        if (!(latitude >= 17 && latitude <= 54 && longitude >= 73 && longitude <= 135.5
                && zoom >= OsmVectorTile.MIN_ZOOM - .5f && zoom <= 24)) return null;
        int level = Math.min(22, Math.round(zoom));
        int scale = 1 << (level + 2);
        int x = (int) ((longitude + 180) / 360 * scale);
        int y = (int) ((1 - Math.log(Math.tan(Math.PI / 4 + Math.toRadians(latitude) / 2)) / Math.PI)
                * scale / 2);
        return new RoadViewport(level, x, y);
    }

    /** Only the existing z9..18 reference is eligible for a place request. */
    public MarkerWindow markers() {
        if (zoom < 9) return null;
        int shift = Math.max(0, zoom - 18);
        RoadTile center = new RoadTile(zoom + 2 - shift, x >> shift, y >> shift);
        return center.mayBeMainland() ? new MarkerWindow(center) : null;
    }

    /** GeoXP can request z12 for a z13 camera and keep z18 labels at maximum zoom. */
    public boolean includes(RoadTile cell) {
        int difference = zoom - cell.zoom();
        if (difference < -1 || difference > 2 && cell.zoom() < 18) return false;
        double scale = Math.scalb(1.0, difference + 2);
        double dx = (x + .5) - (cell.x() + .5) * scale;
        double dy = (y + .5) - (cell.y() + .5) * scale;
        return Math.abs(dx) <= 7 + scale / 2 && Math.abs(dy) <= 7 + scale / 2;
    }
}
