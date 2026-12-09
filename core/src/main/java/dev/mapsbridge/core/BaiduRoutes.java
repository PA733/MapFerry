package dev.mapsbridge.core;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Baidu preview and navigation services take lat,lng endpoints and return lng,lat geometry. */
final class BaiduRoutes {
    private static final ZoneOffset CHINA_TIME = ZoneOffset.ofHours(8);
    private static final DateTimeFormatter TRANSIT_ARRIVAL = DateTimeFormatter
            .ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
    private BaiduRoutes() {}

    static List<RoutePlan> plan(PlaceSearch client, RoutePlan.Mode mode, Coordinates origin,
                                Coordinates destination, String key, String signingKey)
            throws IOException, JSONException {
        return plan(client, mode, origin, destination, key, signingKey, false);
    }

    static List<RoutePlan> plan(PlaceSearch client, RoutePlan.Mode mode, Coordinates origin,
                                Coordinates destination, String key, String signingKey, boolean guidedTransit)
            throws IOException, JSONException {
        return query(client, mode, origin, destination, key, signingKey, guidedTransit);
    }

    static List<RoutePlan> navigation(PlaceSearch client, Coordinates origin, Coordinates destination,
                                      String key, String signingKey) throws IOException, JSONException {
        return query(client, RoutePlan.Mode.DRIVING, origin, destination, key, signingKey, true);
    }

    private static List<RoutePlan> query(PlaceSearch client, RoutePlan.Mode mode, Coordinates origin,
                                         Coordinates destination, String key, String signingKey,
                                         boolean guidance) throws IOException, JSONException {
        boolean navigation = guidance && mode == RoutePlan.Mode.DRIVING;
        String endpoint = navigation ? "/api_navigate/v1/route_plan" : "/direction/v2/" + mode.name().toLowerCase(Locale.ROOT);
        String target = endpoint + "?origin=" + endpointValue(origin)
                + "&destination=" + endpointValue(destination) + "&coord_type=" + (navigation ? "wgs84" : "gcj02")
                + "&ret_coordtype=gcj02";
        if (mode == RoutePlan.Mode.DRIVING) target += "&alternatives=1&steps_info=1";
        if (mode == RoutePlan.Mode.TRANSIT) target += "&page_size=" + RoutePlan.MAX_ALTERNATIVES;
        target += "&output=json&ak=" + PlaceSearch.encode(key);
        if (signingKey != null && !signingKey.trim().isEmpty()) {
            target += "&timestamp=" + System.currentTimeMillis() / 1000;
        }

        JSONObject response = new JSONObject(client.fetch(PlaceSearch.baiduSignedUrl(target, signingKey)));
        String status = response.optString("status");
        if ((mode == RoutePlan.Mode.DRIVING && "7".equals(status))
                || (mode == RoutePlan.Mode.WALKING && "2001".equals(status))
                || (mode == RoutePlan.Mode.TRANSIT && "1001".equals(status))) {
            return Collections.emptyList();
        }
        RoutePlanner.checkStatus(response, Provider.BAIDU);
        JSONObject result = response.getJSONObject("result");
        JSONArray routes = result.getJSONArray("routes");
        String originCity = cityId(result.optJSONObject("origin"));
        String destinationCity = cityId(result.optJSONObject("destination"));
        List<RoutePlan> plans = new ArrayList<>();
        String lineCity = text(result.optJSONObject("origin"), "city_name");
        String destinationName = text(result.optJSONObject("destination"), "city_name");
        if (!lineCity.equals(destinationName) || !originCity.equals(destinationCity)) {
            lineCity = "";
        } else if (lineCity.isEmpty() && originCity.matches("[1-9][0-9]{0,8}")) {
            lineCity = "baidu-city:" + originCity;
        }
        for (int i = 0; i < routes.length() && plans.size() < RoutePlan.MAX_ALTERNATIVES; i++) {
            try {
                JSONObject route = routes.getJSONObject(i);
                JSONArray segments = route.getJSONArray("steps");
                List<RoutePlan.Step> steps = new ArrayList<>();
                for (int j = 0; j < segments.length(); j++) {
                    if (mode == RoutePlan.Mode.TRANSIT) {
                        appendTransitGroup(steps, segments, j, originCity, destinationCity, lineCity);
                    } else {
                        JSONObject row = segments.getJSONObject(j);
                        RoutePlan.Step parsed = step(row, mode);
                        if (navigation) {
                            String previous = j == 0 ? "" : navigationInstruction(segments.getJSONObject(j - 1));
                            String entering = BaiduDrivingInstruction.entering(previous, navigationInstruction(row), text(row, "road_name"));
                            parsed = parsed.withTurn(BaiduDrivingInstruction.turn(entering)).withEnteringInstruction(entering);
                        } else if (mode == RoutePlan.Mode.WALKING) {
                            if (j == 0) {
                                parsed = parsed.withEnteringInstruction(navigationInstruction(row));
                            } else {
                                JSONObject previous = segments.getJSONObject(j - 1);
                                String cue = walkExitCue(previous);
                                parsed = parsed.withEnteringInstruction(cue).withTurn(walkTurn(previous, cue));
                            }
                        }
                        steps.add(parsed);
                    }
                }
                boolean arrival = navigation && !steps.isEmpty()
                        && arrivalConfirmed(route, segments, steps.get(steps.size() - 1));
                if (mode == RoutePlan.Mode.WALKING && !steps.isEmpty()) {
                    JSONObject last = segments.getJSONObject(segments.length() - 1);
                    List<Coordinates> shape = steps.get(steps.size() - 1).geometry;
                    Coordinates end = shape.get(shape.size() - 1);
                    arrival = BaiduDrivingInstruction.arrives(navigationInstruction(last))
                            && matchesEndpoint(route.optJSONObject("destinationLocation"), end)
                            && matchesEndpoint(last.optJSONObject("stepDestinationLocation"), end);
                }
                // With no departure filter the local service plans for today; intercity defaults
                // to tomorrow. Its arrival must not be advertised as a leave-now local trip.
                long estimatedArrival = guidance && mode == RoutePlan.Mode.TRANSIT && !originCity.isEmpty()
                        && originCity.equals(destinationCity)
                        ? transitArrival(text(route, "arrive_time")) : 0;
                plans.add(new RoutePlan(Provider.BAIDU, mode, route.getInt("distance"),
                        route.getInt("duration"), steps, arrival, estimatedArrival));
            } catch (JSONException | IllegalArgumentException unusable) {
                // A missing segment invalidates this alternative, not its siblings.
            }
        }
        if (routes.length() > 0 && plans.isEmpty()) {
            throw new SearchException("无法读取百度返回的完整路线。");
        }
        return plans;
    }

    private static String walkExitCue(JSONObject step) {
        // Direction v2 walking instructions give travel, then the action at the far end.
        // Read the provider words without HTML so complex pedestrian crossings remain intact.
        String[] clauses = navigationInstruction(step).split("[,，。;；]");
        if (clauses.length > 1) return clauses[clauses.length - 1].trim();
        if (clauses.length == 1 && walkingWords(clauses[0].trim()) != RoutePlan.Turn.UNKNOWN) {
            return clauses[0].trim();
        }
        return "";
    }

    private static RoutePlan.Turn walkTurn(JSONObject previous, String cue) {
        // direction is an absolute compass bearing. turn_type_id describes the exit maneuver.
        return switch (previous.optInt("turn_type_id", 0)) {
            case 1 -> RoutePlan.Turn.STRAIGHT;
            case 2, 15, 23 -> RoutePlan.Turn.SLIGHT_RIGHT;
            case 3, 27 -> RoutePlan.Turn.RIGHT;
            case 4 -> RoutePlan.Turn.SHARP_RIGHT;
            case 5 -> RoutePlan.Turn.SHARP_LEFT;
            case 6, 26 -> RoutePlan.Turn.LEFT;
            case 7, 17, 21 -> RoutePlan.Turn.SLIGHT_LEFT;
            case 28 -> RoutePlan.Turn.KEEP_LEFT;
            case 29 -> RoutePlan.Turn.KEEP_RIGHT;
            default -> walkingWords(cue);
        };
    }

    private static RoutePlan.Turn walkingWords(String cue) {
        // Some v2 responses say “右前方直行” with a turn_type_id outside the published table.
        if (cue.startsWith("左前方")) return RoutePlan.Turn.SLIGHT_LEFT;
        if (cue.startsWith("右前方")) return RoutePlan.Turn.SLIGHT_RIGHT;
        return BaiduDrivingInstruction.turn(cue);
    }

    private static long transitArrival(String dateTime) {
        try {
            return Math.max(0, LocalDateTime.parse(dateTime, TRANSIT_ARRIVAL).toEpochSecond(CHINA_TIME));
        } catch (DateTimeParseException unavailable) {
            return 0;
        }
    }

    private static boolean arrivalConfirmed(JSONObject route, JSONArray segments, RoutePlan.Step last) {
        JSONObject lastRow = segments.optJSONObject(segments.length() - 1);
        if (!BaiduDrivingInstruction.arrives(navigationInstruction(lastRow))) return false;
        Coordinates lastVertex = last.geometry.get(last.geometry.size() - 1);
        return matchesEndpoint(route.optJSONObject("destination"), lastVertex)
                && matchesEndpoint(lastRow.optJSONObject("end_location"), lastVertex);
    }

    // Compare the provider's road-bound driving destination with its geometry.
    // The user's requested POI can be well inside a building or otherwise off-road.
    private static boolean matchesEndpoint(JSONObject endpoint, Coordinates vertex) {
        if (endpoint == null) return false;
        try {
            Coordinates point = Coordinates.gcj02(endpoint.getDouble("lat"), endpoint.getDouble("lng"));
            return vertex.distanceMetersTo(point) <= 2; // paths and end_location can use different decimal precision
        } catch (JSONException | IllegalArgumentException invalid) {
            return false;
        }
    }

    private static String endpointValue(Coordinates point) throws IOException {
        return PlaceSearch.encode(String.format(Locale.ROOT, "%.6f,%.6f", point.latitude, point.longitude));
    }

    private static String cityId(JSONObject endpoint) {
        return endpoint == null || endpoint.isNull("city_id") ? "" : endpoint.optString("city_id");
    }

    private static void appendTransitGroup(List<RoutePlan.Step> steps, JSONArray groups, int index,
                                           String originCity, String destinationCity, String lineCity) throws JSONException {
        JSONArray schemes = groups.optJSONArray(index);
        if (schemes == null) {
            JSONObject group = groups.getJSONObject(index);
            schemes = group.optJSONArray("schemes");
            if (schemes == null) {
                steps.add(transitStep(group, lineCity));
                return;
            }
        }
        if (schemes.length() == 0) throw new IllegalArgumentException("Empty transit group");
        if (schemes.length() > 1 && (originCity.isEmpty() || destinationCity.isEmpty())) {
            throw new IllegalArgumentException("Unknown transit group structure");
        }
        // For local trips the group offers parallel lines. Intercity groups contain consecutive legs.
        int count = originCity.equals(destinationCity) ? 1 : schemes.length();
        for (int i = 0; i < count; i++) steps.add(transitStep(schemes.getJSONObject(i), lineCity));
    }

    private static RoutePlan.Step transitStep(JSONObject row, String lineCity) throws JSONException {
        JSONObject vehicle = row.getJSONObject("vehicle_info");
        int type = vehicle.getInt("type");
        RoutePlan.Mode mode = switch (type) {
            case 1, 2, 3, 6 -> RoutePlan.Mode.TRANSIT;
            case 4 -> RoutePlan.Mode.DRIVING;
            case 5 -> RoutePlan.Mode.WALKING;
            default -> throw new IllegalArgumentException("Unknown transit leg");
        };
        JSONObject detail = vehicle.optJSONObject("detail");
        if (mode != RoutePlan.Mode.TRANSIT) return step(row, mode);
        String line = text(detail, "name");
        String departure = text(detail, "on_station", "departure_station");
        String arrival = text(detail, "off_station", "arrive_station");
        if (detail != null && departure.isEmpty()) departure = text(detail.optJSONObject("start_info"), "start_name");
        if (detail != null && arrival.isEmpty()) arrival = text(detail.optJSONObject("end_info"), "end_name");
        int stops = RoutePlanner.optionalInteger(detail, "stop_num");
        List<RoutePlan.Stop> intermediate = type == 3 && detail != null
                ? intermediateStops(detail.optJSONArray("stop_info"), stops) : Collections.emptyList();
        return RoutePlanner.ride(instruction(row), RoutePlanner.polyline(row.getString("path")), line, departure, arrival,
                RoutePlanner.optionalMeters(row, "distance"), RoutePlanner.optionalInteger(row, "duration"),
                vehicleKind(type, RoutePlanner.optionalInteger(detail, "type")),
                RoutePlanner.lineColor(text(detail, "line_color")), stops, intermediate,
                lineCity, text(detail, "line_id"), text(detail, "direct_text"));
    }

    private static List<RoutePlan.Stop> intermediateStops(JSONArray rows, int stopCount) {
        if (rows == null || rows.length() != stopCount - 1 || rows.length() > RoutePlan.MAX_VIA_STOPS) {
            return Collections.emptyList();
        }
        List<RoutePlan.Stop> result = new ArrayList<>(rows.length());
        try {
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                JSONObject location = row.getJSONObject("stop_location");
                Coordinates point = Coordinates.gcj02(location.getDouble("lat"), location.getDouble("lng"));
                result.add(new RoutePlan.Stop(text(row, "stop_name"), point));
            }
        } catch (JSONException | IllegalArgumentException incomplete) {
            return Collections.emptyList();
        }
        return result;
    }

    private static RoutePlan.Vehicle vehicleKind(int type, int localType) {
        if (type == 1) return RoutePlan.Vehicle.TRAIN;
        if (type == 2) return RoutePlan.Vehicle.PLANE;
        if (type == 6) return RoutePlan.Vehicle.BUS;
        return switch (localType) {
            case 1, 12, 13, 14 -> RoutePlan.Vehicle.METRO;
            case 3 -> RoutePlan.Vehicle.TRAM;
            case 8 -> RoutePlan.Vehicle.FERRY;
            case 0, 2, 4, 5, 6, 7, 10, 11 -> RoutePlan.Vehicle.BUS;
            default -> RoutePlan.Vehicle.UNKNOWN;
        };
    }

    private static RoutePlan.Step step(JSONObject row, RoutePlan.Mode mode) throws JSONException {
        return new RoutePlan.Step(mode, instruction(row), RoutePlanner.polyline(row.getString("path")),
                RoutePlanner.optionalMeters(row, "distance"), RoutePlanner.optionalInteger(row, "duration"));
    }

    private static String navigationInstruction(JSONObject row) {
        return text(row, "instruction", "instructions").replaceAll("<[^<>]+>", "").trim();
    }

    private static String instruction(JSONObject row) {
        return text(row, "instructions", "instruction", "road_name", "name").replaceAll("<[^<>]+>", "").trim();
    }

    private static String text(JSONObject row, String... fields) {
        if (row == null) return "";
        for (String field : fields) {
            Object value = row.opt(field);
            if (value instanceof String && !((String) value).trim().isEmpty()) return ((String) value).trim();
        }
        return "";
    }
}
