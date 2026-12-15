package com.ypemc.mapferry.core;

/** Offline regression cases; run with java com.ypemc.mapferry.core.CoordinatesTest. */
public final class CoordinatesTest {
    public static void main(String[] args) {
        // Beijing, Shanghai and Shenzhen vectors published in
        // https://go-tools.org/tools/coordinate-converter#coordinate-conversion-examples
        checkConversion(39.910634, 116.403672, 39.909230, 116.397428);
        checkConversion(31.237678, 121.504188, 31.239692, 121.499755);
        checkConversion(22.540379, 114.062979, 22.543096, 114.057865);

        Coordinates untouched = Coordinates.wgs84(-90, 180);
        if (untouched.toWgs84() != untouched) throw new AssertionError("WGS84 point changed");
        checkDistances();
        checkInvalid(Double.NaN, 116);
        checkInvalid(31, Double.POSITIVE_INFINITY);
        checkInvalid(90.1, 121);
        checkInvalid(31, -180.1);
    }

    private static void checkConversion(double gcjLat, double gcjLon, double wgsLat, double wgsLon) {
        Coordinates wgs = Coordinates.wgs84(wgsLat, wgsLon);
        Coordinates gcj = Coordinates.gcj02(gcjLat, gcjLon);
        Coordinates shifted = wgs.toGcj02();
        Coordinates estimatedGps = gcj.toWgs84();
        if (shifted.crs != Coordinates.Crs.GCJ02 || estimatedGps.crs != Coordinates.Crs.WGS84
                || gcj.toGcj02() != gcj || wgs.toWgs84() != wgs) {
            throw new AssertionError("Wrong CRS or duplicate conversion");
        }
        // Check the independent six-decimal examples before checking round-trip consistency.
        close(shifted.latitude, gcjLat, 0.000002);
        close(shifted.longitude, gcjLon, 0.000002);
        close(estimatedGps.latitude, wgsLat, 0.000002);
        close(estimatedGps.longitude, wgsLon, 0.000002);
        close(wgs.distanceMetersTo(shifted.toWgs84()), 0, 0.001);
        close(gcj.distanceMetersTo(estimatedGps.toGcj02()), 0, 0.001);
    }

    private static void checkDistances() {
        Coordinates start = Coordinates.gcj02(40, 116);
        close(start.distanceMetersTo(start), 0, 0);
        // Same angular increment points north or east: longitude contracts by cos(40 degrees).
        close(start.distanceMetersTo(Coordinates.gcj02(40.01, 116)), 1111.9508, 0.01);
        close(start.distanceMetersTo(Coordinates.gcj02(40, 116.01)), 851.8037, 0.01);
        // Fixed offsets straddle a 5-km distance filter.
        if (start.distanceMetersTo(Coordinates.gcj02(40.0449, 116)) >= 5000
                || start.distanceMetersTo(Coordinates.gcj02(40.045, 116)) <= 5000) {
            throw new AssertionError("Unexpected 5000 metre boundary");
        }
        Coordinates west = Coordinates.wgs84(0, 179.999);
        Coordinates east = Coordinates.wgs84(0, -179.999);
        close(west.distanceMetersTo(east), 222.3902, 0.01);
        close(east.distanceMetersTo(west), west.distanceMetersTo(east), 0.000001);
        close(Coordinates.wgs84(0, 0).distanceMetersTo(Coordinates.wgs84(0, 180)),
                20_015_114.442, 0.01);
        try {
            start.distanceMetersTo(Coordinates.wgs84(40, 116));
            throw new AssertionError("Distance accepted mixed coordinate systems");
        } catch (IllegalArgumentException expected) {
            // The caller must choose the CRS for comparison.
        }
    }

    private static void close(double actual, double expected, double tolerance) {
        if (!(Math.abs(actual - expected) <= tolerance)) {
            throw new AssertionError("Expected " + expected + " but got " + actual);
        }
    }

    private static void checkInvalid(double latitude, double longitude) {
        try {
            Coordinates.gcj02(latitude, longitude);
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Invalid coordinate accepted");
    }
}
