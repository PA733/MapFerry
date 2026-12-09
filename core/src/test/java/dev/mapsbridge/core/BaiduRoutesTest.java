package dev.mapsbridge.core;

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
        transitGroups();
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
