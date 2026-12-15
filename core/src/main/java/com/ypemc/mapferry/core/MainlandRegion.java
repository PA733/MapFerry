package com.ypemc.mapferry.core;

/** Offline mainland check for a WGS84 device location and its reported horizontal accuracy. */
public final class MainlandRegion {
    // Natural Earth represents borders and coastlines at 1:10m. Keep uncertain fixes on Google.
    private static final double MAP_MARGIN_METERS = 2_000;
    private static final double UNITS_PER_DEGREE = 100_000;
    private static final double MIN_METERS_PER_DEGREE = 110_000;
    private static final double MAX_METERS_PER_DEGREE = 112_000;
    private static final int[][] RINGS = MainlandBoundaryData.rings();

    private MainlandRegion() {}

    /** Test the national land outline, with a corroborating administrative mask for Pearl River channels. */
    public static boolean containsLocation(double latitude, double longitude, double accuracyMeters) {
        if (!(latitude >= -90 && latitude <= 90 && longitude >= -180 && longitude <= 180
                && accuracyMeters > 0 && Double.isFinite(accuracyMeters))) {
            return false;
        }

        double radius = accuracyMeters + MAP_MARGIN_METERS;
        // Lower bounds on the WGS84 metres per degree anywhere within the uncertainty circle.
        // This slightly underestimates segment distances, including for east/west borders.
        double extremeLatitude = Math.abs(latitude) + radius / MIN_METERS_PER_DEGREE;
        if (extremeLatitude >= 90) return false;
        double northScale = MIN_METERS_PER_DEGREE / UNITS_PER_DEGREE;
        double eastScale = northScale * Math.cos(Math.toRadians(extremeLatitude));
        double originX = longitude * UNITS_PER_DEGREE;
        double originY = latitude * UNITS_PER_DEGREE;
        double land = clearance(RINGS, originX, originY, eastScale, northScale);
        if (land > radius) return true;

        // Narrow delta channels can be cut out as sea on the national map. A second source
        // must cover the full accuracy circle, and it can only correct the existing map margin.
        // For an offshore point, convert the lower-bound metric to an upper distance bound.
        double landReach = land < 0
                ? accuracyMeters + (-land) * MAX_METERS_PER_DEGREE / (eastScale * UNITS_PER_DEGREE)
                : accuracyMeters - land;
        return landReach <= MAP_MARGIN_METERS
                && clearance(PearlRiverBoundary.RINGS, originX, originY, eastScale, northScale) > accuracyMeters;
    }

    /** Signed distance to the closest boundary in the conservative local metric (positive inside). */
    private static double clearance(int[][] rings, double originX, double originY,
                                    double eastScale, double northScale) {
        double minimumSquared = Double.POSITIVE_INFINITY;
        boolean inside = false;
        // The even-odd rule also covers islands and interior holes, regardless of ring winding.
        for (int[] ring : rings) {
            double x1 = (ring[ring.length - 2] - originX) * eastScale;
            double y1 = (ring[ring.length - 1] - originY) * northScale;
            for (int i = 0; i < ring.length; i += 2) {
                double x2 = (ring[i] - originX) * eastScale;
                double y2 = (ring[i + 1] - originY) * northScale;
                minimumSquared = Math.min(minimumSquared, squaredDistanceToSegment(x1, y1, x2, y2));
                if ((y1 > 0) != (y2 > 0)) {
                    double crossingX = x1 - y1 * (x2 - x1) / (y2 - y1);
                    if (crossingX > 0) inside = !inside;
                }
                x1 = x2;
                y1 = y2;
            }
        }
        return (inside ? 1 : -1) * Math.sqrt(minimumSquared);
    }

    /** Squared distance from the origin to the closest point along a finite segment. */
    private static double squaredDistanceToSegment(double x1, double y1, double x2, double y2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        double lengthSquared = dx * dx + dy * dy;
        if (lengthSquared == 0) return x1 * x1 + y1 * y1;
        double fraction = Math.max(0, Math.min(1, -(x1 * dx + y1 * dy) / lengthSquared));
        double x = x1 + fraction * dx;
        double y = y1 + fraction * dy;
        return x * x + y * y;
    }
}
