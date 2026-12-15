package com.ypemc.mapferry.core;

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
        RoadViewport view = RoadViewport.at(latitude, longitude, zoom);
        return view == null ? null : view.markers();
    }

    public boolean includes(RoadTile cell) {
        return cell.supportsMarkers() && new RoadViewport(zoom(), center.x(), center.y()).includes(cell);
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
