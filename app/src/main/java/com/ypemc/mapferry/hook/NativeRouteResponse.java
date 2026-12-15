package com.ypemc.mapferry.hook;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.UUID;
import java.util.Set;
import java.util.List;
import java.util.Collections;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.ypemc.mapferry.hook.NativePlaceResponse.Wire;
import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Coordinates.Crs;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Local GetDirections response for the verified Maps 26.49 protocol. */
final class NativeRouteResponse {
    private static final String SESSION = UUID.randomUUID() + "/";
    private static final String DRIVE_ID_PREFIX = "mapsbridge-drive-" + SESSION;
    private static final String WALK_ID_PREFIX = "mapsbridge-walk-" + SESSION;
    private static final String TRANSIT_ID_PREFIX = "mapsbridge-transit-" + SESSION;
    private static final String DMS_ANGLE = "(\\d{1,3})[°º]\\s*(\\d{1,2})['′]\\s*(\\d{1,2}(?:\\.\\d+)?)\\s*[\"″]\\s*";
    private static final Pattern DMS_LABEL = Pattern.compile(
            DMS_ANGLE + "([NS])\\s*[,，]?\\s*" + DMS_ANGLE + "([EW])", Pattern.CASE_INSENSITIVE);
    private static final Pattern DECIMAL_LABEL = Pattern.compile(
            "([+-]?\\d{1,2}\\.\\d+)\\s*[,，]\\s*([+-]?\\d{1,3}\\.\\d+)");

    private NativeRouteResponse() {}

    static boolean isProviderDriveTrip(String tripId) {
        return driveTripProvider(tripId) != null;
    }

    static Provider driveTripProvider(String tripId) {
        return tripProvider(tripId, DRIVE_ID_PREFIX);
    }

    private static Provider tripProvider(String tripId, String prefix) {
        if (tripId == null || !tripId.startsWith(prefix)) return null;
        int end = tripId.indexOf('/', prefix.length());
        if (end < 0 || end + 1 == tripId.length()) return null;
        return switch (tripId.substring(prefix.length(), end)) {
            case "AMAP" -> Provider.AMAP;
            case "BAIDU" -> Provider.BAIDU;
            case "OSM" -> Provider.OSM;
            default -> null;
        };
    }

    private static String prefix(RoutePlan.Mode mode) {
        return switch (mode) {
            case DRIVING -> DRIVE_ID_PREFIX;
            case WALKING -> WALK_ID_PREFIX;
            case TRANSIT -> TRANSIT_ID_PREFIX;
        };
    }

    static RoutePlan.Mode navigationTripMode(String tripId) {
        for (RoutePlan.Mode mode : RoutePlan.Mode.values()) {
            String prefix = prefix(mode);
            Provider provider = tripProvider(tripId, prefix);
            if (provider != null) {
                int offset = prefix.length() + provider.name().length();
                if (tripId.startsWith("/guidance/", offset) && tripId.length() > offset + "/guidance/".length()) return mode;
            }
        }
        return null;
    }

    static Provider navigationTripProvider(String tripId) {
        RoutePlan.Mode mode = navigationTripMode(tripId);
        return mode == null ? null : tripProvider(tripId, prefix(mode));
    }

    static byte[] build(List<RoutePlan> plans, byte[] originWaypoint, Coordinates origin,
                        byte[] destinationWaypoint, Coordinates destination, List<Integer> tabModes, int selectedTab) {
        return build(plans, originWaypoint, origin, destinationWaypoint, destination, tabModes, selectedTab, false);
    }

    // Navigation is opt-in. Each alternative independently qualifies for driving guidance.
    static byte[] build(List<RoutePlan> plans, byte[] originWaypoint, Coordinates origin,
                        byte[] destinationWaypoint, Coordinates destination, List<Integer> tabModes, int selectedTab,
                        boolean includeDrivingGuidance) {
        return build(plans, originWaypoint, origin, destinationWaypoint, destination, tabModes, selectedTab,
                includeDrivingGuidance, null);
    }

    static byte[] build(List<RoutePlan> plans, byte[] originWaypoint, Coordinates origin,
                        byte[] destinationWaypoint, Coordinates destination, List<Integer> tabModes, int selectedTab,
                        boolean includeDrivingGuidance, Consumer<String> guidedId) {
        return build(plans, originWaypoint, origin, destinationWaypoint, destination, tabModes, selectedTab,
                includeDrivingGuidance ? Collections.singleton(RoutePlan.Mode.DRIVING) : Collections.emptySet(), guidedId);
    }

    static byte[] build(List<RoutePlan> plans, byte[] originWaypoint, Coordinates origin,
                        byte[] destinationWaypoint, Coordinates destination, List<Integer> tabModes, int selectedTab,
                        Set<RoutePlan.Mode> navigationModes, Consumer<String> guidedId) {
        return encode(plans, originWaypoint, origin, destinationWaypoint, destination, tabModes,
                selectedTab, navigationModes, null, guidedId, Crs.WGS84);
    }

    static byte[] buildPreview(List<RoutePlan> plans, NativeRouteRequest request,
                               Set<RoutePlan.Mode> navigationModes, Consumer<String> guidedId, Crs crs) {
        return encode(plans, request.originWaypoint, request.origin, request.destinationWaypoint, request.destination,
                request.tabModes, request.selectedTab, navigationModes, null, guidedId, crs);
    }

    static byte[] buildReroute(List<RoutePlan> alternatives, NativeRouteRequest request, BiConsumer<String, RoutePlan> issued) {
        return buildReroute(alternatives, request, issued, Crs.WGS84);
    }

    static byte[] buildReroute(List<RoutePlan> alternatives, NativeRouteRequest request,
                               BiConsumer<String, RoutePlan> issued, Crs crs) {
        // The user did not select an alternative for this new origin. Deliver the first complete
        // plan for the same mode in provider order so the host receives a single recommended replacement.
        for (RoutePlan plan : alternatives) {
            if (plan.mode == request.selectedMode() && (plan.mode == RoutePlan.Mode.TRANSIT
                    ? NativeRouteTransit.canGuide(plan) : NativeRouteTrip.roadGuidance(plan) != null)) {
                return encode(Collections.singletonList(plan), request.originWaypoint, request.origin,
                        request.destinationWaypoint, request.destination, Collections.emptyList(), -1,
                        Collections.singleton(plan.mode), issued, null, crs);
            }
        }
        throw new IllegalArgumentException("Missing route guidance");
    }

    static byte[] noRoutes(NativeRouteRequest request) {
        return noRoutes(request, Crs.WGS84);
    }

    static byte[] noRoutes(NativeRouteRequest request, Crs crs) {
        Wire directions = directions(request.originWaypoint, request.origin, request.destinationWaypoint, request.destination, crs);
        directions.integer(4, 4); // cjnj.NO_ROUTES_FOUND. There is no recommended trip or trip index group.
        if (request.tabModes.isEmpty()) {
            directions.integer(29, NativeRouteTrip.travelMode(request.selectedMode()));
        } else {
            directions.integer(29, 6); // ckpk.MIXED
            directions.message(41, tabs(Collections.emptyList(), Collections.emptyList(), request.tabModes, request.selectedTab));
        }
        return response(directions, Collections.emptyList());
    }

    private static Wire directions(byte[] originWaypoint, Coordinates origin, byte[] destinationWaypoint,
                                   Coordinates destination, Crs crs) {
        Wire directions = new Wire(); // cqzc
        directions.message(1, resolvedWaypoint(originWaypoint, origin.to(crs)));
        Coordinates goal = destination.to(crs);
        directions.message(1, resolvedWaypoint(arrivalWaypoint(destinationWaypoint, destination, goal), goal));
        return directions;
    }

    private static byte[] encode(List<RoutePlan> plans, byte[] originWaypoint, Coordinates origin,
                                 byte[] destinationWaypoint, Coordinates destination, List<Integer> tabModes,
                                 int selectedTab, Set<RoutePlan.Mode> navigationModes, BiConsumer<String, RoutePlan> issued,
                                 Consumer<String> deliveredId, Crs crs) {
        if (plans.isEmpty()) {
            throw new IllegalArgumentException("Unexpected number of route alternatives");
        }
        Wire directions = directions(originWaypoint, origin, destinationWaypoint, destination, crs);
        directions.integer(3, 0); // recommended trip index
        directions.integer(4, 0); // cjnj.SUCCESS
        EnumMap<RoutePlan.Mode, Integer> counts = new EnumMap<>(RoutePlan.Mode.class);
        // One cjnm indexes every trip, across modes. wfq.a filters and reindexes that list
        // for the selected tab while keeping each trip's original compact-polyline index.
        Wire group = new Wire();
        NativeRouteColors colors = new NativeRouteColors(plans);
        List<String> tripIds = new ArrayList<>(plans.size());
        // Live Trips parses the whole transit tab, even when only one trip is eligible.
        boolean liveTransit = navigationModes.contains(RoutePlan.Mode.TRANSIT)
                && plans.stream().anyMatch(NativeRouteTransit::canGuide);
        boolean fixedOrigin = NativeRouteRequest.fixedWaypoint(originWaypoint);
        String queryId = UUID.randomUUID().toString();
        for (int i = 0; i < plans.size(); i++) {
            RoutePlan plan = plans.get(i);
            int count = counts.getOrDefault(plan.mode, 0) + 1;
            if (count > RoutePlan.maxAlternatives(plan.provider, plan.mode) || plan.provider != plans.get(0).provider) {
                throw new IllegalArgumentException("Inconsistent route alternatives");
            }
            counts.put(plan.mode, count);
            int[] starts = new int[plan.steps.size()];
            int[] ends = new int[starts.length];
            directions.message(8, shape(plan, starts, ends, crs));
            boolean authorized = navigationModes.contains(plan.mode);
            NativeRouteTrip.Guidance roadGuidance = authorized ? NativeRouteTrip.roadGuidance(plan) : null;
            boolean transitGuidance = liveTransit && NativeRouteTransit.canGuide(plan);
            boolean guided = roadGuidance != null || transitGuidance;
            Wire trip = NativeRouteTrip.build(plan, starts, ends, i, colors, roadGuidance, liveTransit, crs);
            // Maps opens the native step map for a complete fixed-origin drive without
            // an upgrade RPC. Actual guidance still requires cues and a granted mode.
            // Keep the ordinary Start/upgrade policy when starting at My location.
            boolean stepMap = fixedOrigin && plan.mode == RoutePlan.Mode.DRIVING;
            trip.integer(42, stepMap || roadGuidance != null ? 4 : 6); // TURN_BY_TURN / TURN_BY_TURN_STEPS
            if (!tabModes.isEmpty() || plan.mode == RoutePlan.Mode.DRIVING || guided) {
                String id = queryId + "-" + i;
                if (plan.mode == RoutePlan.Mode.DRIVING || guided) {
                    id = prefix(plan.mode) + plan.provider.name() + (guided ? "/guidance/" : "/") + id;
                }
                if (!tabModes.isEmpty()) tripIds.add(id);
                if (issued != null) issued.accept(id, plan);
                if (guided && deliveredId != null) deliveredId.accept(id);
                trip.text(49, id); // cjty.H, local reference used by wys.c and wvq.b
            }
            directions.message(2, trip);
            Wire tripIndex = new Wire();
            tripIndex.integer(1, i); // cjnl oneof.trip_index
            group.message(3, tripIndex);
        }
        int mode = NativeRouteTrip.travelMode(plans.get(0).mode);
        if (!tabModes.isEmpty()) {
            directions.message(41, tabs(plans, tripIds, tabModes, selectedTab));
            mode = 6; // ckpk.MIXED
        } else if (counts.size() != 1) {
            throw new IllegalArgumentException("Combined results need their original tab order");
        }
        directions.integer(29, mode);
        directions.message(19, group);
        return response(directions, plans);
    }

    private static byte[] response(Wire directions, List<RoutePlan> plans) {
        Wire tactile = new Wire();
        tactile.message(1, directions);
        Wire response = new Wire();
        response.message(1, tactile);
        NativeTransitIcons.register(response, plans);
        return response.toByteArray();
    }

    // ckoq.c is positional: even an unavailable mode between two supported tabs needs
    // its slot. Each ckon points to an actual trip by ID, preserving the provider's order.
    private static Wire tabs(List<RoutePlan> plans, List<String> tripIds, List<Integer> modes, int selected) {
        if (selected < 0 || selected >= modes.size()) throw new IllegalArgumentException("Missing active tab");
        Wire metadata = new Wire();
        for (int mode : modes) {
            Wire group = new Wire();
            RoutePlan first = null;
            for (int i = 0; i < plans.size(); i++) {
                RoutePlan plan = plans.get(i);
                if (NativeRouteTrip.travelMode(plan.mode) != mode) continue;
                if (first == null) first = plan;
                Wire reference = new Wire(); // ckon
                reference.text(2, tripIds.get(i));
                group.message(1, reference); // ckom
            }
            Wire list = new Wire(); // ckoi
            Wire tab = new Wire(); // ckoo
            if (first != null) {
                // This is the primary group of itineraries matching this tab's mode.
                // An omitted ckom.e becomes UNKNOWN_GROUP and is filtered out by Maps.
                group.integer(2, 2); // xac.PRIMARY_TRAVEL_MODE
                list.message(2, group);
                tab.message(3, NativeRouteTrip.duration(first.durationSeconds));
            }
            // The host distinguishes "queried, no route" (typed list with no groups)
            // from an unsupported slot (oneof unset), e.g. cycling or ride services.
            if (mode == 0 || mode == 2 || mode == 3) tab.message(2, list);
            metadata.message(1, tab);
        }
        metadata.integer(2, selected);
        return metadata;
    }

    /** Attach the selected place's title to its existing Maps waypoint, including its original FeatureID. */
    static byte[] namedWaypoint(byte[] original, String verifiedName) {
        if (verifiedName == null || verifiedName.trim().isEmpty()) return original;
        return withWaypointText(original, 4, verifiedName);
    }

    private static byte[] withWaypointText(byte[] original, int tag, String name) {
        Wire waypoint = new Wire();
        NativeRouteRequest.copyWithoutWaypointField(original, tag, waypoint);
        waypoint.text(tag, name);
        return waypoint.toByteArray();
    }

    private static byte[] arrivalWaypoint(byte[] original, Coordinates destination, Coordinates goal) {
        String title = NativeRouteRequest.waypointTitle(original);
        String label = NativeRouteRequest.waypointText(original, 1);
        if (title == null || title.equals(label)) return original;
        // The 26.49 arrival placemark copies cjur #1 ahead of #4 into cqyu.l,
        // the primary text read by the arrival sheet. An omitted #1 can also leave
        // a coordinate label on the request-side waypoint when Maps merges the response.
        if (label == null || label.trim().isEmpty()) return withWaypointText(original, 1, title);
        // A refresh can echo the previous map coordinates in the generated label.
        boolean generated = coordinateLabelFor(label, destination) || goal != destination && coordinateLabelFor(label, goal);
        return generated ? withWaypointText(original, 1, title) : original;
    }

    static boolean coordinateLabelFor(String label, Coordinates point) {
        if (label == null) return false;
        Matcher dms = DMS_LABEL.matcher(label.trim());
        if (dms.matches()) return sameAngle(dms, 1, point.latitude) && sameAngle(dms, 5, point.longitude);
        Matcher decimal = DECIMAL_LABEL.matcher(label.trim());
        return decimal.matches() && sameRoundedNumber(decimal.group(1), point.latitude)
                && sameRoundedNumber(decimal.group(2), point.longitude);
    }

    private static boolean sameAngle(Matcher match, int index, double signedDegrees) {
        int degrees = Integer.parseInt(match.group(index)), minutes = Integer.parseInt(match.group(index + 1));
        String seconds = match.group(index + 2), direction = match.group(index + 3);
        if (minutes >= 60 || Double.parseDouble(seconds) >= 60) return false;
        boolean negative = direction.equalsIgnoreCase("S") || direction.equalsIgnoreCase("W");
        if (negative != (signedDegrees < 0)) return false;
        return sameRoundedNumber(seconds, (Math.abs(signedDegrees) - degrees) * 3600 - minutes * 60);
    }

    private static boolean sameRoundedNumber(String printed, double actual) {
        int dot = printed.indexOf('.');
        int decimals = dot < 0 ? 0 : printed.length() - dot - 1;
        return Math.abs(Double.parseDouble(printed) - actual) <= 0.5 * Math.pow(10, -decimals) + 1e-7;
    }

    // Echo the two request cjur messages locally. Their identity and display names must
    // stay associated with the original host waypoints when switching travel modes.
    private static Wire resolvedWaypoint(byte[] original, Coordinates position) {
        if (original == null || original.length == 0) throw new IllegalArgumentException("Missing route endpoint");
        Wire waypoint = new Wire();
        // Replace the raw coordinate, retaining the original feature, label and source kind.
        NativeRouteRequest.copyWithoutWaypointField(original, 3, waypoint);
        // A My location request may originally contain just its source kind. The route
        // response resolves it to the same foreground fix used to query the provider.
        Wire point = new Wire();
        point.number(3, position.latitude);
        point.number(4, position.longitude);
        waypoint.message(3, point);
        Wire resolved = new Wire(); // cjum
        resolved.message(1, waypoint);
        Wire result = new Wire(); // cjus
        result.message(1, resolved);
        return result;
    }

    // bjlt.b decodes cqza as two delta-coded sint32 lists in latitude, longitude
    // order. The origin for both accumulators is zero. yho.f indexes this table.
    private static Wire shape(RoutePlan plan, int[] starts, int[] ends, Crs crs) {
        Wire shape = new Wire();
        int previousLat = 0, previousLon = 0, count = 0;
        for (int stepIndex = 0; stepIndex < plan.steps.size(); stepIndex++) {
            List<Coordinates> geometry = plan.steps.get(stepIndex).geometry;
            if (geometry.size() == 1) {
                // A point-only transfer instruction has no line to add between the two rides.
                starts[stepIndex] = -1;
                continue;
            }
            for (int i = 0; i < geometry.size(); i++) {
                Coordinates point = geometry.get(i).to(crs);
                int lat = (int) Math.round(point.latitude * 1e7);
                int lon = (int) Math.round(point.longitude * 1e7);
                if (count == 0 || lat != previousLat || lon != previousLon) {
                    shape.integer(1, zigZag(lat - previousLat));
                    shape.integer(2, zigZag(lon - previousLon));
                    count++;
                    previousLat = lat;
                    previousLon = lon;
                }
                if (i == 0) starts[stepIndex] = count - 1;
            }
            ends[stepIndex] = count - 1;
        }
        if (count < 2) throw new IllegalArgumentException("Empty route shape");
        // Maps needs a maneuver index even for a one-metre transfer. Use the next real
        // movement's start (or the last vertex for a final instruction) for both ends.
        int nextVertex = count - 1;
        for (int i = starts.length - 1; i >= 0; i--) {
            if (starts[i] < 0) {
                starts[i] = nextVertex;
                ends[i] = nextVertex;
            } else {
                nextVertex = starts[i];
            }
        }
        return shape;
    }

    private static int zigZag(int delta) {
        return (delta << 1) ^ (delta >> 31);
    }
}
