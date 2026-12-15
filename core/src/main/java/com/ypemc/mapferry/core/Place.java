package com.ypemc.mapferry.core;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.Collections;
import java.util.Locale;

/** IDs belong to the provider that returned the place. Coordinates retain their source CRS. */
public final class Place {
    public final Provider provider;
    public final String id;
    public final String name;
    public final String address;
    public final Coordinates coordinates;
    public final PlaceDetails details;
    /** Distance from the nearby search center in metres, or NaN for a search without a center. */
    public final double distanceMeters;

    Place(Provider provider, String id, String name, String address, Coordinates coordinates) {
        this(provider, id, name, address, coordinates, PlaceDetails.EMPTY, Double.NaN);
    }

    Place(Provider provider, String id, String name, String address, Coordinates coordinates,
          PlaceDetails details, double distanceMeters) {
        this.provider = provider;
        this.id = id;
        this.name = name;
        this.address = address;
        this.coordinates = coordinates;
        this.details = details;
        this.distanceMeters = distanceMeters;
    }

    Place withDistanceMeters(double meters) {
        if (!Double.isFinite(meters) || meters < 0) throw new IllegalArgumentException("Invalid distance");
        return new Place(provider, id, name, address, coordinates, details, meters);
    }

    /** Photon search and a locally reopened OSM card share the same typed object identity. */
    public static Place osm(String id, String name, String address, Coordinates point, String category) {
        if (!id.isEmpty() && !id.matches("[NWR][1-9][0-9]{0,18}") || name.trim().isEmpty()
                || point.crs != Coordinates.Crs.WGS84) throw new IllegalArgumentException("Invalid OSM place");
        PlaceDetails details = new PlaceDetails(category, "", "", Double.NaN, -1, Collections.emptyList());
        return new Place(Provider.OSM, id, name, address, point, details, Double.NaN);
    }

    /** On the tested Maps version, the street markings and satellite imagery use different coordinates. */
    public String mainlandMapsPinUri(boolean alignToSatelliteImagery) {
        if (coordinates.crs != Coordinates.Crs.GCJ02 && provider != Provider.OSM) {
            throw new IllegalArgumentException("A mainland map pin requires GCJ-02 coordinates");
        }
        Coordinates point = alignToSatelliteImagery ? coordinates.toWgs84() : coordinates.toGcj02();
        return mapsPinUri(point, name);
    }

    /** Opens a named coordinate in Maps. Only the label is free text. */
    public static String mapsPinUri(Coordinates point, String name) {
        String uri = String.format(Locale.ROOT, "geo:0,0?q=%.7f,%.7f", point.latitude, point.longitude);
        if (name == null || name.trim().isEmpty()) return uri;
        try {
            String label = URLEncoder.encode(name.trim(), "UTF-8").replace("+", "%20");
            return uri + "(" + label + ")";
        } catch (UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
