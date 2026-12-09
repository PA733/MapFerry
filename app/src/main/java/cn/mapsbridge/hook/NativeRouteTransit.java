package cn.mapsbridge.hook;

import cn.mapsbridge.hook.NativePlaceResponse.Wire;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.RoutePlan;

/** Maps 26.49 TransitVehicleDetails inside a transit step group (cjrz field 6). */
final class NativeRouteTransit {
    private NativeRouteTransit() { }
    // Identifies just our count-only groups in the details formatter, including copies made by Maps.
    static final String COUNT_ONLY_PREFIX = "mapsbridge-count-" + java.util.UUID.randomUUID() + "/";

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

    static void write(Wire group, RoutePlan.Step step, int rgb) {
        if ((step.stopCount >= 0 && step.stopCount != step.viaStops.size() + 1)
                || (step.stopCount < 0 && step.viaStops.isEmpty())) {
            group.text(5, COUNT_ONLY_PREFIX + java.util.UUID.randomUUID());
        }
        Wire vehicle = new Wire();
        vehicle.text(4, NativeRouteColors.hex(rgb)); // cjtj.g: line and stop marker colour
        Wire icon = NativeTransitIcons.component(step);
        if (icon != null) vehicle.message(23, icon);
        vehicle.message(1, stop(step.departureStop, step.geometry.get(0)));
        vehicle.message(2, stop(step.arrivalStop, step.geometry.get(step.geometry.size() - 1)));
        for (RoutePlan.Stop via : step.viaStops) vehicle.message(8, stop(via.name, via.location));
        Wire line = new Wire();
        if (icon != null) line.message(1, icon);
        if (!step.lineName.isEmpty()) line.message(1, lineLabel(step.lineName, rgb));
        // The boarding-header factory reads the HEADING component via yka.p.
        if (!step.headsign.isEmpty()) line.message(1, label(7, step.headsign));
        String stops = stopLabel(step);
        if (!stops.isEmpty()) line.message(1, label(2, stops)); // cjrb.RAW_TEXT
        // The transit list reads the last block even for a single ride with no transfers.
        Wire block = new Wire();
        block.message(1, line);
        // The block spans boarding (index 0), the genuine intermediate stations and alighting.
        // aaoj.bA bounds this range by the number of stations actually present in the message.
        block.integer(3, 0);
        block.integer(4, step.viaStops.size() + 1);
        if (step.durationSeconds >= 0) {
            Wire duration = NativeRouteTrip.duration(step.durationSeconds);
            vehicle.message(18, duration);
            block.message(5, duration); // aaoj.bB formats the ride duration for its detail row
        }
        if (step.stopCount >= 0) vehicle.integer(3, step.stopCount);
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
