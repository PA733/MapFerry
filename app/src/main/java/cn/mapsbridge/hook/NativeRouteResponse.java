package cn.mapsbridge.hook;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.UUID;
import java.util.List;

import cn.mapsbridge.hook.NativePlaceResponse.Wire;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.RoutePlan;

/** Local GetDirections preview response for the verified Maps 26.49 protocol. */
final class NativeRouteResponse {
    private static final String DRIVE_ID_PREFIX = "mapsbridge-drive-" + UUID.randomUUID() + "/";

    private NativeRouteResponse() {}

    static boolean isProviderDriveTrip(String tripId) {
        return tripId != null && tripId.startsWith(DRIVE_ID_PREFIX);
    }

    static byte[] build(List<RoutePlan> plans, byte[] originWaypoint, Coordinates origin,
                        byte[] destinationWaypoint, Coordinates destination, List<Integer> tabModes, int selectedTab) {
        if (plans.isEmpty() || plans.size() > RoutePlan.Mode.values().length * RoutePlan.MAX_ALTERNATIVES) {
            throw new IllegalArgumentException("Unexpected number of route alternatives");
        }
        Wire directions = new Wire(); // cqzc
        directions.message(1, resolvedWaypoint(originWaypoint, origin));
        directions.message(1, resolvedWaypoint(destinationWaypoint, destination));
        directions.integer(3, 0); // recommended trip index
        directions.integer(4, 0); // cjnj.SUCCESS
        EnumMap<RoutePlan.Mode, Integer> counts = new EnumMap<>(RoutePlan.Mode.class);
        // One cjnm indexes every trip, across modes. wfq.a filters and reindexes that list
        // for the selected tab while keeping each trip's original compact-polyline index.
        Wire group = new Wire();
        NativeRouteColors colors = new NativeRouteColors(plans);
        List<String> tripIds = new ArrayList<>(plans.size());
        String queryId = UUID.randomUUID().toString();
        for (int i = 0; i < plans.size(); i++) {
            RoutePlan plan = plans.get(i);
            int count = counts.getOrDefault(plan.mode, 0) + 1;
            if (count > RoutePlan.MAX_ALTERNATIVES || plan.provider != plans.get(0).provider) {
                throw new IllegalArgumentException("Inconsistent route alternatives");
            }
            counts.put(plan.mode, count);
            int[] starts = new int[plan.steps.size()];
            int[] ends = new int[starts.length];
            directions.message(8, shape(plan, starts, ends));
            Wire trip = NativeRouteTrip.build(plan, starts, ends, i, colors);
            if (!tabModes.isEmpty() || plan.mode == RoutePlan.Mode.DRIVING) {
                String id = queryId + "-" + i;
                if (plan.mode == RoutePlan.Mode.DRIVING) id = DRIVE_ID_PREFIX + id;
                if (!tabModes.isEmpty()) tripIds.add(id);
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

    // Echo the two request cjur messages locally. Their identity and display names must
    // stay associated with the original host waypoints when switching travel modes.
    private static Wire resolvedWaypoint(byte[] original, Coordinates geographic) {
        if (original == null || original.length == 0) throw new IllegalArgumentException("Missing route endpoint");
        Wire waypoint = new Wire();
        waypoint.write(original, 0, original.length);
        // A My location request may originally contain just its source kind. The route
        // response resolves it to the same foreground fix used to query the provider.
        Coordinates wgs = geographic.toWgs84();
        Wire point = new Wire();
        point.number(3, wgs.latitude);
        point.number(4, wgs.longitude);
        waypoint.message(3, point); // protobuf merges message fields with the original cjur
        Wire resolved = new Wire(); // cjum
        resolved.message(1, waypoint);
        Wire result = new Wire(); // cjus
        result.message(1, resolved);
        return result;
    }

    // bjlt.b decodes cqza as two delta-coded sint32 lists in latitude, longitude
    // order. The origin for both accumulators is zero. yho.f indexes this table.
    private static Wire shape(RoutePlan plan, int[] starts, int[] ends) {
        Wire shape = new Wire();
        int previousLat = 0, previousLon = 0, count = 0;
        for (int stepIndex = 0; stepIndex < plan.steps.size(); stepIndex++) {
            List<Coordinates> geometry = plan.steps.get(stepIndex).geometry;
            for (int i = 0; i < geometry.size(); i++) {
                Coordinates point = geometry.get(i).toWgs84();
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
        return shape;
    }

    private static int zigZag(int delta) {
        return (delta << 1) ^ (delta >> 31);
    }
}
