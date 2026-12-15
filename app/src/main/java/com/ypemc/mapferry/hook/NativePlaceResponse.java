package com.ypemc.mapferry.hook;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.ypemc.mapferry.ipc.SearchClient;
import com.ypemc.mapferry.ipc.PlaceAliasStore;
import com.ypemc.mapferry.core.Coordinates;

/** Builds the local Maps 26.49.00 search response consumed by awmp.f. Never sent to Google. */
final class NativePlaceResponse {
    private final Object defaultResponse;
    private final Method parse;
    private final Constructor<?> openLocationCode;
    private final Method decodeLocationCode;
    private final Method serializeLocation;

    NativePlaceResponse(HostSymbols symbols) throws ReflectiveOperationException {
        Class<?> response = symbols.type("crbs");
        Class<?> message = symbols.type("cnrh");
        defaultResponse = symbols.field(response, "a").get(null);
        parse = symbols.method(message, "parseFrom", message, byte[].class);
        openLocationCode = symbols.constructor(symbols.type("cndb"), double.class, double.class, int.class);
        decodeLocationCode = symbols.method(symbols.type("cdso"), "a", String.class);
        serializeLocation = symbols.method(message, "toByteArray");
    }

    Object build(String keyword, List<SearchClient.Result> places, int width, int height,
                 boolean roadCoordinates) throws ReflectiveOperationException {
        Wire response = new Wire();
        // Maps 26.49 defaults crbs.e (tag 2, has more results) to true when absent.
        // Our provider response is a single final batch, including when it is empty.
        response.integer(2, 0);
        List<String> locationKeys = new ArrayList<>(places.size());
        Set<String> seen = new HashSet<>();
        Set<String> ambiguous = new HashSet<>();
        for (SearchClient.Result place : places) {
            if (!(place.latitude >= -90 && place.latitude <= 90
                    && place.longitude >= -180 && place.longitude <= 180)
                    || place.name == null || place.name.isEmpty()) {
                throw new IllegalArgumentException("Incomplete search result");
            }
            if (hasDetailId(place)) {
                locationKeys.add(null);
                continue;
            }
            // Maps 26.49's adsj uses a 12-digit Open Location Code, normalized to its
            // cell center, to identify a coordinate independently of a Google merchant.
            String code = openLocationCode.newInstance(place.latitude, place.longitude, 12).toString();
            Object location = decodeLocationCode.invoke(null, code);
            byte[] bytes = (byte[]) serializeLocation.invoke(location);
            String key = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            locationKeys.add(key);
            if (!seen.add(key)) ambiguous.add(key);
        }
        for (int i = 0; i < places.size(); i++) {
            SearchClient.Result place = places.get(i);
            // crbs.d (1) contains cqyu records. The native ooi adapter reads tag 1
            // as a cefu point, tag 3 as its title, and tag 4 as repeated address lines.
            Wire row = new Wire();
            row.message(1, point(place.latitude, place.longitude));
            row.text(3, place.name);
            // Distinguish homonymous OSM towers, stations and platforms without
            // changing the selected title, search query or identity.
            if (!place.details.category.isEmpty()) row.text(7, place.details.category);
            if (place.address != null && !place.address.isEmpty()) {
                row.text(4, place.address); // Result list address.
                if (place.alias != null) row.text(24, place.address); // Formatted place sheet address.
            }
            // The search map layer reads its visible label from cqyu.ay.c (cjzz).
            Wire mapLabel = new Wire();
            mapLabel.text(4, place.name);
            row.message(61, mapLabel);
            // The native identity lookup selects the first matching key; leave collocated
            // results unkeyed so that selecting one cannot open a different merchant.
            String key = locationKeys.get(i);
            String featureId = featureId(place.alias);
            if (!hasDetailId(place)) {
                // This row already contains all available information. Do not let
                // a coordinate lookup replace its known name with a numeric label.
                row.integer(16, 1);
            }
            if (featureId != null || !ambiguous.contains(key)) {
                row.message(162, reference(featureId, ambiguous.contains(key) ? null : key));
            }
            response.message(1, row);
        }
        if (!places.isEmpty() && width > 0 && height > 0) {
            response.message(3, viewport(places, width, height, roadCoordinates));
        }
        // Associate the submitted text with the result using crbi.c (query fragments).
        // Equal original/display strings keep the native spelling-correction flag clear.
        Wire fragment = new Wire();
        fragment.text(1, keyword);
        fragment.text(2, keyword);
        Wire query = new Wire();
        query.message(3, fragment);
        response.message(6, query);
        return parse.invoke(null, defaultResponse, response.toByteArray());
    }

    private static boolean hasDetailId(SearchClient.Result place) {
        return place.id != null && !place.id.isEmpty() && featureId(place.alias) != null;
    }

    static Wire featureReference(String featureId) { return reference(featureId, null); }

    private static Wire reference(String featureId, String coordinate) {
        Wire identifier = new Wire();
        if (featureId != null) identifier.text(1, featureId);
        if (coordinate != null) identifier.text(5, coordinate);
        Wire reference = new Wire();
        reference.message(1, identifier); // ckxw.c
        return reference;
    }

    static String featureId(PlaceAliasStore.Alias alias) {
        if (alias == null || alias.low == 0 || !PlaceAliasStore.hasAliasPrefix(alias.high)) return null;
        return "0x" + Long.toHexString(alias.high) + ":0x" + Long.toHexString(alias.low);
    }

    /** crbs.g carries the native camera. bkoc.c requires both a position and a viewport size. */
    private static Wire viewport(List<SearchClient.Result> rows, int width, int height,
                                 boolean roadCoordinates) {
        double north = -90, south = 90, west = 180, east = -180;
        for (SearchClient.Result row : rows) {
            Coordinates point = NativeMapCoordinates.displayPoint(
                    roadCoordinates, row.latitude, row.longitude);
            north = Math.max(north, point.latitude);
            south = Math.min(south, point.latitude);
            west = Math.min(west, point.longitude);
            east = Math.max(east, point.longitude);
        }
        double latitude = (north + south) / 2;
        double longitude = (west + east) / 2;
        double radius = 6_371_010; // Same spherical radius as the host's camera conversion.
        double northSouth = Math.toRadians(north - south) * radius;
        double eastWest = Math.toRadians(east - west) * radius * Math.cos(Math.toRadians(latitude));
        // Retain a neighbourhood view for a single place or several entrances to one building.
        double span = Math.max(500, 1.25 * Math.max(northSouth, eastWest * height / width));
        float fov = 30f;
        double altitude = span / (2 * Math.tan(Math.toRadians(fov / 2)));
        Wire camera = point(latitude, longitude);
        camera.number(1, altitude);
        Wire size = new Wire();
        size.integer(1, width);
        size.integer(2, height);
        Wire viewport = new Wire();
        viewport.message(1, camera);
        viewport.message(3, size);
        viewport.decimal(4, fov);
        return viewport;
    }

    private static Wire point(double latitude, double longitude) {
        Wire point = new Wire();
        point.number(2, longitude);
        point.number(3, latitude);
        return point;
    }

    /** The protobuf scalar and nested-message fields used by this versioned POI projection. */
    static final class Wire extends ByteArrayOutputStream {
        void message(int tag, Wire value) {
            bytes(tag, value.toByteArray());
        }

        void text(int tag, String value) {
            bytes(tag, value.getBytes(StandardCharsets.UTF_8));
        }

        void bytes(int tag, byte[] value) {
            varint(tag << 3 | 2);
            varint(value.length);
            write(value, 0, value.length);
        }

        void number(int tag, double value) {
            fixed64(tag, Double.doubleToRawLongBits(value));
        }

        void fixed64(int tag, long bits) {
            varint(tag << 3 | 1);
            for (int shift = 0; shift < Long.SIZE; shift += Byte.SIZE) write((int) (bits >>> shift));
        }

        void integer(int tag, int value) {
            varint(tag << 3);
            varint(value);
        }

        void integer64(int tag, long value) {
            varint(tag << 3);
            varint(value);
        }

        void decimal(int tag, float value) {
            fixed32(tag, Float.floatToRawIntBits(value));
        }

        void fixed32(int tag, int bits) {
            varint(tag << 3 | 5);
            for (int shift = 0; shift < Integer.SIZE; shift += Byte.SIZE) write(bits >>> shift);
        }

        void varint(int value) {
            varint(Integer.toUnsignedLong(value));
        }

        private void varint(long value) {
            while ((value & ~0x7fL) != 0) {
                write((int) (value & 0x7f) | 0x80);
                value >>>= 7;
            }
            write((int) value);
        }
    }
}
