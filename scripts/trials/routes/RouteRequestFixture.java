package com.ypemc.mapferry.hook;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.RoutePlan;

/** Synthetic Maps wire messages. Coordinates are two public Beijing landmarks. */
public final class RouteRequestFixture {
    private static final byte[] BEIJING_STATION = point(39.901434, 116.421122);
    private static final byte[] TIANANMEN = point(39.907316, 116.391247);

    private static byte[] concat(byte[]... chunks) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] chunk : chunks) out.write(chunk, 0, chunk.length);
        return out.toByteArray();
    }

    private static byte[] varint(long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while ((value & ~127L) != 0) {
            out.write((int) value | 128);
            value >>>= 7;
        }
        out.write((int) value);
        return out.toByteArray();
    }

    private static byte[] integer(int field, int value) {
        return concat(varint(field << 3), varint(value));
    }

    private static byte[] message(int field, byte[]... content) {
        byte[] nested = concat(content);
        return concat(varint(field << 3 | 2), varint(nested.length), nested);
    }

    private static byte[] number(int field, double value) {
        return concat(varint(field << 3 | 1), ByteBuffer.allocate(8)
                .order(ByteOrder.LITTLE_ENDIAN).putDouble(value).array());
    }

    private static byte[] point(double lat, double lon) {
        return message(3, number(3, lat), number(4, lon));
    }

    private static byte[] request(int context, int mode, byte[] start, byte[] end,
                                  byte[] options, byte[] extra) {
        return requestWithOptions(context, start, end, concat(message(17, integer(1, mode)), options), extra);
    }

    private static byte[] requestWithOptions(int context, byte[] start, byte[] end, byte[] options, byte[] extra) {
        return message(1, message(34, integer(1, 10), integer(2, context)), message(6, options),
                message(1, start), message(1, end), extra);
    }

    static byte[] mixedRequest(int active) {
        return mixedRequest(2, active, BEIJING_STATION, TIANANMEN);
    }

    private static byte[] mixedRequest(int purpose, int active, byte[] origin, byte[] destination) {
        ByteArrayOutputStream tabs = new ByteArrayOutputStream();
        for (int mode : new int[]{0, 3, 2, 1}) {
            byte[] tab = message(1, message(1, integer(1, mode)));
            tabs.write(tab, 0, tab.length);
        }
        byte[] selection = message(17, integer(1, 6), integer(2, 3), message(13, tabs.toByteArray(), integer(3, active)));
        return requestWithOptions(purpose, origin, destination, selection, EMPTY);
    }

    private static boolean matchesPlacePrefetch(byte[] packet, Coordinates fix, Coordinates selected) {
        NativeRouteRequest request = NativeRouteRequest.placePrefetch(packet);
        return request != null && request.matchesPrefetch(fix, selected);
    }

    static byte[] samplePlacePrefetch() {
        byte[] myLocation = concat(integer(5, 0), integer(6, 4));
        byte[] place = concat(integer(5, 4), integer(6, 2), TIANANMEN);
        return mixedRequest(3, 0, myLocation, place);
    }

    static byte[] sampleMixedRequest() {
        return mixedRequest(0);
    }

    private static final byte[] EMPTY = new byte[0];

    static byte[] sampleRequest(int context, int mode) {
        return request(context, mode, BEIJING_STATION, TIANANMEN, EMPTY, EMPTY);
    }

    static byte[] sampleWalk(Coordinates start, Coordinates end, boolean current) {
        byte[] live = current ? concat(integer(5, 0), integer(6, 4)) : EMPTY;
        return request(2, 2, concat(live, point(start.latitude, start.longitude)),
                point(end.latitude, end.longitude), EMPTY, EMPTY);
    }

    static byte[] sampleAliasDestination(String feature) {
        return request(2, 0, BEIJING_STATION, concat(TIANANMEN,
                message(2, feature.getBytes(java.nio.charset.StandardCharsets.UTF_8))), EMPTY, EMPTY);
    }

    static final Coordinates REROUTE_FIX = Coordinates.wgs84(39.901434, 116.391247);
    static final Coordinates REROUTE_DESTINATION = Coordinates.wgs84(39.907316, 116.391247);

    static byte[] sampleReroute(int purpose, int detail, byte[] extraOptions, boolean via) {
        return concat(rerouteBody(purpose, detail, extraOptions, via), recordedFix(REROUTE_FIX));
    }

    private static byte[] recordedFix(Coordinates fix) {
        return message(6, message(5, fixed32(1, fix.latitude), fixed32(2, fix.longitude)));
    }

    private static byte[] fixed32(int tag, double coordinate) {
        return concat(varint(tag << 3 | 5), ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                .putInt((int) Math.round(coordinate * 1e7)).array());
    }

    private static byte[] rerouteBody(int purpose, int detail, byte[] extraOptions, boolean via) {
        return rerouteBody(purpose, detail, extraOptions, via, 5);
    }

    private static byte[] rerouteBody(int purpose, int detail, byte[] extraOptions, boolean via, int reason) {
        return rerouteBody(purpose, detail, extraOptions, via, reason, 0);
    }

    private static byte[] rerouteBody(int purpose, int detail, byte[] extraOptions, boolean via, int reason, int mode) {
        return message(1, message(34, integer(1, 11), integer(2, purpose)), integer(5, detail), message(19, integer(1, reason)),
                message(6, message(17, integer(1, mode)), extraOptions),
                message(1, integer(5, 0), integer(6, 4)),
                via ? message(1, BEIJING_STATION) : EMPTY, message(1, TIANANMEN));
    }

    static byte[] sampleReroute() { return sampleReroute(4, 4, EMPTY, false); }

    static byte[] sampleReroute(RoutePlan.Mode mode) {
        return concat(rerouteBody(4, 4, EMPTY, false, 5, NativeRouteTrip.travelMode(mode)), recordedFix(REROUTE_FIX));
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static void reject(int context, int mode, byte[] start, byte[] options, byte[] extra) {
        check(NativeRouteRequest.parse(request(context, mode, start, TIANANMEN, options, extra)) == null);
    }

    public static void main(String[] args) {
        byte[] reroute = sampleReroute();
        String shape = NativeRouteRequest.rerouteShape(reroute);
        check(shape.contains("context=11/4 detail=4 mode=0 waypoints=2"));
        check("unavailable".equals(NativeRouteRequest.rerouteShape(new byte[]{-1})));
        // The report is identical for different byte strings inside the same field.
        check(NativeRouteRequest.rerouteShape(sampleReroute(4, 4, message(42, new byte[]{1}), false)).equals(
                NativeRouteRequest.rerouteShape(sampleReroute(4, 4, message(42, new byte[]{2, 3}), false))));
        check(NativeRouteRequest.parse(reroute) == null);
        NativeRouteRequest recalculation = NativeRouteRequest.parseReroute(reroute, REROUTE_FIX, REROUTE_DESTINATION);
        check(recalculation != null && !recalculation.needsCurrentLocation()
                && recalculation.selectedMode() == RoutePlan.Mode.DRIVING);
        byte[] walk = sampleReroute(RoutePlan.Mode.WALKING);
        NativeRouteRequest pedestrian = NativeRouteRequest.parseReroute(walk, REROUTE_FIX, REROUTE_DESTINATION,
                RoutePlan.Mode.WALKING, ignored -> {});
        check(pedestrian != null && pedestrian.selectedMode() == RoutePlan.Mode.WALKING);
        check(NativeRouteRequest.parseReroute(walk, REROUTE_FIX, REROUTE_DESTINATION) == null);
        check(NativeRouteRequest.parseReroute(sampleReroute(RoutePlan.Mode.TRANSIT), REROUTE_FIX, REROUTE_DESTINATION,
                RoutePlan.Mode.TRANSIT, ignored -> {}) == null); // Live Trips uses a different flow.
        byte[] accessible = concat(rerouteBody(4, 4, message(68, integer(1, 1)), false, 5, 2), recordedFix(REROUTE_FIX));
        check(NativeRouteRequest.parseReroute(accessible, REROUTE_FIX, REROUTE_DESTINATION,
                RoutePlan.Mode.WALKING, ignored -> {}) == null);
        check(NativeRouteRequest.parseReroute(reroute, REROUTE_FIX, REROUTE_DESTINATION, RoutePlan.Mode.WALKING, ignored -> {}) == null);
        for (byte[] unrelated : new byte[][]{sampleRequest(2, 0), sampleReroute(23, 4, EMPTY, false),
                concat(rerouteBody(4, 4, EMPTY, false, 1), recordedFix(REROUTE_FIX)),
                rerouteBody(4, 4, EMPTY, false),
                concat(rerouteBody(4, 4, EMPTY, false), recordedFix(REROUTE_DESTINATION)),
                sampleReroute(4, 6, EMPTY, false), sampleReroute(4, 4, EMPTY, true),
                sampleReroute(4, 4, message(2, integer(1, 1)), false)}) {
            check(NativeRouteRequest.parseReroute(unrelated, REROUTE_FIX, REROUTE_DESTINATION) == null);
        }
        check(NativeRouteRequest.parseReroute(reroute, REROUTE_DESTINATION, REROUTE_FIX) == null);
        check(NativeRouteRequest.parseReroute(reroute, REROUTE_FIX, Coordinates.wgs84(22.3, 114.2)) == null);
        int[] modes = {0, 3, 2};
        RoutePlan.Mode[] expected = {RoutePlan.Mode.DRIVING, RoutePlan.Mode.TRANSIT, RoutePlan.Mode.WALKING};
        for (int i = 0; i < modes.length; i++) {
            NativeRouteRequest route = NativeRouteRequest.parse(
                    request(2, modes[i], BEIJING_STATION, TIANANMEN, EMPTY, EMPTY));
            check(route != null && route.modes.equals(java.util.List.of(expected[i])) && !route.needsCurrentLocation());
            check(route.origin.latitude == 39.901434 && route.destination.longitude == 116.391247);
            check(Arrays.equals(route.originWaypoint, BEIJING_STATION));
        }
        NativeRouteRequest mixed = NativeRouteRequest.parse(sampleMixedRequest());
        check(mixed != null && mixed.modes.equals(java.util.List.of(expected)));
        check(mixed.tabModes.equals(java.util.List.of(0, 3, 2, 1)) && mixed.selectedTab == 0);
        check(NativeRouteRequest.parse(mixedRequest(1)).selectedTab == 1);
        check(NativeRouteRequest.parse(mixedRequest(2)) != null);
        check(NativeRouteRequest.parse(mixedRequest(3)) == null); // Bicycle selected in a mixed query.
        check(NativeRouteRequest.parse(mixedRequest(5)) == null);
        for (int context : new int[] {0, 3, 4, 5, 7, 12, 18, 23, 99}) reject(context, 0, BEIJING_STATION, EMPTY, EMPTY);
        for (int mode : new int[] {1, 4, 6, 9}) reject(2, mode, BEIJING_STATION, EMPTY, EMPTY);
        for (byte[] options : new byte[][] {message(2, integer(1, 1)), message(2, integer(2, 1)),
                integer(7, 1), message(23, integer(3, 12345))}) reject(2, 0, BEIJING_STATION, options, EMPTY);
        reject(2, 3, BEIJING_STATION, message(1, integer(3, 12345)), EMPTY);
        // The provider ETA is for immediate departure. Explicit depart/arrive times stay with Maps.
        for (int timeChoice : new int[]{1, 2}) {
            reject(2, 3, BEIJING_STATION, message(23, integer(1, timeChoice)), EMPTY);
        }
        reject(2, 3, BEIJING_STATION, message(23, integer(3, 12345)), EMPTY);
        byte[] firstTransitOption = message(14, integer(1, 2));
        byte[] secondTransitOption = message(14, integer(1, 1));
        check(NativeRouteRequest.parse(request(2, 3, BEIJING_STATION, TIANANMEN,
                message(1, firstTransitOption, secondTransitOption), EMPTY)) != null);
        reject(2, 3, BEIJING_STATION, message(1, secondTransitOption, firstTransitOption), EMPTY);
        reject(2, 2, BEIJING_STATION, message(68, integer(1, 1)), EMPTY);
        reject(2, 0, BEIJING_STATION, EMPTY, message(9, EMPTY));
        reject(2, 0, BEIJING_STATION, EMPTY, message(1, TIANANMEN));
        reject(2, 0, BEIJING_STATION, EMPTY, message(41, new byte[]{1}));
        reject(2, 0, point(22.3193, 114.1694), EMPTY, EMPTY);
        reject(2, 0, point(Double.NaN, 116), EMPTY, EMPTY);
        reject(2, 0, concat(BEIJING_STATION, BEIJING_STATION), EMPTY, EMPTY);
        reject(2, 0, integer(5, 0), EMPTY, EMPTY);
        reject(2, 0, integer(6, 4), EMPTY, EMPTY);
        check(NativeRouteRequest.parse(new byte[] {10, 50, 0}) == null);
        byte[] myLocation = concat(integer(5, 0), integer(6, 4));
        NativeRouteRequest current = NativeRouteRequest.parse(request(11, 0, myLocation, TIANANMEN, EMPTY, EMPTY));
        check(current != null && current.needsCurrentLocation() && current.origin == null);
        check(current.withCurrentLocation(null) == null);
        check(current.withCurrentLocation(Coordinates.wgs84(35.68, 139.76)) == null);
        check(current.withCurrentLocation(Coordinates.wgs84(39.901434, 116.421122)).origin.latitude == 39.901434);
        current = NativeRouteRequest.parse(request(2, 0, TIANANMEN, concat(myLocation, BEIJING_STATION), EMPTY, EMPTY));
        check(current != null && current.needsCurrentLocation());
        check(current.withCurrentLocation(Coordinates.wgs84(39.907316, 116.391247)) == null);
        check(current.withCurrentLocation(Coordinates.wgs84(39.901434, 116.421122)).destination.latitude == 39.901434);
        Coordinates start = Coordinates.wgs84(39.901434, 116.421122);
        Coordinates clicked = Coordinates.wgs84(39.907316, 116.391247);
        Coordinates road = start.toGcj02();
        NativeRouteRequest shifted = NativeRouteRequest.parse(sampleWalk(road, clicked, true));
        check(shifted.withCurrentLocation(road).origin.distanceMetersTo(start) < .001);
        check(shifted.withCurrentLocation(start) == null);
        check(shifted.withCurrentLocation(clicked.toGcj02()) == null);
        byte[] fixed = concat(myLocation, point(road.latitude, road.longitude));
        NativeRouteRequest reversed = NativeRouteRequest.parse(request(2, 2, TIANANMEN, fixed, EMPTY, EMPTY));
        check(reversed.withCurrentLocation(road).destination.distanceMetersTo(start) < .001);
        check(reversed.withCurrentLocation(road).origin.distanceMetersTo(clicked) < .001);
        byte[] cached = samplePlacePrefetch();
        check(NativeRouteRequest.parse(cached) == null);
        check(matchesPlacePrefetch(cached, start, clicked));
        check(!matchesPlacePrefetch(cached, null, clicked));
        check(!matchesPlacePrefetch(cached, Coordinates.wgs84(22.3193, 114.1694), clicked));
        check(!matchesPlacePrefetch(cached, start, start));
        check(!matchesPlacePrefetch(request(3, 3, TIANANMEN, myLocation, EMPTY, EMPTY), start, clicked));
        check(!matchesPlacePrefetch(request(2, 3, myLocation, TIANANMEN, EMPTY, EMPTY), start, clicked));
        check(!matchesPlacePrefetch(request(3, 3, myLocation, TIANANMEN,
                message(23, integer(3, 12345)), EMPTY), start, clicked));
        System.out.println("OK route-request");
    }
}
