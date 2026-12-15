package com.ypemc.mapferry.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import com.ypemc.mapferry.core.RoutePlan.Mode;
import com.ypemc.mapferry.core.RoutePlan.Turn;

/** FOSSGIS serves a separate OSRM graph per profile. This adapter only supplies previews. */
final class OsrmRoutes {
    private static final long INTERVAL = TimeUnit.MILLISECONDS.toNanos(1050);
    private static long lastStart = System.nanoTime() - INTERVAL;

    private OsrmRoutes() {}

    // The service permits one start per second across all modes. RouteBatch
    // launches them concurrently; cancellation must also interrupt this wait.
    private static synchronized void awaitSlot() throws IOException {
        try {
            long remaining;
            while ((remaining = INTERVAL - (System.nanoTime() - lastStart)) > 0) {
                TimeUnit.NANOSECONDS.sleep(remaining);
            }
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            throw new IOException("Route cancelled");
        }
        lastStart = System.nanoTime();
    }

    static List<RoutePlan> preview(PlaceSearch client, Mode mode, Coordinates from, Coordinates to)
            throws IOException, JSONException {
        if (mode == Mode.TRANSIT) return Collections.emptyList();
        Coordinates start = from.toWgs84(), end = to.toWgs84();
        // The service selects the graph with routed-foot/routed-car. The v1
        // path below is shared by both instances. Verify the returned step mode.
        String profile = mode == Mode.WALKING ? "foot" : "car";
        String url = String.format(Locale.ROOT,
                "https://routing.openstreetmap.de/routed-%s/route/v1/driving/%.6f,%.6f;%.6f,%.6f"
                        + "?overview=false&steps=true&geometries=geojson&alternatives=true",
                profile, start.longitude, start.latitude, end.longitude, end.latitude);
        awaitSlot();
        // The client's transport re-checks authorization here, after the wait.
        JSONObject response = new JSONObject(client.fetch(url));
        String code = response.getString("code");
        if ("NoRoute".equals(code) || "NoSegment".equals(code)) return Collections.emptyList();
        if (!"Ok".equals(code)) throw new SearchException("OpenStreetMap 暂时无法规划这条路线。");
        JSONArray routes = response.getJSONArray("routes");
        List<RoutePlan> plans = new ArrayList<>();
        for (int i = 0; i < routes.length() && plans.size() < RoutePlan.MAX_ALTERNATIVES; i++) {
            try {
                plans.add(route(mode, routes.getJSONObject(i), start, end));
            } catch (IllegalArgumentException | JSONException unusable) {
                // Keep the other independently validated alternatives in provider order.
            }
        }
        if (plans.isEmpty() && routes.length() > 0) throw new SearchException("无法读取 OpenStreetMap 的路线。");
        return plans;
    }

    private static RoutePlan route(Mode mode, JSONObject route, Coordinates from, Coordinates to) throws JSONException {
        JSONArray legs = route.getJSONArray("legs");
        if (legs.length() != 1) throw new IllegalArgumentException();
        JSONArray rows = legs.getJSONObject(0).getJSONArray("steps");
        if (rows.length() < 2 || rows.length() > 2049) throw new IllegalArgumentException();
        List<RoutePlan.Step> steps = new ArrayList<>();
        String expected = mode == Mode.WALKING ? "walking" : "driving";
        Coordinates previous = null;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i), maneuver = row.getJSONObject("maneuver");
            String type = maneuver.getString("type");
            if (i == rows.length() - 1) {
                // OSRM's arrive step repeats the last vertex. Maps supplies its own destination maneuver.
                if (!"arrive".equals(type) || previous == null || previous.distanceMetersTo(to) > 1000) {
                    throw new IllegalArgumentException();
                }
                break;
            }
            if ((i == 0) != "depart".equals(type) || "arrive".equals(type)) throw new IllegalArgumentException();
            String travel = row.getString("mode");
            if (!expected.equals(travel) && !"ferry".equals(travel)) throw new IllegalArgumentException();
            JSONObject geometry = row.getJSONObject("geometry");
            if (!"LineString".equals(geometry.getString("type"))) throw new IllegalArgumentException();
            JSONArray points = geometry.getJSONArray("coordinates");
            List<Coordinates> path = new ArrayList<>();
            for (int j = 0; j < points.length(); j++) {
                JSONArray position = points.getJSONArray(j);
                Coordinates wgs = Coordinates.wgs84(position.getDouble(1), position.getDouble(0));
                if (wgs.latitude < 17 || wgs.latitude > 54 || wgs.longitude < 73 || wgs.longitude > 136
                        || j == 0 && (previous == null ? from.distanceMetersTo(wgs) > 1000
                        : previous.distanceMetersTo(wgs) > 5)) throw new IllegalArgumentException();
                if (j == 0 || previous.distanceMetersTo(wgs) > .02) path.add(wgs.toGcj02());
                previous = wgs;
            }
            int distance = measurement(row, "distance"), duration = measurement(row, "duration");
            if (distance == 0 && path.size() < 2) continue;
            if (path.size() < 2) throw new IllegalArgumentException();
            Turn turn = turn(type, maneuver.optString("modifier"));
            String name = row.opt("name") instanceof String street ? street.trim() : "";
            String instruction = instruction(type, turn, name, maneuver.optInt("exit", 0), "ferry".equals(travel));
            steps.add(new RoutePlan.Step(mode, instruction, path, distance, duration).withTurn(turn));
        }
        return new RoutePlan(Provider.OSM, mode, measurement(route, "distance"), measurement(route, "duration"), steps);
    }

    private static int measurement(JSONObject row, String field) throws JSONException {
        double number = row.getDouble(field);
        if (!(number >= 0 && number < Integer.MAX_VALUE)) throw new IllegalArgumentException();
        return (int) Math.round(number);
    }

    private static Turn turn(String type, String modifier) {
        if ("depart".equals(type)) return Turn.UNKNOWN;
        if ("roundabout".equals(type) || "rotary".equals(type)) return Turn.ENTER_ROUNDABOUT;
        if ("exit roundabout".equals(type) || "exit rotary".equals(type)) return Turn.EXIT_ROUNDABOUT;
        boolean fork = "fork".equals(type) || "off ramp".equals(type) || "on ramp".equals(type);
        if (fork && modifier.endsWith("left")) return Turn.KEEP_LEFT;
        if (fork && modifier.endsWith("right")) return Turn.KEEP_RIGHT;
        return switch (modifier) {
            case "left" -> Turn.LEFT;
            case "right" -> Turn.RIGHT;
            case "slight left" -> Turn.SLIGHT_LEFT;
            case "slight right" -> Turn.SLIGHT_RIGHT;
            case "sharp left" -> Turn.SHARP_LEFT;
            case "sharp right" -> Turn.SHARP_RIGHT;
            case "uturn" -> Turn.U_TURN;
            case "straight" -> Turn.STRAIGHT;
            default -> Turn.UNKNOWN;
        };
    }

    private static String instruction(String type, Turn turn, String road, int exit, boolean ferry) {
        if (ferry) return road.isEmpty() ? "乘坐轮渡" : "乘坐" + road;
        if ("depart".equals(type)) return road.isEmpty() ? "从起点出发" : "沿" + road + "出发";
        String action = switch (turn) {
            case LEFT -> "左转";
            case RIGHT -> "右转";
            case SLIGHT_LEFT -> "向左前方转弯";
            case SLIGHT_RIGHT -> "向右前方转弯";
            case SHARP_LEFT -> "向左后方转弯";
            case SHARP_RIGHT -> "向右后方转弯";
            case KEEP_LEFT -> "靠左";
            case KEEP_RIGHT -> "靠右";
            case U_TURN, U_TURN_LEFT -> "掉头";
            case ENTER_ROUNDABOUT -> exit > 0 ? "进入环岛，从第 " + exit + " 个出口离开" : "进入环岛";
            case EXIT_ROUNDABOUT -> "离开环岛";
            case STRAIGHT -> "直行";
            case UNKNOWN -> "继续前行";
        };
        return road.isEmpty() ? action : action + "，进入" + road;
    }
}
