package cn.mapsbridge.hook;

import java.util.List;

import cn.mapsbridge.hook.NativePlaceResponse.Wire;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.RoutePlan;

/** Maps 26.49 TransitVehicleDetails inside a transit step group (cjrz field 6). */
final class NativeRouteTransit {
    private NativeRouteTransit() { }

    static boolean canGuide(RoutePlan plan) {
        if (plan.mode != RoutePlan.Mode.TRANSIT || plan.estimatedArrivalEpochSeconds <= 0) return false;
        boolean hasRide = false;
        for (RoutePlan.Step step : plan.steps) {
            if (step.mode == RoutePlan.Mode.WALKING) continue;
            if (step.mode != RoutePlan.Mode.TRANSIT || step.departureStop.isEmpty()
                    || step.arrivalStop.isEmpty() || step.lineName.isEmpty() || step.durationSeconds < 0) return false;
            hasRide = true;
        }
        return hasRide;
    }

    /** xun.m gates Live Trips using the itinerary ETA. It is independent of boarding times. */
    static void writeGuidanceSummary(Wire summary, RoutePlan plan) {
        Wire times = new Wire();
        if (canGuide(plan)) {
            times.message(5, localTime(plan.estimatedArrivalEpochSeconds - plan.durationSeconds));
            times.message(6, localTime(plan.estimatedArrivalEpochSeconds));
        } else {
            // The native group parser needs both messages. Leave timestamps and
            // timezones absent. xun.m still rejects this alternative for guidance.
            times.message(5, new Wire());
            times.message(6, new Wire());
        }
        summary.message(6, times);
    }

    private static Wire localTime(long epochSeconds) {
        Wire time = new Wire();
        time.integer64(1, epochSeconds);
        time.text(2, "Asia/Shanghai"); // ccbs.d: route timezone used by native formatters
        return time;
    }

    /** The transit alternatives card reads its line chips from the trip summary, independently of its legs. */
    static void writeSummary(Wire summary, RoutePlan plan, NativeRouteColors colors) {
        boolean hasGroup = false;
        RoutePlan.Mode previous = null;
        for (RoutePlan.Step step : plan.steps) {
            boolean ride = step.mode == RoutePlan.Mode.TRANSIT;
            if (!ride && step.mode == previous) continue;
            previous = step.mode;
            Wire icon = NativeTransitIcons.component(step);
            if (icon == null && (!ride || step.lineName.isEmpty())) continue;
            if (hasGroup) {
                Wire separator = new Wire();
                separator.integer(1, 9); // cjrb.TRANSIT_GROUP_SEPARATOR
                summary.message(15, separator);
            }
            if (icon != null) summary.message(15, icon);
            if (ride && !step.lineName.isEmpty()) summary.message(15, lineLabel(step.lineName, colors.rgb(step)));
            hasGroup = true;
        }
    }

    static void write(Wire group, RoutePlan.Step step, int rgb, boolean liveTransit) {
        List<RoutePlan.Stop> stations = TransitStopPositions.project(step);
        Wire vehicle = new Wire();
        if (liveTransit) {
            // With no real-time status message, Maps sets has_realtime=false in Live Trips.
            vehicle.integer(7, switch (step.vehicle) {
                case BUS -> 2;
                case METRO -> 273;
                case TRAM -> 274;
                case TRAIN -> 1;
                case FERRY -> 3;
                case PLANE -> 5;
                case UNKNOWN -> 0;
            });
            vehicle.text(15, ""); // no Google vehicle/run tracking token
        }
        vehicle.text(4, NativeRouteColors.hex(rgb)); // cjtj.g: line and stop marker colour
        Wire icon = NativeTransitIcons.component(step);
        if (icon != null) vehicle.message(23, icon);
        vehicle.message(1, stop(step.departureStop, step.geometry.get(0)));
        vehicle.message(2, stop(step.arrivalStop, step.geometry.get(step.geometry.size() - 1)));
        for (RoutePlan.Stop via : stations) vehicle.message(8, stop(via.name, via.location));
        Wire line = new Wire();
        if (icon != null) line.message(1, icon);
        if (!step.lineName.isEmpty()) line.message(1, lineLabel(step.lineName, rgb));
        // Maps always counts the alighting stop. Explain an incomplete list next
        // to the direction without renaming either endpoint or the line.
        String heading = step.headsign;
        if (stations.isEmpty() && step.stopCount != 1) {
            String note = step.stopCount > 1 ? "共" + step.stopCount + "站，仅列下车站" : "中间站未知，仅计下车站";
            heading = heading.isEmpty() ? note : heading + "（" + note + "）";
        }
        if (!heading.isEmpty()) line.message(1, label(7, heading));
        String stops = stopLabel(step);
        if (!stops.isEmpty()) line.message(1, label(2, stops)); // cjrb.RAW_TEXT
        // The transit list reads the last block even for a single ride with no transfers.
        Wire block = new Wire();
        block.message(1, line);
        // Index zero is boarding. The alighting index also gives Maps its native stop count.
        block.integer(3, 0);
        block.integer(4, stations.size() + 1);
        if (step.durationSeconds >= 0) {
            Wire duration = NativeRouteTrip.duration(step.durationSeconds);
            vehicle.message(18, duration);
            block.message(5, duration); // aaoj.bB formats the ride duration for its detail row
        } else if (liveTransit) {
            // Unknown duration. Only the structural message belongs in the vehicle,
            // with no numeric value or user-visible duration in the boarding block.
            vehicle.message(18, new Wire());
        }
        if (step.stopCount > 0) vehicle.integer(3, step.stopCount);
        else if (!stations.isEmpty()) vehicle.integer(3, stations.size() + 1);
        vehicle.message(13, block);
        group.message(6, vehicle);
    }

    private static Wire stop(String name, Coordinates geometryEndpoint) {
        Coordinates endpoint = geometryEndpoint.toWgs84();
        Wire point = new Wire();
        point.number(3, endpoint.latitude);
        point.number(4, endpoint.longitude);
        Wire stop = new Wire();
        if (!name.isEmpty()) stop.text(1, name);
        stop.message(5, point);
        // The 26.49 boarding-details binder parses this even when the stop is
        // absent. The native coordinate-only identity parses but fails bkal.s.
        stop.text(7, "0x0:0x0");
        return stop;
    }

    static String instruction(RoutePlan.Step step) {
        String instruction = step.instruction;
        if (instruction.contains(step.departureStop) && instruction.contains(step.arrivalStop)) return instruction;
        String stops = stopLabel(step);
        return instruction.isEmpty() ? stops : instruction + "（" + stops + "）";
    }

    private static String stopLabel(RoutePlan.Step step) {
        if (step.departureStop.isEmpty()) return step.arrivalStop.isEmpty() ? "" : step.arrivalStop + "下车";
        if (step.arrivalStop.isEmpty()) return step.departureStop + "上车";
        return step.departureStop + " → " + step.arrivalStop;
    }

    private static Wire lineLabel(String name, int rgb) {
        Wire text = new Wire();
        text.text(1, name);
        text.text(3, NativeRouteColors.hex(rgb)); // Maps ykd.a badge background
        text.text(4, NativeRouteColors.foreground(rgb)); // ykd.b badge foreground
        Wire component = new Wire();
        component.integer(1, 5); // cjrb.LINE
        component.message(2, text);
        return component;
    }

    private static Wire label(int kind, String name) {
        Wire text = new Wire();
        text.text(1, name);
        Wire component = new Wire();
        component.integer(1, kind);
        component.message(2, text);
        return component;
    }

}
