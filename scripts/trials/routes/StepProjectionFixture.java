package com.ypemc.mapferry.hook;

import java.util.ArrayList;
import java.util.List;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.RoutePlan;

/** Read step titles and shared-polyline vertex offsets through Maps' preview models on ART. */
public final class StepProjectionFixture {
    private StepProjectionFixture() {}

    public static void verify(Object trip, RoutePlan plan, Object description) throws ReflectiveOperationException {
        Class<?> type = trip.getClass();
        equal(1, type.getMethod("r").invoke(trip));
        Object leg = type.getMethod("s", int.class).invoke(trip, 0);
        Object[] groups = (Object[]) leg.getClass().getMethod("i").invoke(leg);
        boolean transit = plan.mode == RoutePlan.Mode.TRANSIT;
        List<Object> sourceSteps = new ArrayList<>();
        int first = 0;
        for (Object group : groups) {
            int size = (Integer) group.getClass().getMethod("l").invoke(group);
            for (int i = 0; i < size; i++) sourceSteps.add(model(group, i));
            int groupMeters = plan.distanceMeters;
            if (transit) {
                groupMeters = 0;
                for (int i = first; i < first + size; i++) {
                    RoutePlan.Step member = plan.steps.get(i);
                    groupMeters += member.distanceContributionMeters >= 0
                            ? member.distanceContributionMeters : member.displayDistanceMeters();
                }
            }
            Object summary = group.getClass().getMethod("q").invoke(group);
            equal(groupMeters, field(field(summary, "e"), "c"));
            first += size;
        }
        equal(plan.steps.size() + (transit ? 0 : 1), sourceSteps.size());
        if (!transit) equal(1, groups.length);
        Object[] rendered = (Object[]) field(description, "j");
        if (!transit) equal(plan.steps.size() + 1, rendered.length);
        int vertex = -1;
        long previousLat = Long.MIN_VALUE, previousLon = Long.MIN_VALUE;
        for (int i = 0; i < plan.steps.size(); i++) {
            RoutePlan.Step expected = plan.steps.get(i);
            int previousEnd = vertex;
            int start = -1;
            for (Coordinates point : expected.geometry) {
                Coordinates wgs = point.toWgs84();
                long lat = Math.round(wgs.latitude * 1e7), lon = Math.round(wgs.longitude * 1e7);
                if (lat != previousLat || lon != previousLon) vertex++;
                previousLat = lat;
                previousLon = lon;
                if (start < 0) start = vertex;
            }
            Object step = transit ? sourceSteps.get(i) : rendered[i];
            String instructions = field(step, "q").toString();
            if (expected.mode == RoutePlan.Mode.TRANSIT) {
                equal(true, instructions.contains(expected.instruction));
                equal(true, instructions.contains(expected.departureStop));
                equal(true, instructions.contains(expected.arrivalStop));
            } else {
                equal(expected.instruction, instructions);
            }
            int maneuverVertex = i > 0 && expected.turn != RoutePlan.Turn.UNKNOWN ? previousEnd : start;
            equal(maneuverVertex, field(step, "j"));
            equal(expected.displayDistanceMeters(), field(sourceSteps.get(i), "k"));
            if (!transit) equal(expected.displayDistanceMeters(), field(rendered[i + 1], "k"));
            if (!transit) equal(false, "DESTINATION".equals(((Enum<?>) field(step, "c")).name()));
            if (expected.mode == RoutePlan.Mode.DRIVING && expected.turn == RoutePlan.Turn.RIGHT) {
                equal("TURN", ((Enum<?>) field(step, "c")).name());
                equal("SIDE_RIGHT", ((Enum<?>) field(step, "d")).name());
                equal("TURN_NORMAL", ((Enum<?>) field(step, "e")).name());
            }
        }
        if (!transit) {
            Object last = rendered[rendered.length - 1];
            equal(vertex, field(last, "j"));
            equal("DESTINATION", ((Enum<?>) field(last, "c")).name());
        }
    }

    private static Object model(Object group, int index) throws ReflectiveOperationException {
        return group.getClass().getMethod("m", int.class, int.class, int.class).invoke(group, index, 0, index);
    }

    private static Object field(Object o, String name) throws ReflectiveOperationException {
        return o.getClass().getField(name).get(o);
    }

    private static void equal(Object expected, Object value) {
        if (!expected.equals(value)) throw new AssertionError("Unexpected native route step field: " + value);
    }
}
