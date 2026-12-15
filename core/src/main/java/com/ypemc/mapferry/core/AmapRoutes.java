package com.ypemc.mapferry.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import com.ypemc.mapferry.core.RoutePlanner.Stage;

final class AmapRoutes {
    private static final ZoneOffset CHINA_TIME = ZoneOffset.ofHours(8);
    private static final DateTimeFormatter TRANSIT_TIME = DateTimeFormatter.ofPattern("HH-mm", Locale.ROOT);

    private AmapRoutes() {}

    static List<RoutePlan> plan(PlaceSearch client, RoutePlan.Mode mode, Coordinates origin,
                                Coordinates destination, String key, RoutePlanner.Diagnostics diagnostics,
                                ToIntFunction<RoutePlan.Step> knownMetroColor, boolean guidedTransit)
            throws IOException, JSONException {
        String path;
        String options = "";
        String fields = "cost,polyline";
        String lineCity = "";
        long departureEpochSeconds = 0;
        switch (mode) {
            case DRIVING:
                path = "driving";
                fields += ",navi";
                break;
            case WALKING:
                path = "walking";
                fields += ",navi";
                options = "&alternative_route=" + RoutePlan.MAX_ALTERNATIVES;
                break;
            case TRANSIT:
                path = "transit/integrated";
                PlaceSearch.AmapCity originCity = client.resolveAmapRouteCity(origin, key);
                PlaceSearch.AmapCity destinationCity = client.resolveAmapRouteCity(destination, key);
                if (originCity.code.equals(destinationCity.code) && originCity.name.equals(destinationCity.name)) {
                    lineCity = originCity.name;
                }
                options = "&city1=" + PlaceSearch.encode(originCity.code) + "&city2=" + PlaceSearch.encode(destinationCity.code);
                if (guidedTransit) {
                    LocalDateTime departure = LocalDateTime.now(CHINA_TIME).truncatedTo(ChronoUnit.MINUTES);
                    options += "&date=" + departure.toLocalDate() + "&time=" + TRANSIT_TIME.format(departure);
                    departureEpochSeconds = departure.toEpochSecond(CHINA_TIME);
                }
                break;
            default:
                throw new IllegalArgumentException();
        }
        String url = "https://restapi.amap.com/v5/direction/" + path + "?origin=" + location(origin)
                + "&destination=" + location(destination) + "&show_fields=" + fields + options
                + "&key=" + PlaceSearch.encode(key);
        String body = client.fetch(url);
        JSONObject response = new JSONObject(body);
        String value = response.optString("infocode");
        int code = value.matches("[0-9]{5}") ? Integer.parseInt(value) : -1;
        if (!"1".equals(response.optString("status"))) {
            diagnostics.report(Stage.STATUS, -1, -1, code);
        }
        RoutePlanner.checkStatus(response, Provider.AMAP);
        if ("0".equals(response.optString("count"))) {
            diagnostics.report(Stage.COMPLETE, 0, 0, code);
            return Collections.emptyList();
        }
        boolean transit = mode == RoutePlan.Mode.TRANSIT;
        JSONArray alternatives = response.getJSONObject("route").getJSONArray(transit ? "transits" : "paths");
        List<RoutePlan> plans = new ArrayList<>();
        int limit = RoutePlan.maxAlternatives(Provider.AMAP, mode);
        for (int i = 0; i < alternatives.length() && plans.size() < limit; i++) {
            Stage failedAt = Stage.INVALID_DRIVING_STEPS;
            try {
                JSONObject plan = alternatives.getJSONObject(i);
                List<RoutePlan.Step> steps = new ArrayList<>();
                boolean arrivalConfirmed = false;
                boolean inService = false;
                if (transit) {
                    inService = addTransitSegments(plan.getJSONArray("segments"), steps, lineCity);
                } else {
                    arrivalConfirmed = addRoadSteps(plan.getJSONArray("steps"), mode, steps, null);
                }
                failedAt = Stage.INVALID_DRIVING_DISTANCE;
                int distance = Integer.parseInt(plan.getString("distance"));
                failedAt = Stage.INVALID_DRIVING_DURATION;
                int duration = Integer.parseInt(plan.getJSONObject("cost").getString("duration"));
                failedAt = Stage.INVALID_DRIVING_PLAN;
                // AMap documents the whole-trip duration as including waiting. Only the requested
                // departure minute anchors this estimate; no absolute stop or train times are inferred.
                long estimatedArrival = inService && departureEpochSeconds != 0 && duration > 0 ? departureEpochSeconds + duration : 0;
                plans.add(new RoutePlan(Provider.AMAP, mode, distance, duration, steps, arrivalConfirmed, estimatedArrival));
            } catch (JSONException | IllegalArgumentException invalidAlternative) {
                // An incomplete alternative cannot be previewed. Preserve the other alternatives in order.
                if (mode == RoutePlan.Mode.DRIVING) {
                    Stage reason = invalidAlternative instanceof DrivingGeometryFailure failure ? failure.stage : failedAt;
                    diagnostics.report(reason, alternatives.length(), plans.size(), code);
                }
            }
        }
        if (plans.isEmpty() && alternatives.length() > 0) {
            diagnostics.report(Stage.INVALID_ALTERNATIVES, alternatives.length(), 0, code);
            throw new SearchException("无法读取高德返回的路线。");
        }
        diagnostics.report(Stage.COMPLETE, alternatives.length(), plans.size(), code);
        return transit ? AmapLineColors.apply(client, key, plans, knownMetroColor) : plans;
    }

    private static String location(Coordinates point) {
        return String.format(Locale.ROOT, "%.6f,%.6f", point.longitude, point.latitude);
    }

    private static final class DrivingGeometryFailure extends IllegalArgumentException {
        final Stage stage;

        DrivingGeometryFailure(Stage stage) {
            this.stage = stage;
        }
    }

    private static boolean addRoadSteps(JSONArray rows, RoutePlan.Mode mode, List<RoutePlan.Step> steps,
                                        JSONObject transfer) throws JSONException {
        boolean transferWalk = transfer != null;
        int first = steps.size();
        List<PointNote> pending = new ArrayList<>();
        RoutePlan.Turn previousAction = RoutePlan.Turn.UNKNOWN;
        String previousWalkCue = "";
        boolean arrivalConfirmed = false;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject step = rows.getJSONObject(i);
            int meters = RoutePlanner.optionalMeters(step, "step_distance");
            if (meters < 0) meters = RoutePlanner.optionalMeters(step, "distance");
            String instruction = label(step, "instruction");
            if (instruction.isEmpty()) instruction = label(step, "road_name");
            int seconds = duration(step);
            List<Coordinates> points;
            try {
                points = geometry(step);
                if (points.isEmpty()) throw new JSONException("Empty road shape");
            } catch (IllegalArgumentException | JSONException missingShape) {
                if (meters == 0) {
                    previousAction = RoutePlan.Turn.UNKNOWN;
                    previousWalkCue = "";
                    if (step.isNull("polyline") && i == rows.length() - 1 && steps.size() > first) {
                        arrivalConfirmed |= !transferWalk && roadArrival(step);
                    }
                    continue; // A zero-length arrival marker may omit its shape.
                }
                if (mode == RoutePlan.Mode.DRIVING) {
                    throw new DrivingGeometryFailure(step.isNull("polyline") ? Stage.MISSING_DRIVING_POLYLINE
                            : Stage.INVALID_DRIVING_POLYLINE);
                }
                throw missingShape;
            }
            if (oneVertex(points)) {
                previousAction = RoutePlan.Turn.UNKNOWN;
                previousWalkCue = "";
                if (transferWalk) {
                    PointNote note = new PointNote(points.get(0), instruction, meters, seconds);
                    if (steps.size() > first && pending.isEmpty()) {
                        RoutePlan.Step previous = steps.get(steps.size() - 1);
                        if (note.meets(previous.geometry.get(previous.geometry.size() - 1))) {
                            steps.set(steps.size() - 1, note.attach(previous, false));
                            continue;
                        }
                    }
                    pending.add(note);
                } else if (meters != 0) {
                    if (mode == RoutePlan.Mode.DRIVING) throw new DrivingGeometryFailure(Stage.SINGLE_POINT_DRIVING_STEP);
                    throw new JSONException("Incomplete road shape");
                } else if (i == rows.length() - 1 && steps.size() > first && roadArrival(step)) {
                    List<Coordinates> lastShape = steps.get(steps.size() - 1).geometry;
                    arrivalConfirmed |= points.get(0).distanceMetersTo(lastShape.get(lastShape.size() - 1)) <= 2;
                }
                continue;
            }
            // AMap's maneuver connects consecutive steps. Its anchor is the preceding step's
            // last vertex; divided carriageways can leave a gap across a U-turn.
            RoutePlan.Step movement = new RoutePlan.Step(mode, instruction, points, meters, seconds).withTurn(previousAction);
            if (mode == RoutePlan.Mode.DRIVING) {
                previousAction = drivingAction(label(step.optJSONObject("navi"), "action"));
                arrivalConfirmed = roadArrival(step);
            } else if (!transferWalk) {
                // Like driving, the v5 walking action is performed AFTER this step's distance.
                // Keep the actual walking/crossing words, including actions without a Maps icon.
                String startCue = steps.size() == first ? label(step, "instruction") : previousWalkCue;
                movement = movement.withEnteringInstruction(startCue);
                JSONObject navi = step.optJSONObject("navi");
                String action = label(navi, "action");
                String auxiliary = label(navi, "assistant_action");
                previousWalkCue = action.isEmpty() ? auxiliary : action;
                previousAction = walkingAction(action);
                arrivalConfirmed = roadArrival(step);
            }
            for (int n = pending.size() - 1; n >= 0; n--) {
                PointNote note = pending.get(n);
                if (!note.meets(points.get(0))) {
                    if (note.meters == 0) continue; // Unplaced, zero-length arrival marker.
                    throw new JSONException("Disconnected transfer point");
                }
                movement = note.attach(movement, true);
            }
            pending.clear();
            steps.add(movement);
        }
        if (!pending.isEmpty()) addPointTransfer(transfer, pending, steps, first);
        return arrivalConfirmed;
    }

    private static void addPointTransfer(JSONObject walking, List<PointNote> notes, List<RoutePlan.Step> steps,
                                         int first) throws JSONException {
        boolean pointOnlyBlock = steps.size() == first;
        Coordinates firstPoint = null;
        long pointMeters = 0;
        int blockMeters = RoutePlanner.optionalMeters(walking, "distance");
        Coordinates origin = null, destination = null;
        for (PointNote note : notes) {
            if (note.meters == 0) continue;
            if (firstPoint == null) {
                firstPoint = note.point;
                origin = transferEndpoint(walking, "origin");
                destination = transferEndpoint(walking, "destination");
                if (origin != null && destination != null
                        && origin.distanceMetersTo(destination) > RoutePlan.TRANSFER_POINT_TOLERANCE_METERS) {
                    throw new JSONException("Disconnected transfer endpoints");
                }
            }
            pointMeters += note.meters;
            boolean needsEndpoints = Math.max(pointMeters, blockMeters) > RoutePlan.TRANSFER_POINT_TOLERANCE_METERS;
            if (!pointOnlyBlock || !note.meets(firstPoint) || note.meters < 0
                    || note.meters > RoutePlan.TRANSFER_POINT_TOLERANCE_METERS
                    || (origin != null && !note.meets(origin)) || (destination != null && !note.meets(destination))
                    || needsEndpoints && (origin == null || destination == null)) {
                throw new JSONException("Unanchored transfer point");
            }
            // AMap can give a 1 m maneuver and a 52 m station walk at the same two endpoints.
            // Keep each instruction's distance; assign the block total exactly once to its group.
            RoutePlan.Step step = new RoutePlan.Step(RoutePlan.Mode.WALKING, note.text,
                    Collections.singletonList(note.point), note.meters, note.seconds);
            if (blockMeters >= 0) step = step.withDistanceContribution(steps.size() == first ? blockMeters : 0);
            steps.add(step);
        }
    }

    private static Coordinates transferEndpoint(JSONObject walking, String field) throws JSONException {
        String encoded = label(walking, field);
        if (encoded.isEmpty()) return null;
        List<Coordinates> points = RoutePlanner.polyline(encoded);
        if (points.size() != 1) throw new JSONException("Invalid transfer endpoint");
        return points.get(0);
    }

    private static boolean roadArrival(JSONObject step) {
        return "到达目的地".equals(label(step.optJSONObject("navi"), "assistant_action"));
    }

    private static RoutePlan.Turn walkingAction(String action) {
        return switch (action) {
            case "向左前方行走" -> RoutePlan.Turn.SLIGHT_LEFT;
            case "向右前方行走" -> RoutePlan.Turn.SLIGHT_RIGHT;
            case "向左后方行走" -> RoutePlan.Turn.SHARP_LEFT;
            case "向右后方行走" -> RoutePlan.Turn.SHARP_RIGHT;
            case "向左转", "向左转弯" -> RoutePlan.Turn.LEFT;
            case "向右转", "向右转弯" -> RoutePlan.Turn.RIGHT;
            default -> drivingAction(action);
        };
    }

    private static RoutePlan.Turn drivingAction(String action) {
        return switch (action) {
            case "直行" -> RoutePlan.Turn.STRAIGHT;
            case "左转" -> RoutePlan.Turn.LEFT;
            case "右转" -> RoutePlan.Turn.RIGHT;
            case "向左前方行驶" -> RoutePlan.Turn.SLIGHT_LEFT;
            case "向右前方行驶" -> RoutePlan.Turn.SLIGHT_RIGHT;
            case "向左后方行驶" -> RoutePlan.Turn.SHARP_LEFT;
            case "向右后方行驶" -> RoutePlan.Turn.SHARP_RIGHT;
            case "左转调头" -> RoutePlan.Turn.U_TURN_LEFT;
            case "靠左" -> RoutePlan.Turn.KEEP_LEFT;
            case "靠右" -> RoutePlan.Turn.KEEP_RIGHT;
            case "进入环岛" -> RoutePlan.Turn.ENTER_ROUNDABOUT;
            case "离开环岛" -> RoutePlan.Turn.EXIT_ROUNDABOUT;
            default -> RoutePlan.Turn.UNKNOWN;
        };
    }

    private static boolean oneVertex(List<Coordinates> points) {
        Coordinates first = points.get(0);
        for (Coordinates point : points) {
            if (point.latitude != first.latitude || point.longitude != first.longitude) return false;
        }
        return true;
    }

    /** AMap can place a transfer instruction at a vertex already in the neighbouring walk.
     * Keep its wording and metres, without drawing a new line to the stop. */
    private static final class PointNote {
        final Coordinates point;
        final String text;
        final int meters;
        final int seconds;

        PointNote(Coordinates point, String text, int meters, int seconds) {
            this.point = point;
            this.text = text;
            this.meters = meters;
            this.seconds = seconds;
        }

        boolean meets(Coordinates endpoint) {
            return point.distanceMetersTo(endpoint) <= RoutePlan.TRANSFER_POINT_TOLERANCE_METERS;
        }

        RoutePlan.Step attach(RoutePlan.Step movement, boolean before) {
            String combined = movement.instruction;
            if (!text.isEmpty() && !text.equals(combined)) {
                combined = combined.isEmpty() ? text : before ? text + "，" + combined : combined + "，" + text;
            }
            int distance = movement.distanceMeters;
            if (meters > 0) {
                long total = (long) movement.displayDistanceMeters() + meters;
                if (total > Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid transfer distance");
                distance = (int) total;
            }
            long totalSeconds = (long) movement.durationSeconds + seconds;
            int duration = movement.durationSeconds >= 0 && seconds >= 0 && totalSeconds <= Integer.MAX_VALUE
                    ? (int) totalSeconds : -1;
            return new RoutePlan.Step(movement.mode, combined, movement.geometry, distance, duration);
        }
    }

    private static boolean addTransitSegments(JSONArray segments, List<RoutePlan.Step> steps,
                                              String lineCity) throws JSONException {
        boolean inService = true;
        for (int i = 0; i < segments.length(); i++) {
            JSONObject segment = segments.getJSONObject(i);
            int before = steps.size();
            JSONObject walking = part(segment, "walking");
            if (walking != null) {
                JSONArray walkSteps = walking.optJSONArray("steps");
                if (walkSteps != null && walkSteps.length() > 0) {
                    addRoadSteps(walkSteps, RoutePlan.Mode.WALKING, steps, walking);
                    int blockSeconds = duration(walking);
                    if (blockSeconds >= 0) {
                        // v5 commonly provides only the transfer's total. Preserve it once
                        // in the group sum without assigning a fabricated time to a maneuver.
                        for (int j = before; j < steps.size(); j++) {
                            RoutePlan.Step walk = steps.get(j);
                            steps.set(j, new RoutePlan.Step(walk.mode, walk.instruction, walk.geometry, "", "", "",
                                    walk.distanceMeters, walk.durationSeconds, RoutePlan.Vehicle.UNKNOWN, -1, "", -1,
                                    j == before ? blockSeconds : 0, Collections.emptyList())
                                    .withDistanceContribution(walk.distanceContributionMeters));
                        }
                    }
                } else if (!"0".equals(walking.optString("distance"))) {
                    throw new JSONException("Missing walking geometry");
                }
            }
            JSONObject bus = part(segment, "bus");
            if (bus != null) {
                JSONArray lines = bus.getJSONArray("buslines");
                if (lines.length() > 0) {
                    // Lines in this array are substitutes for a single ride, not successive transfers.
                    JSONObject line = lines.getJSONObject(0);
                    // Off-hours v5 responses can include daytime lines and the normal journey
                    // duration, excluding the overnight wait. Keep these alternatives as previews.
                    if (line.optInt("bustimetag", -1) == 2 || label(line, "bus_time_tips").contains("不在运营时间内")) {
                        inService = false;
                    }
                    String name = label(line, "name");
                    String from = label(line.optJSONObject("departure_stop"), "name");
                    String to = label(line.optJSONObject("arrival_stop"), "name");
                    String ride = from.isEmpty() || to.isEmpty() ? name : (name + " " + from + " → " + to).trim();
                    RoutePlan.Step trip = RoutePlanner.ride(ride, geometry(line), name, from, to,
                            RoutePlanner.optionalMeters(line, "distance"), duration(line),
                            vehicle(label(line, "type")), RoutePlanner.lineColor(label(line, "uicolor")), stopCount(line),
                            viaStops(line.optJSONArray("via_stops")), lineCity, label(line, "id"), "");
                    steps.add(trip);
                }
            }
            JSONObject railway = part(segment, "railway");
            if (railway != null) {
                // Station coordinates alone cannot reconstruct the track.
                String train = label(railway, "name");
                steps.add(RoutePlanner.ride(train, geometry(railway), train,
                        label(railway.optJSONObject("departure_stop"), "name"),
                        label(railway.optJSONObject("arrival_stop"), "name"),
                        RoutePlanner.optionalMeters(railway, "distance"), RoutePlanner.optionalInteger(railway, "time"),
                        RoutePlan.Vehicle.TRAIN, -1, stopCount(railway), viaStops(railway.optJSONArray("via_stops")),
                        lineCity, label(railway, "id"), ""));
            }
            JSONObject taxi = part(segment, "taxi");
            if (taxi != null) {
                steps.add(new RoutePlan.Step(RoutePlan.Mode.DRIVING, "乘出租车",
                        geometry(taxi), RoutePlanner.optionalMeters(taxi, "distance"),
                        RoutePlanner.optionalInteger(taxi, "drivetime")));
            }
            if (steps.size() == before && (walking == null || !"0".equals(walking.optString("distance")))) {
                throw new JSONException("Empty transit segment");
            }
        }
        return inService;
    }

    private static int stopCount(JSONObject line) {
        int via = RoutePlanner.optionalInteger(line, "via_num");
        return via >= 0 && via < Integer.MAX_VALUE ? via + 1 : -1;
    }

    private static List<RoutePlan.Stop> viaStops(JSONArray rows) {
        if (rows == null || rows.length() > RoutePlan.MAX_VIA_STOPS) return Collections.emptyList();
        List<RoutePlan.Stop> stops = new ArrayList<>(rows.length());
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            Coordinates point = null;
            String location = label(row, "location");
            if (!location.isEmpty()) {
                try {
                    List<Coordinates> points = RoutePlanner.polyline(location);
                    if (points.size() == 1) point = points.get(0);
                } catch (IllegalArgumentException malformed) {
                    // Keep this row's name and index. Its neighbours may still be exact.
                }
            }
            stops.add(new RoutePlan.Stop(label(row, "name"), point));
        }
        return stops;
    }

    private static int duration(JSONObject step) {
        int seconds = RoutePlanner.optionalInteger(step.optJSONObject("cost"), "duration");
        return seconds >= 0 ? seconds : RoutePlanner.optionalInteger(step, "duration");
    }

    private static RoutePlan.Vehicle vehicle(String type) {
        // The v5 bus segment uses the transit busline types from Direction v3.
        if (type.endsWith("线路")) type = type.substring(0, type.length() - 2);
        return switch (type) {
            case "地铁", "轻轨", "磁悬浮列车" -> RoutePlan.Vehicle.METRO;
            case "有轨电车" -> RoutePlan.Vehicle.TRAM;
            case "轮渡" -> RoutePlan.Vehicle.FERRY;
            case "普通公交", "公交", "公共汽车", "无轨电车", "旅游专线", "机场大巴", "社区专车", "快速公交" -> RoutePlan.Vehicle.BUS;
            default -> RoutePlan.Vehicle.UNKNOWN;
        };
    }

    // Optional segment blocks may be absent or represented by an empty object, array or string.
    private static JSONObject part(JSONObject segment, String name) throws JSONException {
        if (segment.isNull(name)) return null;
        Object value = segment.get(name);
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            return object.length() == 0 ? null : object;
        }
        if ((value instanceof JSONArray && ((JSONArray) value).length() == 0) || "".equals(value)) return null;
        throw new JSONException("Invalid transit segment");
    }

    // AMap v5 nests the shape in the optional polyline field group on transit legs.
    // Driving and walking steps may return the coordinate string directly.
    private static List<Coordinates> geometry(JSONObject leg) throws JSONException {
        Object field = leg.get("polyline");
        if (field instanceof JSONObject) field = ((JSONObject) field).get("polyline");
        if (!(field instanceof String)) throw new JSONException("Missing route geometry");
        return RoutePlanner.polyline((String) field);
    }

    private static String label(JSONObject value, String field) {
        if (value == null) return "";
        Object text = value.opt(field);
        return text instanceof String ? ((String) text).trim() : "";
    }
}
