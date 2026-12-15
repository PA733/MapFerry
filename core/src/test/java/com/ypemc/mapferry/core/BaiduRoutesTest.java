package com.ypemc.mapferry.core;

import java.io.IOException;
import java.net.URL;
import java.util.List;
import java.util.Locale;

public final class BaiduRoutesTest {
    // Fixed Beijing landmarks; fixtures describe synthetic geometry between them.
    private static final Coordinates ORIGIN = Coordinates.gcj02(39.908, 116.397);
    private static final Coordinates DESTINATION = Coordinates.gcj02(39.904, 116.427);
    private static final String FIRST = "116.397,39.908;116.408,39.907";
    private static final String SECOND = "116.408,39.907;116.427,39.904";
    private static final String WALK = """
            {"instructions":"步行至<b>车站</b>","duration":88,"distance":320,"path":"%s","vehicle_info":{"type":5}}""".formatted(FIRST);
    private static final String RIDE = """
            {"instructions":"乘坐1号线","duration":340,"distance":2680,"path":"%s","vehicle_info":{"type":3,
             "detail":{"name":"1号线(环球度假区方向)","type":1,"line_color":"#BF1A31","stop_num":2,
                       "on_station":"天安门东","off_station":"东单"}}}""".formatted(SECOND);

    static void run() throws Exception {
        roadRoutes();
        walkingGuidance();
        navigationRoutes();
        transitGroups();
        transitArrivalTime();
        noResultAndErrors();
    }

    private static void roadRoutes() throws Exception {
        String drive = route("{\"road_name\":\"长安街\",\"distance\":1400,\"direction\":3,\"path\":\"" + FIRST + "\"},"
                + "{\"road_name\":\"北京站街\",\"direction\":6,\"path\":\"" + SECOND + "\"}");
        String malformed = route("{\"path\":\"39.908,116.397;39.907,116.408\"}");
        List<RoutePlan> plans = plan(RoutePlan.Mode.DRIVING, result("", malformed + "," + drive), true);
        check(plans.size() == 1, "Incomplete alternative omitted");
        RoutePlan drivePlan = plans.get(0);
        check(drivePlan.provider == Provider.BAIDU && drivePlan.mode == RoutePlan.Mode.DRIVING
                && drivePlan.durationSeconds == 600 && drivePlan.distanceMeters == 3000, "Summary units");
        check(drivePlan.steps.size() == 2 && drivePlan.steps.get(0).instruction.equals("长安街"),
                "Ordered driving steps");
        check(drivePlan.steps.get(1).turn == RoutePlan.Turn.UNKNOWN,
                "Baidu Direction v2 headings are absolute bearings and do not identify a junction maneuver");
        check(drivePlan.steps.get(0).distanceMeters == 1400 && drivePlan.steps.get(1).distanceMeters == -1,
                "Reported and missing road distances");
        Coordinates point = drivePlan.steps.get(0).geometry.get(0);
        check(point.latitude == 39.908 && point.longitude == 116.397 && point.crs == Coordinates.Crs.GCJ02,
                "Baidu output CRS and axis order");
        check(drivePlan.steps.get(1).geometry.get(1).longitude == 116.427, "Final shape preserved");

        RoutePlan walking = plan(RoutePlan.Mode.WALKING, result("", route(WALK)), false).get(0);
        check(walking.steps.get(0).mode == RoutePlan.Mode.WALKING
                && walking.steps.get(0).distanceMeters == 320
                && walking.steps.get(0).instruction.equals("步行至车站"), "Walking instructions");
    }

    private static void walkingGuidance() throws Exception {
        String first = """
                {"instructions":"向正西方向出发,走120米,<b>左转</b>","turn_type_id":6,"direction":268,
                  "duration":125,"distance":123,"path":"%s"}
                """.formatted(FIRST);
        String last = """
                {"instructions":"走150米,到达<b>终点</b>","turn_type_id":0,"direction":172,
                 "duration":127,"distance":149,"path":"%s","stepDestinationLocation":{"lng":116.427,"lat":39.904}}
                """.formatted(SECOND);
        String route = "{\"destinationLocation\":{\"lng\":116.427,\"lat\":39.904},\"distance\":272,\"duration\":252,\"steps\":["
                + first + "," + last + "]}";
        RoutePlan walk = plan(RoutePlan.Mode.WALKING, result("", route), false).get(0);
        check(walk.arrivalConfirmed && walk.steps.get(0).durationSeconds == 125
                        && walk.steps.get(0).enteringInstruction.equals("向正西方向出发,走120米,左转")
                        && walk.steps.get(1).enteringInstruction.equals("左转") && walk.steps.get(1).turn == RoutePlan.Turn.LEFT,
                "walking turn_type_id and spoken instructions belong to the previous step's exit");
        RoutePlan mismatched = plan(RoutePlan.Mode.WALKING, result("", route.replace("\"lng\":116.427", "\"lng\":116.400")), false).get(0);
        check(!mismatched.arrivalConfirmed, "a different walking endpoint cannot confirm the last shape vertex");
        RoutePlan crossing = plan(RoutePlan.Mode.WALKING,
                result("", route.replace("左转", "右转过马路继续向前").replace("turn_type_id\":6", "turn_type_id\":11")), false).get(0);
        check(crossing.steps.get(1).enteringInstruction.equals("右转过马路继续向前")
                        && crossing.steps.get(1).turn == RoutePlan.Turn.RIGHT, "keep complete crossing instructions");
        RoutePlan diagonal = plan(RoutePlan.Mode.WALKING, result("", route
                .replace("向正西方向出发,走120米,<b>左转</b>", "<b>右前方直行</b>")
                .replace("turn_type_id\":6", "turn_type_id\":8")), false).get(0);
        check(diagonal.steps.get(1).turn == RoutePlan.Turn.SLIGHT_RIGHT
                        && diagonal.steps.get(1).enteringInstruction.equals("右前方直行"), "honor the explicit diagonal cue");
    }

    private static void navigationRoutes() throws Exception {
        String first = "{\"instruction\":\"从起点向东出发,行驶100米,调头\",\"distance\":100,\"duration\":20,\"path\":\"" + FIRST + "\"}";
        String last = "{\"instruction\":\"行驶200米,到达终点（在道路右侧）\",\"end_location\":{\"lng\":116.427,\"lat\":39.904},"
                + "\"distance\":200,\"duration\":60,\"path\":\"" + SECOND + "\"}";
        String drive = "{\"distance\":300,\"duration\":80,\"destination\":{\"lng\":116.427,\"lat\":39.904},\"steps\":["
                + first + "," + last + "]}";
        RoutePlanner planner = new RoutePlanner(url -> {
            check(url.getHost().equals("api.map.baidu.com") && url.getPath().equals("/api_navigate/v1/route_plan"),
                    "Explicit navigation uses Baidu standard driving route_plan");
            check(url.getQuery().contains("coord_type=wgs84&ret_coordtype=gcj02")
                    && url.getQuery().contains("alternatives=1&steps_info=1"), "Driving request options");
            verifySignature(url);
            return result("", drive + "," + drive.replace("到达终点", "接近终点") + ","
                    + drive.replace("\"end_location\":{\"lng\":116.427", "\"end_location\":{\"lng\":116.42"));
        });
        List<RoutePlan> alternatives = planner.planNavigation(Provider.BAIDU, RoutePlan.Mode.DRIVING,
                ORIGIN, DESTINATION, "fixture", "test-only", () -> true);
        check(alternatives.size() == 3 && alternatives.get(0).arrivalConfirmed && !alternatives.get(1).arrivalConfirmed
                && !alternatives.get(2).arrivalConfirmed, "Only an explicit, geometrically consistent arrival qualifies");
        RoutePlan.Step depart = alternatives.get(0).steps.get(0);
        RoutePlan.Step turn = alternatives.get(0).steps.get(1);
        check(depart.turn == RoutePlan.Turn.UNKNOWN && depart.enteringInstruction.equals("从起点向东出发")
                && depart.durationSeconds == 20, "Departure is separate from its eventual action");
        check(turn.turn == RoutePlan.Turn.U_TURN && turn.enteringInstruction.equals("调头") && turn.durationSeconds == 60,
                "Actual Baidu maneuver enters next road, unspecified U-turn side preserved");
        check(BaiduDrivingInstruction.entering("沿甲路行驶90米", "沿乙路行驶80米,右转", "乙路").equals("沿乙路行驶80米"),
                "Missing junction action uses current road movement without speaking a later turn");
        check(BaiduDrivingInstruction.entering("沿甲路行驶90米,上匝道", "沿乙路行驶80米", "乙路").equals("上匝道")
                && BaiduDrivingInstruction.turn("上匝道") == RoutePlan.Turn.UNKNOWN, "Ramp does not imply left or right");

        List<String> paths = new java.util.ArrayList<>();
        RoutePlanner denied = new RoutePlanner(url -> {
            paths.add(url.getPath());
            return paths.size() == 1 ? "{\"status\":210}" : result("", drive);
        });
        List<RoutePlan> preview = denied.planNavigation(Provider.BAIDU, RoutePlan.Mode.DRIVING,
                ORIGIN, DESTINATION, "fixture", null, () -> true);
        check(paths.equals(List.of("/api_navigate/v1/route_plan", "/direction/v2/driving"))
                && !preview.get(0).arrivalConfirmed, "Unauthorized endpoint falls back to ordinary preview");
        paths.clear();
        try {
            denied.rerouteDrive(Provider.BAIDU, ORIGIN, DESTINATION, "fixture", null, () -> true);
            throw new AssertionError("Unauthorized reroute");
        } catch (SearchException expected) {
            check(paths.equals(List.of("/api_navigate/v1/route_plan")), "Reroute cannot use a steps-only fallback");
        }
        paths.clear();
        try {
            denied.planNavigation(Provider.BAIDU, RoutePlan.Mode.DRIVING, ORIGIN, DESTINATION, "fixture", null,
                    () -> paths.isEmpty());
            throw new AssertionError("Cancelled retry");
        } catch (SearchException expected) {
            check(paths.size() == 1, "Recheck permission before fallback HTTP call");
        }
        for (String emptyReply : List.of(result("", ""), "{\"status\":7}")) {
            RoutePlanner noGuidance = new RoutePlanner(url -> {
                paths.add(url.getPath());
                return url.getPath().equals("/api_navigate/v1/route_plan") ? emptyReply : result("", drive);
            });
            paths.clear();
            preview = noGuidance.planNavigation(Provider.BAIDU, RoutePlan.Mode.DRIVING,
                    ORIGIN, DESTINATION, "fixture", null, () -> true);
            check(paths.equals(List.of("/api_navigate/v1/route_plan", "/direction/v2/driving"))
                    && preview.size() == 1 && !preview.get(0).arrivalConfirmed, "Empty guidance retains same-source preview");
            paths.clear();
            check(noGuidance.rerouteDrive(Provider.BAIDU, ORIGIN, DESTINATION, "fixture", null, () -> true).isEmpty()
                    && paths.equals(List.of("/api_navigate/v1/route_plan")), "Empty reroute returns to the host");
        }
        check(planner.rerouteDrive(Provider.BAIDU, ORIGIN, DESTINATION, "fixture", "test-only", () -> true)
                .get(0).arrivalConfirmed, "Successful reroute retains provider guidance");
    }

    private static void transitGroups() throws Exception {
        String local = result(cities("131", "131"), route("[" + WALK + "],[" + RIDE + ","
                + RIDE.replace("1号线", "2号线") + "]"));
        List<RoutePlan.Step> steps = plan(RoutePlan.Mode.TRANSIT, local, true).get(0).steps;
        check(steps.size() == 2 && steps.get(0).mode == RoutePlan.Mode.WALKING
                && steps.get(1).mode == RoutePlan.Mode.TRANSIT
                && steps.get(1).instruction.equals("乘坐1号线"), "Local alternative lines form one step");
        RoutePlan.Step metro = steps.get(1);
        check(steps.get(0).distanceMeters == 320 && metro.distanceMeters == 2680, "Transit leg distances");
        check(metro.lineName.equals("1号线") && metro.departureStop.equals("天安门东")
                && metro.arrivalStop.equals("东单") && steps.get(0).lineName.isEmpty(), "Metro boarding metadata");
        check(metro.vehicle == RoutePlan.Vehicle.METRO && metro.headsign.equals("环球度假区")
                && metro.lineColorRgb == 0xbf1a31 && metro.stopCount == 2 && metro.viaStops.isEmpty()
                && metro.lineCity.equals("北京市") && metro.lineId.isEmpty()
                && metro.durationSeconds == 340 && steps.get(0).durationSeconds == 88, "Metro style and step duration");
        String stop = "{\"stop_name\":\"中间站\",\"stop_location\":{\"lng\":116.408,\"lat\":39.907}}";
        String withStops = RIDE.replace("1号线(环球度假区方向)", "1号线")
                .replace("\"on_station\":", "\"direct_text\":\"环球度假区方向\",\"line_id\":\"example-line\","
                        + "\"stop_info\":[" + stop + "],\"on_station\":");
        RoutePlan.Step complete = plan(RoutePlan.Mode.TRANSIT, result(cities("131", "131"),
                route("[" + withStops + "]")), false).get(0).steps.get(0);
        check(complete.viaStops.size() == 1 && complete.viaStops.get(0).name.equals("中间站")
                && complete.viaStops.get(0).location.latitude == 39.907
                && complete.viaStops.get(0).location.longitude == 116.408
                && complete.viaStops.get(0).location.crs == Coordinates.Crs.GCJ02
                && complete.headsign.equals("环球度假区") && complete.lineId.equals("example-line"),
                "Baidu ordered intermediate stops, provider identity and direction");
        String fewerRows = withStops.replace("\"stop_num\":2", "\"stop_num\":3");
        RoutePlan.Step shortList = plan(RoutePlan.Mode.TRANSIT, result(cities("131", "131"),
                route("[" + fewerRows + "]")), false).get(0).steps.get(0);
        check(shortList.stopCount == 3 && shortList.viaStops.size() == 1
                && shortList.viaStops.get(0).location.latitude == 39.907, "keep a short ordered list");
        String sparse = withStops.replace("\"stop_num\":2", "\"stop_num\":6").replace(stop,
                stop + ",{\"stop_name\":\"东桥\"},null," + stop.replace("39.907", "999")
                        + ",{\"stop_location\":{\"lng\":116.42,\"lat\":39.905}}");
        RoutePlan.Step partial = plan(RoutePlan.Mode.TRANSIT, result(cities("131", "131"),
                route("[" + sparse + "]")), false).get(0).steps.get(0);
        List<RoutePlan.Stop> via = partial.viaStops;
        check(partial.stopCount == 6 && via.size() == 5 && via.get(0).location.longitude == 116.408
                && via.get(4).name.isEmpty() && via.get(4).location.latitude == 39.905
                && via.get(1).name.equals("东桥") && via.get(2).name.isEmpty() && via.get(3).name.equals("中间站")
                && via.subList(1, 4).stream().allMatch(item -> item.location == null),
                "missing coordinates preserve station positions, names and other coordinates");
        String bus = RIDE.replace("1号线(环球度假区方向)", "示例公交(支线)").replace("\"type\":1,", "\"type\":0,")
                .replace("#BF1A31", "not a color");
        RoutePlan.Step uncolored = plan(RoutePlan.Mode.TRANSIT, result(cities("131","131"), route("[" + bus + "]")), false)
                .get(0).steps.get(0);
        check(uncolored.vehicle == RoutePlan.Vehicle.BUS && uncolored.lineColorRgb == -1
                && uncolored.headsign.isEmpty() && uncolored.lineName.equals("示例公交(支线)"),
                "invalid style and non-direction suffix preserve bus line");

        String train = """
                {"instructions":"乘坐城际列车","path":"%s","vehicle_info":{"type":1,
                 "detail":{"name":"城际列车","departure_station":"北京南","arrive_station":null,
                           "end_info":{"end_name":"天津"}}}}""".formatted(SECOND);
        String intercity = result(cities("131", "332"), route("[" + WALK + "," + train + "]"));
        steps = plan(RoutePlan.Mode.TRANSIT, intercity, false).get(0).steps;
        check(steps.size() == 2 && steps.get(0).mode == RoutePlan.Mode.WALKING
                && steps.get(1).mode == RoutePlan.Mode.TRANSIT, "Intercity substeps are sequential");
        check(steps.get(1).lineName.equals("城际列车") && steps.get(1).departureStop.equals("北京南")
                && steps.get(1).arrivalStop.equals("天津") && steps.get(1).vehicle == RoutePlan.Vehicle.TRAIN
                && steps.get(1).lineCity.isEmpty(),
                "Intercity station fields and nested fallback");
    }

    private static void transitArrivalTime() throws Exception {
        String ride = RIDE.replace("\"line_color\"", "\"first_time\":\"06:00\",\"last_time\":\"23:30\",\"line_color\"");
        String unspecified = route("[" + ride + "]");
        String dated = unspecified.replace("\"steps\":", "\"arrive_time\":\"2026-12-10 01:16:30\",\"steps\":");
        String invalid = dated.replace("2026-12-10", "2026-02-31");
        String response = result(cities("131", "131"), dated + "," + unspecified + "," + invalid);
        List<RoutePlan> preview = plan(RoutePlan.Mode.TRANSIT, response, true);
        check(preview.get(0).estimatedArrivalEpochSeconds == 0, "Ordinary preview does not claim guidance");
        RoutePlanner planner = new RoutePlanner(url -> {
            var params = PlaceSearchTest.params(url);
            check(!params.containsKey("departure_date") && !params.containsKey("departure_time"),
                    "Use Baidu's current local service and its own predicted arrival");
            verifySignature(url);
            return response;
        });
        List<RoutePlan> routes = planner.planNavigation(Provider.BAIDU, RoutePlan.Mode.TRANSIT,
                ORIGIN, DESTINATION, "fixture", "test-only", () -> true);
        long expected = java.time.Instant.parse("2026-12-09T17:16:30Z").getEpochSecond();
        check(routes.size() == 3 && routes.get(0).estimatedArrivalEpochSeconds == expected
                && routes.get(1).estimatedArrivalEpochSeconds == 0 && routes.get(2).estimatedArrivalEpochSeconds == 0,
                "Exact mainland route arrival; missing or invalid time never falls back to the line's service hours");
        RoutePlanner intercity = new RoutePlanner(url -> result(cities("131", "332"), dated));
        check(intercity.planNavigation(Provider.BAIDU, RoutePlan.Mode.TRANSIT, ORIGIN, DESTINATION,
                "fixture", "", () -> true).get(0).estimatedArrivalEpochSeconds == 0,
                "Default intercity trips may depart tomorrow");
    }

    private static void noResultAndErrors() throws Exception {
        for (RoutePlan.Mode mode : RoutePlan.Mode.values()) {
            String code = switch (mode) { case DRIVING -> "7"; case TRANSIT -> "1001"; case WALKING -> "2001"; };
            check(plan(mode, "{\"status\":" + code + "}", false).isEmpty(), "No-route code");
        }
        for (String invalid : List.of("{\"status\":210,\"message\":\"sensitive\"}",
                result("", route("{\"path\":\"invalid\"}")))) {
            try {
                plan(RoutePlan.Mode.DRIVING, invalid, true);
                throw new AssertionError("Unusable response accepted");
            } catch (SearchException expected) {
                check(!expected.getMessage().contains("sensitive"), "Remote diagnostic stays private");
            }
        }
    }

    private static List<RoutePlan> plan(RoutePlan.Mode mode, String response, boolean signed) throws Exception {
        PlaceSearch client = new PlaceSearch(url -> {
            check(url.getPath().equals("/direction/v2/" + mode.name().toLowerCase(Locale.ROOT)),
                    "Expected mode endpoint");
            check(url.getProtocol().equals("https") && url.getHost().equals("api.map.baidu.com"),
                    "Baidu HTTPS request");
            check(url.getQuery().contains("origin=39.908000%2C116.397000&destination=39.904000%2C116.427000")
                    && url.getQuery().contains("coord_type=gcj02&ret_coordtype=gcj02"), "Request CRS and axes");
            if (mode == RoutePlan.Mode.DRIVING) check(url.getQuery().contains("steps_info=1"), "Shape requested");
            if (signed) verifySignature(url);
            else check(!url.getQuery().contains("sn=") && !url.getQuery().contains("timestamp="),
                    "Unsigned request");
            return response;
        });
        return BaiduRoutes.plan(client, mode, ORIGIN, DESTINATION, "fixture", signed ? "test-only" : "");
    }

    private static void verifySignature(URL url) throws IOException {
        String request = url.getFile();
        int end = request.indexOf("&sn=");
        check(end > 0, "Signed request");
        String target = request.substring(0, end);
        check(target.matches(".*&timestamp=[0-9]{10}$") && !target.contains("test-only")
                && request.substring(end + 4).equals(PlaceSearch.baiduSignature(target, "test-only")),
                "Signature covers exact timestamp and encoded query");
    }

    private static String cities(String originCity, String destinationCity) {
        return "\"origin\":{\"city_name\":\"北京市\",\"city_id\":\"" + originCity + "\"},"
                + "\"destination\":{\"city_name\":\"" + (originCity.equals(destinationCity) ? "北京市" : "天津市")
                + "\",\"city_id\":\"" + destinationCity + "\"},";
    }

    private static String result(String endpoints, String routes) {
        return "{\"status\":0,\"result\":{" + endpoints + "\"routes\":[" + routes + "]}}";
    }

    private static String route(String steps) {
        return "{\"distance\":3000,\"duration\":600,\"steps\":[" + steps + "]}";
    }

    private static void check(boolean ok, String description) {
        if (!ok) throw new AssertionError(description);
    }
}
