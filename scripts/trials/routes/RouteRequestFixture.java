package cn.mapsbridge.hook;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.RoutePlan;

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
        byte[] selection = message(17, integer(1, 6), message(13, tabs.toByteArray(), integer(3, active)));
        return requestWithOptions(purpose, origin, destination, selection, EMPTY);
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

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static void reject(int context, int mode, byte[] start, byte[] options, byte[] extra) {
        check(NativeRouteRequest.parse(request(context, mode, start, TIANANMEN, options, extra)) == null);
    }

    public static void main(String[] args) {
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
        byte[] cached = samplePlacePrefetch();
        check(NativeRouteRequest.parse(cached) == null);
        check(NativeRouteRequest.matchesPlacePrefetch(cached, start, clicked));
        check(!NativeRouteRequest.matchesPlacePrefetch(cached, null, clicked));
        check(!NativeRouteRequest.matchesPlacePrefetch(cached, Coordinates.wgs84(22.3193, 114.1694), clicked));
        check(!NativeRouteRequest.matchesPlacePrefetch(cached, start, start));
        check(!NativeRouteRequest.matchesPlacePrefetch(request(3, 3, TIANANMEN, myLocation, EMPTY, EMPTY), start, clicked));
        check(!NativeRouteRequest.matchesPlacePrefetch(request(2, 3, myLocation, TIANANMEN, EMPTY, EMPTY), start, clicked));
        check(!NativeRouteRequest.matchesPlacePrefetch(request(3, 3, myLocation, TIANANMEN,
                message(23, integer(3, 12345)), EMPTY), start, clicked));
        System.out.println("OK route-request");
    }
}
