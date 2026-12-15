package com.ypemc.mapferry.core;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class AmapRoutesTest {
    private static final Coordinates ORIGIN = Coordinates.gcj02(39.902830, 116.427354);
    private static final Coordinates DESTINATION = Coordinates.gcj02(39.135140, 117.210735);
    private static final String WALK = """
            {"instruction":"步行至车站","distance":"103","polyline":{"polyline":"116.427354,39.902830;116.428,39.901"}}""";
    private static final String LINE = """
            {"name":"示例线路","distance":11897,"departure_stop":{"name":"甲站"},"arrival_stop":{"name":"乙站"},
             "polyline":{"polyline":"116.428,39.901;117.210735,39.135140"}}""";

    static void run() throws Exception {
        for (RoutePlan.Mode mode : List.of(RoutePlan.Mode.DRIVING, RoutePlan.Mode.WALKING)) {
            roadRoutes(mode);
        }
        drivingTurns();
        drivingArrival();
        walkingGuidance();
        transit();
        partialStations();
        transitArrivalEstimate();
        lineAppearance();
        transferPointNotes();
        shortTransferAlternatives();
        stationBlockDistances();
        cancelledTransit();
        responseErrors();
        diagnosticOutcomes();
    }

    private static void roadRoutes(RoutePlan.Mode mode) throws Exception {
        RoutePlanner planner = new RoutePlanner(url -> {
            Map<String, String> params = PlaceSearchTest.params(url);
            String path = mode == RoutePlan.Mode.DRIVING ? "driving" : "walking";
            check(("https://restapi.amap.com/v5/direction/" + path).equals(
                    url.getProtocol() + "://" + url.getHost() + url.getPath()), "AMap route endpoint");
            check("116.427354,39.902830".equals(params.get("origin")) &&
                    "117.210735,39.135140".equals(params.get("destination")), "GCJ longitude/latitude endpoints");
            check("cost,polyline,navi".equals(params.get("show_fields")), "AMap road geometry, durations and maneuvers");
            check("fixture &+".equals(params.get("key")), "key is encoded");
            return """
                    {"status":"1","route":{"paths":[
                      {"distance":"10","cost":{"duration":"3"},"steps":[{"polyline":"116.0,39.9"}]},
                      {"distance":"300","cost":{"duration":"35"},"steps":[
                       {"instruction":"直行","step_distance":"300","distance":"999","polyline":"116.427354,39.902830;116.428,39.901"},
                       {"instruction":"左转","step_distance":"0","polyline":"116.428,39.901;116.432,39.901"},
                       {"instruction":"到达目的地","step_distance":"0","polyline":"116.432,39.901"}]}]}}
                    """;
        });
        List<RoutePlan> plans = planner.plan(Provider.AMAP, mode, ORIGIN, DESTINATION, "fixture &+", null);
        check(plans.size() == 1, "only complete alternative is shown");
        RoutePlan route = plans.get(0);
        check(route.distanceMeters == 300 && route.durationSeconds == 35, "units");
        check(route.mode == mode && route.provider == Provider.AMAP && route.steps.size() == 2, "step boundaries");
        Coordinates point = route.steps.get(0).geometry.get(0);
        check(point.crs == Coordinates.Crs.GCJ02 && point.longitude == ORIGIN.longitude
                && point.latitude == ORIGIN.latitude, "shape CRS/order");
        check("左转".equals(route.steps.get(1).instruction), "second step label");
        check(route.steps.get(0).distanceMeters == 300 && route.steps.get(1).distanceMeters == 0,
                "prefer step_distance and keep zero distance with usable geometry");
    }

    private static void drivingTurns() throws Exception {
        String trip = """
                {"distance":400,"cost":{"duration":120},"steps":[
                  {"instruction":"沿甲路行驶后右转","navi":{"action":"右转"},"polyline":"116.4,39.9;116.401,39.9"},
                  {"instruction":"沿乙路行驶后左转","navi":{"action":"左转"},"polyline":"116.401,39.9;116.401,39.899"},
                  {"navi":{"action":"减速行驶"},"polyline":"116.401,39.899;116.402,39.899"},
                  {"navi":{"action":"左转调头"},"polyline":"116.402,39.899;116.403,39.899"},
                  {"navi":{"action":"左转"},"polyline":"116.403,39.89917;116.402,39.89917"},
                  {"step_distance":"0"},
                  {"navi":{"action":"右转"},"polyline":"116.402,39.89917;116.402,39.900"},
                  {"step_distance":"0","polyline":"116.402,39.900"},
                  {"navi":{"assistant_action":"进入主路"},"polyline":"116.402,39.900;116.403,39.900"},
                  {"polyline":"116.403,39.900;116.404,39.900"}]}""";
        RoutePlanner planner = new RoutePlanner(url -> "{\"status\":\"1\",\"route\":{\"paths\":[" + trip + "," + trip + "]}}");
        for (RoutePlan plan : planner.plan(Provider.AMAP, RoutePlan.Mode.DRIVING, ORIGIN, DESTINATION, "fixture", null)) {
            List<RoutePlan.Turn> turns = plan.steps.stream().map(step -> step.turn).toList();
            check(turns.equals(List.of(RoutePlan.Turn.UNKNOWN, RoutePlan.Turn.RIGHT, RoutePlan.Turn.LEFT,
                            RoutePlan.Turn.UNKNOWN, RoutePlan.Turn.U_TURN_LEFT, RoutePlan.Turn.UNKNOWN,
                            RoutePlan.Turn.UNKNOWN, RoutePlan.Turn.UNKNOWN)),
                    "retain end-of-step U-turn across divided carriageways; clear actions across skipped rows");
            check(plan.steps.get(1).instruction.equals("沿乙路行驶后左转"), "retain original step wording");
        }
    }

    private static String city(String cityCode, String adcode) {
        return "{\"status\":\"1\",\"regeocode\":{\"addressComponent\":{\"citycode\":\"" + cityCode
                + "\",\"adcode\":\"" + adcode + "\"}}}";
    }

    private static void drivingArrival() throws Exception {
        String marked = """
                {"polyline":"116.4,39.9;116.401,39.9","navi":{"action":"","assistant_action":"到达目的地"}}""";
        String plain = """
                {"polyline":"116.401,39.9;116.402,39.9","instruction":"到达目的地"}""";
        String marker = """
                {"step_distance":"0","navi":{"assistant_action":"到达目的地"}}""";
        String locatedMarker = """
                {"step_distance":"0","polyline":"116.402,39.9","navi":{"assistant_action":"到达目的地"}}""";
        RoutePlan.Mode drive = RoutePlan.Mode.DRIVING;
        check(roadPlan(drive, plain, marked).arrivalConfirmed, "terminal movement explicitly confirms arrival");
        check(!roadPlan(drive, marked, plain).arrivalConfirmed, "earlier marker and natural language are insufficient");
        check(!roadPlan(drive, marked.replace("assistant_action", "other")).arrivalConfirmed, "missing arrival field");
        check(!roadPlan(drive, marked.replace("到达目的地", "到达途经地")).arrivalConfirmed, "a via point is not a destination");
        check(roadPlan(RoutePlan.Mode.WALKING, marked).arrivalConfirmed, "walking assistant_action identifies the destination");
        check(roadPlan(drive, plain, marker).arrivalConfirmed, "explicit final zero-length marker without shape");
        RoutePlan located = roadPlan(drive, plain, locatedMarker);
        check(located.arrivalConfirmed && located.steps.size() == 1, "zero-length marker at the last vertex");
        check(!roadPlan(drive, plain, locatedMarker.replace("116.402", "116.42")).arrivalConfirmed,
                "marker at a different location cannot confirm arrival");
        check(!roadPlan(drive, plain, marker, plain).arrivalConfirmed, "a marker before more movement is not final");
    }

    private static void walkingGuidance() throws Exception {
        String first = """
                {"step_distance":23,"cost":{"duration":18},"instruction":"向南步行23米向右前方行走",
                 "navi":{"action":"向右前方行走"},"polyline":"116.4,39.9;116.401,39.9"}
                """;
        String second = """
                {"step_distance":18,"cost":{"duration":14},"instruction":"沿步道向西步行18米到达目的地",
                 "navi":{"assistant_action":"到达目的地"},"polyline":"116.401,39.9;116.402,39.9"}
                """;
        RoutePlan walk = roadPlan(RoutePlan.Mode.WALKING, first, second);
        check(walk.arrivalConfirmed && walk.steps.get(0).durationSeconds == 18
                        && walk.steps.get(1).turn == RoutePlan.Turn.SLIGHT_RIGHT
                        && walk.steps.get(1).enteringInstruction.equals("向右前方行走")
                        && walk.steps.get(0).enteringInstruction.equals(walk.steps.get(0).instruction),
                "AMap delivers the preceding walking action at entry, preserves start words and times");
        RoutePlan crossing = roadPlan(RoutePlan.Mode.WALKING, first.replace("向右前方行走", "通过人行横道"), second);
        check(crossing.steps.get(1).turn == RoutePlan.Turn.UNKNOWN
                        && crossing.steps.get(1).enteringInstruction.equals("通过人行横道"),
                "keep a pedestrian crossing even without a directional icon");
    }

    private static RoutePlan roadPlan(RoutePlan.Mode mode, String... steps) throws Exception {
        String body = "{\"status\":\"1\",\"route\":{\"paths\":[{\"distance\":300,\"cost\":{\"duration\":80},\"steps\":["
                + String.join(",", steps) + "]}]}}";
        return new RoutePlanner(url -> body).plan(Provider.AMAP, mode, ORIGIN, DESTINATION, "fixture", null).get(0);
    }

    private static void transit() throws Exception {
        List<String> locations = new ArrayList<>();
        RoutePlanner planner = new RoutePlanner(url -> {
            Map<String, String> params = PlaceSearchTest.params(url);
            if ("/v3/geocode/regeo".equals(url.getPath())) {
                locations.add(params.get("location"));
                return locations.size() == 1 ? city("010", "110101") : city("022", "120102");
            }
            check("/v5/direction/transit/integrated".equals(url.getPath()), "transit endpoint");
            check(locations.equals(List.of("116.427354,39.902830", "117.210735,39.135140")),
                    "both endpoint cities resolved");
            check("010".equals(params.get("city1")) && "022".equals(params.get("city2")),
                    "use corresponding city codes including leading zeros");
            return "{\"status\":\"1\",\"route\":{\"transits\":[{\"distance\":\"12000\",\"cost\":{\"duration\":\"1800\"},"
                    + "\"segments\":[{\"walking\":{\"steps\":[" + WALK + "]},\"bus\":{\"buslines\":[" + LINE + "," + LINE
                    + "]},\"railway\":[],\"taxi\":{}}]}]}}";
        });
        RoutePlan route = planner.plan(Provider.AMAP, RoutePlan.Mode.TRANSIT, ORIGIN, DESTINATION, "fixture", null).get(0);
        check(route.mode == RoutePlan.Mode.TRANSIT && route.durationSeconds == 1800, "transit summary");
        check(route.steps.size() == 2 && route.steps.get(0).mode == RoutePlan.Mode.WALKING, "walk then ride");
        RoutePlan.Step ride = route.steps.get(1);
        check(ride.mode == RoutePlan.Mode.TRANSIT && "示例线路 甲站 → 乙站".equals(ride.instruction),
                "chosen line and stops");
        check("示例线路".equals(ride.lineName) && "甲站".equals(ride.departureStop)
                && "乙站".equals(ride.arrivalStop), "structured transit fields");
        check(route.steps.get(0).distanceMeters == 103 && ride.distanceMeters == 11897,
                "walking access and bus ride use their own distance");
    }

    private static void partialStations() throws Exception {
        String line = LINE.replace("\"distance\":11897", """
                "distance":11897,"via_num":7,"via_stops":[
                 {"name":"甲桥","location":"116.45,39.92"},
                 {"name":"乙桥","location":[]},null,
                 {"name":"丙桥","location":"116.5,999"},
                 {"name":"丁桥","location":"116.4,39.8;116.5,39.9"},
                 {"location":"116.8,39.56"}]""");
        RoutePlanner planner = new RoutePlanner(url -> {
            if (url.getPath().equals("/v3/geocode/regeo")) return city("010", "110101");
            return "{\"status\":\"1\",\"route\":{\"transits\":[{\"distance\":11897,\"cost\":{\"duration\":900},"
                    + "\"segments\":[{\"bus\":{\"buslines\":[" + line + "]}}]}]}}";
        });
        RoutePlan.Step ride = planner.plan(Provider.AMAP, RoutePlan.Mode.TRANSIT, ORIGIN, DESTINATION, "fixture", null)
                .get(0).steps.get(0);
        List<RoutePlan.Stop> via = ride.viaStops;
        check(ride.stopCount == 8 && via.size() == 6, "independent counts and ordered partial rows");
        check(via.get(0).location.longitude == 116.45 && via.get(5).location.latitude == 39.56
                && via.get(5).name.isEmpty(), "valid endpoints of gap retained even without name");
        check(via.get(1).name.equals("乙桥") && via.get(2).name.isEmpty() && via.get(3).name.equals("丙桥")
                && via.get(4).name.equals("丁桥") && via.subList(1, 5).stream().allMatch(stop -> stop.location == null),
                "each absent, malformed or multi-point station is independent");
    }

    private static void transitArrivalEstimate() throws Exception {
        List<Long> departures = new ArrayList<>();
        RoutePlanner planner = new RoutePlanner(url -> {
            if (url.getPath().endsWith("/regeo")) return city("010", "110101");
            Map<String, String> params = PlaceSearchTest.params(url);
            if (params.containsKey("date")) {
                LocalTime time = LocalTime.parse(params.get("time").replace('-', ':'));
                departures.add(LocalDate.parse(params.get("date")).atTime(time).toEpochSecond(ZoneOffset.ofHours(8)));
            }
            String open = "{\"distance\":12000,\"cost\":{\"duration\":1800},"
                    + "\"segments\":[{\"bus\":{\"buslines\":[" + LINE + "]}}]}";
            String closed = open.replace("\"departure_stop\"", "\"bustimetag\":\"2\",\"departure_stop\"");
            return "{\"status\":\"1\",\"route\":{\"transits\":[" + open + "," + closed + "]}}";
        });
        RoutePlan preview = planner.plan(Provider.AMAP, RoutePlan.Mode.TRANSIT, ORIGIN, DESTINATION, "fixture", null).get(0);
        check(preview.estimatedArrivalEpochSeconds == 0 && departures.isEmpty(), "Preview keeps ordinary query");
        List<RoutePlan> guided = planner.planNavigation(Provider.AMAP, RoutePlan.Mode.TRANSIT,
                ORIGIN, DESTINATION, "fixture", null, () -> true);
        check(departures.size() == 1 && guided.get(0).estimatedArrivalEpochSeconds == departures.get(0) + 1800,
                "Transit ETA uses the same mainland departure minute as the provider and its total duration");
        check(guided.get(1).estimatedArrivalEpochSeconds == 0 && !guided.get(1).steps.isEmpty(),
                "A returned line marked out of service remains a preview");
    }

    private static void transferPointNotes() throws Exception {
        String entry = """
                {"instruction":"进入车站","step_distance":12,"polyline":"116.4,39.9;116.4,39.9"}""";
        String corridor = """
                {"instruction":"穿过通道","step_distance":80,"polyline":{"polyline":"116.4,39.9;116.401,39.9"}}""";
        String exit = """
                {"instruction":"前往站台","distance":7,"polyline":"116.401,39.9"}""";
        // Unconnected zero-length arrivals used to be skipped, including after the last movement.
        String optional = "{\"step_distance\":0,\"polyline\":\"117,39\"}";
        String valid = transferAlternative(optional + "," + entry + "," + corridor + "," + exit + "," + optional);
        String unconnected = transferAlternative(entry.replace("116.4,", "117.4,") + "," + corridor);
        String malformed = transferAlternative(entry.replace("116.4,", "invalid,") + "," + corridor);
        String solePoint = transferAlternative(entry);
        String body = "{\"status\":\"1\",\"route\":{\"transits\":[" + unconnected + "," + malformed + ","
                + solePoint + "," + valid + "]}}";
        RoutePlanner planner = new RoutePlanner(url ->
                url.getPath().equals("/v3/geocode/regeo") ? city("010", "110101") : body);
        List<RoutePlan> plans = planner.plan(Provider.AMAP, RoutePlan.Mode.TRANSIT, ORIGIN, DESTINATION, "fixture", null);
        check(plans.size() == 1, "keep only a connected point annotation");
        RoutePlan route = plans.get(0);
        check(route.steps.size() == 2 && route.distanceMeters == 12000 && route.durationSeconds == 1800,
                "keep transit summary and ride");
        RoutePlan.Step access = route.steps.get(0);
        check(access.geometry.size() == 2 && access.geometry.get(0).longitude == 116.4
                        && access.geometry.get(1).longitude == 116.401, "keep the original transfer shape");
        check("进入车站，穿过通道，前往站台".equals(access.instruction)
                        && access.distanceMeters == 99, "preserve maneuver order and reported distances");
    }

    private static void shortTransferAlternatives() throws Exception {
        String point = """
                {"step_distance":1,"duration":2,"instruction":"换乘","polyline":"116.4,39.9;116.4,39.9"}""";
        String valid = transferAlternative(point).replace("\"walking\":{", "\"walking\":{\"distance\":1,\"cost\":{\"duration\":5},");
        List<String> rows = new ArrayList<>();
        rows.add(transferAlternative(point.replace("step_distance", "missing_distance")));
        rows.add(transferAlternative(point.replace("distance\":1", "distance\":3")));
        rows.add(valid.replace("\"distance\":1,", "\"distance\":100,"));
        rows.add(transferAlternative(point + "," + point + "," + point));
        rows.add(transferAlternative(point + "," + point.replace("116.4", "117.4")));
        rows.add(transferAlternative(point).replace(",\"bus\":{\"buslines\":[" + LINE + "]}", ""));
        for (int i = 0; i < 6; i++) rows.add(valid.replace("12000", String.valueOf(12000 + i)));
        RoutePlanner planner = new RoutePlanner(url -> {
            if (url.getPath().endsWith("/regeo")) return city("010", "110101");
            Map<String, String> params = PlaceSearchTest.params(url);
            check(!params.containsKey("AlternativeRoute"), "request the five default AMap transit alternatives");
            return "{\"status\":\"1\",\"route\":{\"transits\":[" + String.join(",", rows) + "]}}";
        });
        List<RoutePlan> plans = planner.plan(Provider.AMAP, RoutePlan.Mode.TRANSIT, ORIGIN, DESTINATION, "fixture", null);
        check(plans.size() == 5, "deliver up to five complete AMap transit alternatives");
        for (int i = 0; i < plans.size(); i++) {
            RoutePlan plan = plans.get(i);
            check(plan.distanceMeters == 12000 + i && plan.steps.size() == 2,
                    "preserve provider order and skip incomplete alternatives");
            RoutePlan.Step note = plan.steps.get(0);
            check(note.geometry.size() == 1 && note.geometry.get(0).longitude == 116.4 && note.mode == RoutePlan.Mode.WALKING,
                    "station transfer is an instruction at the supplied point");
            check("换乘".equals(note.instruction) && note.distanceMeters == 1 && note.durationSeconds == 2
                            && note.durationContributionSeconds == 5,
                    "retain reported transfer distance, instruction, maneuver time and block time");
        }
        List<RoutePlan.Step> steps = plans.get(0).steps;
        for (Provider provider : List.of(Provider.AMAP, Provider.BAIDU)) {
            try {
                new RoutePlan(provider, RoutePlan.Mode.WALKING, 2, 2, List.of(steps.get(0),
                        new RoutePlan.Step(RoutePlan.Mode.WALKING, "过街", steps.get(1).geometry)));
                throw new AssertionError("standalone walking routes need real geometry");
            } catch (IllegalArgumentException expected) {}
        }
        try {
            new RoutePlan(Provider.BAIDU, RoutePlan.Mode.TRANSIT, 100, 50, steps);
            throw new AssertionError("point transfer limited to AMap transit");
        } catch (IllegalArgumentException expected) {}
    }

    private static void stationBlockDistances() throws Exception {
        String one = """
                {"instruction":"前往站台","step_distance":1,"duration":2,"polyline":"116.4,39.9;116.4,39.9"}""";
        String two = one.replace("前往站台", "站内换乘");
        String block = """
                "walking":{"origin":"116.4,39.9","destination":"116.400005,39.9","distance":52,
                "cost":{"duration":18},"steps":[""";
        String trip = transferAlternative(one).replace("\"walking\":{\"steps\":[", block);
        String distinctStops = trip.replace("116.400005,39.9", "116.402,39.9");
        String misplaced = trip.replace("116.4,39.9;116.4,39.9", "116.45,39.9;116.45,39.9");
        String missingAnchor = trip.replace("\"origin\":\"116.4,39.9\",", "");
        String longerStep = trip.replace("step_distance\":1", "step_distance\":25");
        String doubleNote = trip.replace(one, one + "," + two).replace("distance\":52", "distance\":1");
        String body = "{\"status\":\"1\",\"route\":{\"transits\":[" + String.join(",", distinctStops, misplaced,
                missingAnchor, longerStep, trip, trip.replace("distance\":52", "distance\":25"), doubleNote) + "]}}";
        RoutePlanner planner = new RoutePlanner(url -> url.getPath().endsWith("/regeo") ? city("010", "110101") : body);
        List<RoutePlan> plans = planner.plan(Provider.AMAP, RoutePlan.Mode.TRANSIT, ORIGIN, DESTINATION, "fixture", null);
        check(plans.size() == 3, "only colocated endpoints and tiny maneuvers qualify for the block-level distance");
        int[] expected = {52, 25, 1};
        for (int i = 0; i < expected.length; i++) {
            RoutePlan.Step first = plans.get(i).steps.get(0);
            check(first.distanceContributionMeters == expected[i] && first.displayDistanceMeters() == 1
                    && first.durationContributionSeconds == 18 && first.durationSeconds == 2,
                    "retain separate transfer totals, maneuver lengths and durations");
        }
        RoutePlan.Step next = plans.get(2).steps.get(1);
        check(next.instruction.equals("站内换乘") && next.displayDistanceMeters() == 1
                && next.distanceContributionMeters == 0 && next.durationContributionSeconds == 0,
                "two colocated meters of maneuver instructions can belong to a one-meter block");
    }

    private static void lineAppearance() throws Exception {
        String metro = LINE.replace("\"示例线路\"", """
                "地铁示例线(甲--终站)","type":"地铁线路","id":"110100123456","via_num":"1",
                "cost":{"duration":"200"},"via_stops":[{"name":"示例中间站","location":"116.45,39.92"}]""".trim());
        String walking = "{\"cost\":{\"duration\":\"95\"},\"steps\":[" + WALK + "," + WALK + "]}";
        String segment = "{\"walking\":" + walking + ",\"bus\":{\"buslines\":[" + metro + "]}}";
        String trip = "{\"distance\":12000,\"cost\":{\"duration\":330},\"segments\":[" + segment + "]}";
        List<String> lookups = new ArrayList<>();
        PlaceSearch.Transport lookup = url -> {
            switch (url.getPath()) {
                case "/v3/geocode/regeo":
                    return city("010", "110101").replace("\"citycode\"", "\"city\":[],\"province\":\"北京市\",\"citycode\"");
                case "/v3/bus/lineid":
                    String id = PlaceSearchTest.params(url).get("id");
                    lookups.add(id);
                    return """
                            {"status":"1","buslines":[{"id":"110100111111","uicolor":"FFFFFF"},
                            {"id":"110100123456","uicolor":"0083BF"}]}""";
                default: return "{\"status\":\"1\",\"route\":{\"transits\":[" + trip + "," + trip + "]}}";
            }
        };
        RoutePlanner planner = new RoutePlanner(lookup);
        List<RoutePlan> plans = planner.plan(Provider.AMAP, RoutePlan.Mode.TRANSIT, ORIGIN, DESTINATION, "fixture", null);
        check(lookups.equals(List.of("110100123456")), "share the exact line lookup across alternatives");
        for (RoutePlan plan : plans) {
            List<RoutePlan.Step> steps = plan.steps;
            check(steps.get(0).durationSeconds == -1 && steps.get(1).durationSeconds == -1
                    && steps.get(0).durationContributionSeconds == 95 && steps.get(1).durationContributionSeconds == 0,
                    "retain group-only time once");
            RoutePlan.Step ride = steps.get(2);
            check(ride.vehicle == RoutePlan.Vehicle.METRO && ride.lineColorRgb == 0x0083bf && ride.durationSeconds == 200
                    && ride.headsign.equals("终站") && ride.lineName.equals("地铁示例线")
                    && ride.lineCity.equals("北京市") && ride.lineId.equals("110100123456"), "real metro styling");
            check(ride.stopCount == 2 && ride.viaStops.size() == 1 && ride.viaStops.get(0).name.equals("示例中间站")
                    && ride.viaStops.get(0).location.longitude == 116.45, "alighting counted, intermediate stop retained");
        }
        lookups.clear();
        List<RoutePlan> matched = new RoutePlanner(lookup, null, step ->
                step.lineCity.equals("北京市") && step.lineName.equals("地铁示例线") ? 0x55aa66 : -1)
                .plan(Provider.AMAP, RoutePlan.Mode.TRANSIT, ORIGIN, DESTINATION, "fixture", null);
        check(lookups.isEmpty() && matched.get(0).steps.get(2).lineColorRgb == 0x55aa66, "prefer catalog to optional HTTP");
        RoutePlanner noCatalog = new RoutePlanner(url -> {
            if (url.getPath().equals("/v3/geocode/regeo")) return city("010", "110101");
            if (url.getPath().equals("/v3/bus/lineid")) throw new IOException("catalog unavailable");
            return "{\"status\":\"1\",\"route\":{\"transits\":[" + trip + "]}}";
        });
        RoutePlan.Step ride = noCatalog.plan(Provider.AMAP, RoutePlan.Mode.TRANSIT, ORIGIN, DESTINATION, "fixture", null)
                .get(0).steps.get(2);
        check(ride.vehicle == RoutePlan.Vehicle.METRO && ride.lineColorRgb == -1 && ride.stopCount == 2,
                "optional catalog failure preserves itinerary");
    }

    private static String transferAlternative(String walkSteps) {
        return "{\"distance\":12000,\"cost\":{\"duration\":1800},\"segments\":[{\"walking\":{\"steps\":["
                + walkSteps + "]},\"bus\":{\"buslines\":[" + LINE + "]}}]}";
    }

    private static void cancelledTransit() throws Exception {
        List<String> paths = new ArrayList<>();
        RoutePlanner planner = new RoutePlanner(url -> {
            paths.add(url.getPath());
            return city("010", "110101");
        });
        try {
            planner.plan(Provider.AMAP, RoutePlan.Mode.TRANSIT, ORIGIN, DESTINATION, "fixture", null, paths::isEmpty);
            throw new AssertionError("cancelled transit should stop");
        } catch (SearchException expected) {
            check(paths.equals(List.of("/v3/geocode/regeo")), "cancel before destination geocoding and route query");
        }
    }

    private static void responseErrors() throws Exception {
        RoutePlanner empty = new RoutePlanner(url -> "{\"status\":\"1\",\"count\":\"0\"}");
        check(empty.plan(Provider.AMAP, RoutePlan.Mode.DRIVING, ORIGIN, DESTINATION, "fixture", null).isEmpty(),
                "valid zero alternatives");
        for (String response : List.of("{\"status\":\"0\",\"info\":\"private-value\"}",
                "{\"status\":\"1\",\"route\":{\"paths\":[{\"steps\":[]}]}}")) {
            RoutePlanner bad = new RoutePlanner(url -> response);
            try {
                bad.plan(Provider.AMAP, RoutePlan.Mode.WALKING, ORIGIN, DESTINATION, "fixture", null);
                throw new AssertionError("unusable result must trigger fallback");
            } catch (SearchException expected) {
                check(!expected.getMessage().contains("private-value"), "sanitized route error");
            }
        }
    }

    private record Event(RoutePlanner.Stage stage, int candidates, int accepted, int statusCode) {}

    private static void diagnosticOutcomes() throws Exception {
        checkDiagnostic("{\"status\":\"1\",\"count\":0,\"infocode\":\"10000\"}", false,
                new Event(RoutePlanner.Stage.COMPLETE, 0, 0, 10000));
        checkDiagnostic("{\"status\":\"0\",\"infocode\":\"private response\"}", true,
                new Event(RoutePlanner.Stage.STATUS, -1, -1, -1));
        checkDiagnostic("{\"status\":\"0\",\"infocode\":\"10003\"}", true,
                new Event(RoutePlanner.Stage.STATUS, -1, -1, 10003));
        String partial = """
                {"status":"1","infocode":"10000","route":{"paths":[
                  {"steps":[{"polyline":"116,39"}],"distance":"4","cost":{"duration":3}},
                  {"steps":[{"polyline":"116,39;116.0001,39.0001"}],"distance":"10","cost":{"duration":8}}]}}
                """;
        checkDiagnostic(partial, false, new Event(RoutePlanner.Stage.COMPLETE, 2, 1, 10000));
        String malformed = """
                {"status":"1","infocode":"10000","route":{"paths":[
                  {"steps":[{"polyline":{"polyline":"116,39;116,39"}}],"distance":"4","cost":{"duration":3}}]}}
                """;
        checkDiagnostic(malformed, true, new Event(RoutePlanner.Stage.INVALID_ALTERNATIVES, 1, 0, 10000));
        String driveShapes = """
                {"status":"1","infocode":"10000","route":{"paths":[
                  {"steps":[{"step_distance":12}]},
                  {"steps":[{"step_distance":8,"polyline":"private-response-value"}]},
                  {"steps":[{"step_distance":4,"polyline":"116,39;116,39"}]}]}}
                """;
        checkDiagnostic(driveShapes, RoutePlan.Mode.DRIVING, true,
                new Event(RoutePlanner.Stage.MISSING_DRIVING_POLYLINE, 3, 0, 10000),
                new Event(RoutePlanner.Stage.INVALID_DRIVING_POLYLINE, 3, 0, 10000),
                new Event(RoutePlanner.Stage.SINGLE_POINT_DRIVING_STEP, 3, 0, 10000),
                new Event(RoutePlanner.Stage.INVALID_ALTERNATIVES, 3, 0, 10000));
        String goodSteps = "{\"steps\":[{\"step_distance\":10,\"polyline\":\"116,39;116.0001,39.0001\"}]";
        String driveFields = "{\"status\":\"1\",\"infocode\":\"10000\",\"route\":{\"paths\":["
                + "{\"private-response-value\":0}," + goodSteps + "}," + goodSteps + ",\"distance\":10},"
                + "{\"steps\":[],\"distance\":0,\"cost\":{\"duration\":0}}]}}";
        checkDiagnostic(driveFields, RoutePlan.Mode.DRIVING, true,
                new Event(RoutePlanner.Stage.INVALID_DRIVING_STEPS, 4, 0, 10000),
                new Event(RoutePlanner.Stage.INVALID_DRIVING_DISTANCE, 4, 0, 10000),
                new Event(RoutePlanner.Stage.INVALID_DRIVING_DURATION, 4, 0, 10000),
                new Event(RoutePlanner.Stage.INVALID_DRIVING_PLAN, 4, 0, 10000),
                new Event(RoutePlanner.Stage.INVALID_ALTERNATIVES, 4, 0, 10000));
    }

    private static void checkDiagnostic(String body, boolean fails, Event... expected) throws Exception {
        checkDiagnostic(body, RoutePlan.Mode.WALKING, fails, expected);
    }

    private static void checkDiagnostic(String body, RoutePlan.Mode mode, boolean fails, Event... expected) throws Exception {
        List<Event> actual = new ArrayList<>();
        RoutePlanner planner = new RoutePlanner(url -> body, (stage, candidates, accepted, code) ->
                actual.add(new Event(stage, candidates, accepted, code)));
        try {
            planner.plan(Provider.AMAP, mode, ORIGIN, DESTINATION, "fixture", null);
            check(!fails, "expected provider failure");
        } catch (SearchException failure) {
            check(fails, "expected usable route response");
        }
        check(actual.equals(List.of(expected)), "provider report: " + actual);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
