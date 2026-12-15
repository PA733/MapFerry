package com.ypemc.mapferry.core;

/** A latitude/longitude pair in degrees, tagged with its source coordinate system. */
public final class Coordinates {
    public enum Crs { WGS84, GCJ02 }

    public final Crs crs;
    public final double latitude;
    public final double longitude;

    private Coordinates(Crs crs, double latitude, double longitude) {
        // Positive range comparisons also reject NaN and infinities.
        if (!(latitude >= -90 && latitude <= 90 && longitude >= -180 && longitude <= 180)) {
            throw new IllegalArgumentException("Invalid latitude or longitude");
        }
        this.crs = crs;
        this.latitude = latitude;
        this.longitude = longitude;
    }

    /** For a mainland result whose provider contract specifies shifted GCJ-02. */
    public static Coordinates gcj02(double latitude, double longitude) {
        return new Coordinates(Crs.GCJ02, latitude, longitude);
    }

    public static Coordinates wgs84(double latitude, double longitude) {
        return new Coordinates(Crs.WGS84, latitude, longitude);
    }

    /** Convert a known mainland point, preserving its source tag until conversion. */
    public Coordinates to(Crs target) {
        return switch (target) {
            case WGS84 -> toWgs84();
            case GCJ02 -> toGcj02();
        };
    }

    /**
     * Estimate the GCJ-02 coordinate of a known mainland location using the public offset model.
     * The caller must establish the geographic region separately. Applying the offset outside its
     * mainland coverage has no defined meaning. An already shifted point is returned as-is.
     */
    public Coordinates toGcj02() {
        if (crs == Crs.GCJ02) return this;
        double x = longitude - 105;
        double y = latitude - 35;
        double shared = harmonics(x, 6, 20, 2, 20);
        double north = shared - 100 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y
                + 0.2 * Math.sqrt(Math.abs(x)) + harmonics(y, 1, 20, 1.0 / 3, 40)
                + harmonics(y, 1.0 / 12, 160, 1.0 / 30, 320);
        double east = shared + 300 + x + 2 * y + 0.1 * x * x + 0.1 * x * y
                + 0.1 * Math.sqrt(Math.abs(x)) + harmonics(x, 1, 20, 1.0 / 3, 40)
                + harmonics(x, 1.0 / 12, 150, 1.0 / 30, 300);

        // Convert model offsets in metres to angular offsets on its reference ellipsoid.
        double semiMajorAxis = 6378245;
        double eccentricitySquared = 0.006693421622965943;
        double radians = Math.toRadians(latitude);
        double sinLat = Math.sin(radians);
        double scale = 1 - eccentricitySquared * sinLat * sinLat;
        double primeVertical = semiMajorAxis / Math.sqrt(scale);
        double meridional = primeVertical * (1 - eccentricitySquared) / scale;
        return gcj02(latitude + Math.toDegrees(north / meridional),
                longitude + Math.toDegrees(east / (primeVertical * Math.cos(radians))));
    }

    /** Invert the same model iteratively for a known mainland GCJ-02 point. */
    public Coordinates toWgs84() {
        if (crs == Crs.WGS84) return this;
        Coordinates guess = wgs84(latitude, longitude);
        for (int i = 0; i < 8; i++) {
            Coordinates projected = guess.toGcj02();
            double latitudeError = latitude - projected.latitude;
            double longitudeError = longitude - projected.longitude;
            guess = wgs84(guess.latitude + latitudeError, guess.longitude + longitudeError);
            if (Math.max(Math.abs(latitudeError), Math.abs(longitudeError)) < 1e-9) return guess;
        }
        throw new IllegalArgumentException("Unable to normalize GCJ-02 coordinates");
    }

    /**
     * Approximate great-circle distance in metres, using the mean Earth radius.
     * Both points must be expressed in the same CRS. GCJ-02 pairs measure separation
     * in the provider's shifted coordinates, as used for nearby search and sorting.
     */
    public double distanceMetersTo(Coordinates other) {
        if (other.crs != crs) throw new IllegalArgumentException("Distance requires matching coordinate systems");
        double sinHalfLat = Math.sin(Math.toRadians(other.latitude - latitude) / 2);
        double longitudeDelta = Math.IEEEremainder(other.longitude - longitude, 360);
        double sinHalfLon = Math.sin(Math.toRadians(longitudeDelta) / 2);
        double a = sinHalfLat * sinHalfLat + Math.cos(Math.toRadians(latitude))
                * Math.cos(Math.toRadians(other.latitude)) * sinHalfLon * sinHalfLon;
        return 2 * 6_371_008.8 * Math.asin(Math.sqrt(Math.min(1, a)));
    }

    private static double harmonics(double angle, double f1, double a1, double f2, double a2) {
        return (a1 * Math.sin(Math.PI * angle * f1) + a2 * Math.sin(Math.PI * angle * f2)) * 2 / 3;
    }
}
