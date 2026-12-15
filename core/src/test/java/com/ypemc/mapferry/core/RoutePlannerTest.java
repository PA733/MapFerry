package com.ypemc.mapferry.core;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

final class RoutePlannerTest {
    // Fixed public landmarks Beijing Railway Station and Tiananmen.
    private static final Coordinates STATION = Coordinates.gcj02(39.902830, 116.427354);
    private static final Coordinates GATE = Coordinates.gcj02(39.908717, 116.397488);

    static void run() throws Exception {
        AmapRoutesTest.run();
        BaiduRoutesTest.run();
        TransitLineIdentityTest.run();
        checkEndpointPolicy();
        checkGeographicInput();
        checkWireError();
        checkGeometry();
        System.out.println("RoutePlannerTest passed (AMap and Baidu)");
    }

    private static void checkEndpointPolicy() throws IOException {
        RoutePlanner planner = new RoutePlanner(url -> { throw new AssertionError("Unexpected HTTP request"); });
        for (Coordinates outside : Arrays.asList(Coordinates.wgs84(35.68, 139.76),
                Coordinates.wgs84(22.28, 114.16), null)) {
            for (RoutePlan.Mode mode : RoutePlan.Mode.values()) {
                try {
                    planner.plan(Provider.AMAP, mode, GATE, outside, "test", null);
                    throw new AssertionError("Accepted overseas destination");
                } catch (IllegalArgumentException expected) {
                    check(expected.getMessage().contains("终点"));
                }
                try {
                    planner.plan(Provider.BAIDU, mode, outside, STATION, "test", null);
                    throw new AssertionError("Accepted overseas origin");
                } catch (IllegalArgumentException expected) {
                    check(expected.getMessage().contains("起点"));
                }
            }
        }
        check(RoutePlanner.isMainlandEndpoint(STATION));
        check(RoutePlanner.isMainlandEndpoint(GATE.toWgs84()));
    }

    private static void checkGeographicInput() throws Exception {
        RoutePlanner planner = new RoutePlanner(url -> {
            String location = PlaceSearchTest.params(url).get("origin");
            check("116.403672,39.910634".equals(location));
            return "{\"status\":\"1\",\"count\":\"0\"}";
        });
        Coordinates wgs = Coordinates.wgs84(39.909230, 116.397428);
        check(planner.plan(Provider.AMAP, RoutePlan.Mode.WALKING, wgs, STATION, "test", null).isEmpty());
    }

    private static void checkWireError() throws IOException {
        RoutePlanner planner = new RoutePlanner(url -> { throw new IOException(url.toString()); });
        try {
            planner.plan(Provider.BAIDU, RoutePlan.Mode.DRIVING, STATION, GATE, "fixture", "fixture");
            throw new AssertionError("Expected network error");
        } catch (SearchException expected) {
            check(expected.providerCode == 0 && !expected.getMessage().contains("fixture")
                    && !expected.getMessage().contains("http"));
        }
        RoutePlanner limit = new RoutePlanner(url -> "{\"status\":\"0\",\"infocode\":\"20803\",\"info\":\"private\"}");
        try {
            limit.planPreview(Provider.AMAP, RoutePlan.Mode.WALKING, STATION, GATE, "fixture", "", () -> true, false, true);
            throw new AssertionError("Expected walking range error");
        } catch (SearchException expected) {
            check(expected.providerCode == 20803 && !expected.getMessage().contains("private"));
        }
        RoutePlanner emptyTransit = new RoutePlanner(url -> "{\"status\":1001}");
        check(emptyTransit.plan(Provider.BAIDU, RoutePlan.Mode.TRANSIT, STATION, GATE, "fixture", "").isEmpty());
        try {
            emptyTransit.planPreview(Provider.BAIDU, RoutePlan.Mode.TRANSIT, STATION, GATE, "fixture", "", () -> true, false, true);
            throw new AssertionError("Expected explicit transit no-route code");
        } catch (SearchException expected) {
            check(expected.providerCode == 1001);
        }
    }

    private static void checkGeometry() {
        List<Coordinates> points = RoutePlanner.polyline("116.40,39.90;116.40,39.90;116.41,39.91");
        RoutePlan.Step step = new RoutePlan.Step(RoutePlan.Mode.WALKING, "", points);
        check(step.geometry.size() == 2);
        check(step.geometry.get(0).latitude == 39.90 && step.geometry.get(1).longitude == 116.41);
        Coordinates a = Coordinates.gcj02(39.90, 116.40);
        Coordinates b = Coordinates.gcj02(39.91, 116.40);
        Coordinates c = Coordinates.gcj02(39.91, 116.41);
        List<Coordinates> bend = List.of(a, b, c);
        RoutePlan.Step missing = new RoutePlan.Step(RoutePlan.Mode.DRIVING, "", bend);
        int alongShape = (int) Math.round(a.distanceMetersTo(b) + b.distanceMetersTo(c));
        check(missing.distanceMeters == -1 && missing.displayDistanceMeters() == alongShape);
        check(alongShape > a.distanceMetersTo(c));
        for (int supplied : List.of(0, 2471)) {
            RoutePlan.Step measured = new RoutePlan.Step(RoutePlan.Mode.WALKING, "", bend, supplied);
            check(measured.distanceMeters == supplied && measured.displayDistanceMeters() == supplied);
        }
        for (String invalid : List.of("116.40/39.90", "NaN,39.90", "39.90,116.40")) {
            try {
                RoutePlanner.polyline(invalid);
                throw new AssertionError("Accepted invalid shape");
            } catch (IllegalArgumentException expected) {
                // The provider parser discards incomplete alternatives.
            }
        }
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
