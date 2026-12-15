package com.ypemc.mapferry.core;

import java.io.IOException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import com.ypemc.mapferry.core.RoutePlan.Mode;
import com.ypemc.mapferry.core.RoutePlan.Turn;

/** Public landmarks, generated response fragments and an in-memory transport. */
final class OsmServicesTest {
    private static final Coordinates GATE = Coordinates.wgs84(39.907359, 116.391263);
    private static final Coordinates TOWER = Coordinates.wgs84(23.1090145, 113.3191477);
    private static final String BEIJING = feature("R", 10, "天安门", "北京市", "CN", GATE);
    private static final String TOWER_WAY = feature("W", 10, "广州塔", "广州市", "CN", TOWER);
    private static final String TOWER_NODE = feature("N", 10, "广州塔", "广州市", "cn", TOWER);

    static void run() throws Exception {
        Locale original = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.FRANCE);
            places();
            cityRanking();
            routes();
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, original);
        }
        System.out.println("OsmServicesTest passed (Photon and OSRM)");
    }

    private static String feature(String type, long id, String name, String city, String country, Coordinates xy) {
        return """
                {"type":"Feature","geometry":{"type":"Point","coordinates":[%s,%s]},
                 "properties":{"name":"%s","countrycode":"%s","osm_type":"%s","osm_id":%d,
                  "osm_key":"tourism","osm_value":"attraction","city":"%s","street":"示例路","housenumber":"1"}}
                """.formatted(xy.longitude, xy.latitude, name, country, type, id, city);
    }

    private static String collection(String... rows) {
        return "{\"type\":\"FeatureCollection\",\"features\":[" + String.join(",", rows) + "]}";
    }

    private static void places() throws Exception {
        List<URL> calls = new ArrayList<>();
        PlaceSearch client = new PlaceSearch(url -> {
            calls.add(url);
            check(url.getProtocol().equals("https") && url.getHost().equals("photon.komoot.io"));
            check(!url.toString().contains("unused") && !url.toString().contains("key="));
            if (url.getPath().equals("/reverse")) return collection(BEIJING);
            check(url.getPath().equals("/api") && url.getQuery().contains("countrycode=cn"));
            return collection(TOWER_WAY, BEIJING, TOWER_NODE, BEIJING,
                    feature("N", 42, "境外", "", "CN", Coordinates.wgs84(22.28, 114.16)),
                    feature("N", 43, "境外", "", "HK", GATE),
                    "{\"properties\":{},\"geometry\":null}", TOWER_WAY.replace("Point", "Polygon"));
        });
        var fixed = client.search(Provider.OSM, "北京", "天安门", "", "");
        check(fixed.size() == 1 && fixed.get(0).id.equals("R10"));
        check(fixed.get(0).address.equals("北京市示例路1号"));
        check(fixed.get(0).coordinates.crs == Coordinates.Crs.WGS84);
        check(fixed.get(0).mainlandMapsPinUri(true).startsWith("geo:0,0?q=39.9073590,116.3912630"));
        check(fixed.get(0).mainlandMapsPinUri(false).startsWith("geo:0,0?q=39.908"));
        check(query(calls).endsWith("q=天安门 北京") && !query(calls).contains("lat="));
        check(client.suggest(Provider.OSM, "广州市", null, "塔", null, null).size() == 2);
        check(!query(calls).contains("lon="));
        var all = client.searchMainland(Provider.OSM, "广州 塔 & +", "unused", "unused");
        check(all.size() == 3 && all.get(0).id.equals("W10") && all.get(1).id.equals("R10")
                && all.get(2).id.equals("N10"));
        check(query(calls).endsWith("q=广州 塔 & +") && !query(calls).contains("lat="));
        check(client.resolveSearchCity(Provider.OSM, GATE.toGcj02(), "", "").equals("北京市"));
        check(query(calls).contains("lat=39.907359&lon=116.391263"));
        check(client.searchWithCityBias(Provider.OSM, "北京", GATE, "广州塔", null, null).size() == 3);
        check(query(calls).contains("q=广州塔&lat=39.907359&lon=116.391263"));
        check(client.suggest(Provider.OSM, "北京", GATE, "广州 塔", "", "").size() == 3);
        check(query(calls).contains("q=广州 塔&lat=39.907359&lon=116.391263"));
        client.searchWithCityBias(Provider.OSM, "", GATE, "广州塔", "", "");
        check(!query(calls).contains("lon="));
        client.suggest(Provider.OSM, "", GATE, "广州塔", "", "");
        check(!query(calls).contains("lat="));
        check(client.searchNear(Provider.OSM, TOWER, "广州塔", "", "").size() == 2);
        int count = calls.size();
        check(client.suggest(Provider.OSM, "", null, " ", "", "").isEmpty() && calls.size() == count);
        check(new PlaceSearch(url -> collection()).resolveSearchCity(Provider.OSM, GATE, "", "").isEmpty());
        failure(() -> new PlaceSearch(url -> "{\"error\":\"unused\"}").searchMainland(Provider.OSM, "天安门", "", ""));
        failure(() -> client.detail(Provider.OSM, "W10", "", ""));
        check(calls.size() == count);
    }

    private static String query(List<URL> calls) {
        return URLDecoder.decode(calls.get(calls.size() - 1).getQuery(), StandardCharsets.UTF_8);
    }

    private static void cityRanking() throws IOException {
        // Two public Beijing landmarks. All businesses and service ranks are synthetic.
        Coordinates stadium = Coordinates.wgs84(39.992780, 116.390280);
        String south = feature("N", 20, "示例咖啡", "北京市", "CN", GATE);
        String north = feature("N", 21, "示例咖啡", "北京市", "CN", stadium);
        for (Coordinates center : List.of(GATE, stadium)) {
            boolean atGate = center == GATE;
            PlaceSearch client = new PlaceSearch(url -> {
                var params = PlaceSearchTest.params(url);
                check(params.get("lat").equals(atGate ? "39.907359" : "39.992780"));
                check(params.get("lon").equals(atGate ? "116.391263" : "116.390280"));
                if (url.getPath().equals("/reverse")) return collection(atGate ? south : north);
                return switch (params.get("q")) {
                    case "示例咖啡" -> atGate ? collection(south, north) : collection(north, south);
                    case "广州塔" -> collection(TOWER_NODE, TOWER_WAY);
                    default -> throw new AssertionError("Unexpected change to the original query");
                };
            });
            String city = client.resolveSearchCity(Provider.OSM, center, "", "");
            check(city.equals("北京市"));
            for (String text : List.of("示例咖啡", "广州塔")) {
                List<String> order = text.equals("广州塔") ? List.of("N10", "W10")
                        : atGate ? List.of("N20", "N21") : List.of("N21", "N20");
                var submitted = client.searchWithCityBias(Provider.OSM, city, center, text, "", "");
                var suggested = client.suggest(Provider.OSM, city, center, text, "", "");
                check(submitted.stream().map(p -> p.id).toList().equals(order));
                check(suggested.stream().map(p -> p.id).toList().equals(order));
            }
        }
    }

    private static void routes() throws Exception {
        Coordinates from = Coordinates.wgs84(23.10741, 113.32455);
        Coordinates to = Coordinates.wgs84(23.12027, 113.32141);
        List<Long> starts = new ArrayList<>();
        RoutePlanner planner = new RoutePlanner(url -> {
            long now = System.nanoTime();
            if (!starts.isEmpty()) check(now - starts.get(starts.size() - 1) >= TimeUnit.SECONDS.toNanos(1));
            starts.add(now);
            check(url.getHost().equals("routing.openstreetmap.de") && url.getProtocol().equals("https"));
            String graph = starts.size() == 1 ? "car" : "foot";
            check(url.getPath().equals("/routed-" + graph
                    + "/route/v1/driving/113.324550,23.107410;113.321410,23.120270"));
            check(url.getQuery().equals("overview=false&steps=true&geometries=geojson&alternatives=true"));
            String good = """
                    {"distance":1750.8,"duration":300.3,"legs":[{"steps":[
                     {"mode":"MODE","name":"起点路","distance":501,"duration":70,"maneuver":{"type":"depart"},
                      "geometry":{"type":"LineString","coordinates":[[113.32455,23.10741],[113.324,23.111]]}},
                     {"mode":"MODE","name":"终点路","distance":1250,"duration":230,
                      "maneuver":{"type":"turn","modifier":"left"},
                      "geometry":{"type":"LineString","coordinates":[[113.324,23.111],[113.32141,23.12027]]}},
                     {"maneuver":{"type":"arrive"}}]}]}
                    """.replace("MODE", graph.equals("foot") ? "walking" : "driving");
            return "{\"code\":\"Ok\",\"routes\":[" + String.join(",", good, good.replace("LineString", "Polygon"),
                    good.replace("113.32455", "116.39126"), good.replace("left", "right")) + "]}";
        });
        check(planner.plan(Provider.OSM, Mode.TRANSIT, from, to, null, "").isEmpty());
        failure(() -> planner.reroute(Provider.OSM, Mode.DRIVING, from, to, "", "", () -> true));
        try {
            planner.plan(Provider.OSM, Mode.WALKING, Coordinates.wgs84(22.28, 114.16), to, "", "");
            throw new AssertionError("Foreign endpoint accepted");
        } catch (IllegalArgumentException expected) { }
        check(starts.isEmpty());
        for (Mode mode : new Mode[]{Mode.DRIVING, Mode.WALKING}) {
            var plans = planner.plan(Provider.OSM, mode, from.toGcj02(), to, null, "");
            check(plans.size() == 2);
            RoutePlan plan = plans.get(0);
            check(plan.provider == Provider.OSM && plan.mode == mode && !plan.arrivalConfirmed);
            check(plan.distanceMeters == 1751 && plan.durationSeconds == 300 && plan.steps.size() == 2);
            check(plan.steps.get(1).turn == Turn.LEFT && plans.get(1).steps.get(1).turn == Turn.RIGHT);
            check(plan.steps.get(0).geometry.get(0).distanceMetersTo(from.toGcj02()) < .1);
            check(plan.steps.get(1).geometry.get(1).distanceMetersTo(to.toGcj02()) < .1);
            check(plan.steps.get(1).instruction.equals("左转，进入终点路"));
        }
        failure(() -> planner.plan(Provider.OSM, Mode.DRIVING, from, to, "", "", () -> false));
        check(starts.size() == 2);
    }

    private interface Attempt { void run() throws Exception; }
    private static void failure(Attempt attempt) throws Exception {
        try { attempt.run(); }
        catch (SearchException safe) {
            check(!safe.getMessage().contains("unused"));
            return;
        }
        throw new AssertionError("Expected failure");
    }

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("OSM service contract");
    }
}
