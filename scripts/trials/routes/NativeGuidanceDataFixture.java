package com.ypemc.mapferry.hook;

import android.content.Context;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.RoutePlan;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.hook.NativePlaceResponse.Wire;

/** Isolated guidance-cue experiment. Uses only a synthetic, fixed east/north/east itinerary. */
public final class NativeGuidanceDataFixture {
    private static final String[] SPOKEN = {"向东出发", "左转向北", "右转向东", "到达终点"};
    private static final String[] ACTION = {"DEPART", "TURN", "TURN", "DESTINATION"};
    private static final int[] RANGE_END = {0, 15, 15, 0};
    private static final int[] ROAD_SECONDS = {32, 45, 23};

    static void verify(ClassLoader host, Context context) throws Exception {
        Coordinates origin = Coordinates.wgs84(39.9100, 116.4010);
        Coordinates firstTurn = Coordinates.wgs84(39.9100, 116.4030);
        Coordinates secondTurn = Coordinates.wgs84(39.9120, 116.4030);
        Coordinates destination = Coordinates.wgs84(39.9120, 116.4050);
        List<RoutePlan.Step> steps = Arrays.asList(step(origin, firstTurn, 0),
                step(firstTurn, secondTurn, 1).withTurn(RoutePlan.Turn.LEFT),
                step(secondTurn, destination, 2).withTurn(RoutePlan.Turn.RIGHT));
        int distance = 0;
        for (RoutePlan.Step step : steps) distance += step.distanceMeters;
        RoutePlan plan = new RoutePlan(Provider.AMAP, RoutePlan.Mode.DRIVING, distance, 100, steps);
        Wire current = new Wire();
        byte[] actual = RouteResponseArt.waypoint(origin);
        current.write(actual, 0, actual.length);
        current.integer(5, 0);
        current.integer(6, 4);
        byte[] preview = NativeRouteResponse.build(Collections.singletonList(plan),
                current.toByteArray(), origin, RouteResponseArt.waypoint(destination), destination,
                Collections.emptyList(), -1);
        // Missing a cue on arrival is an independent negative control.
        for (int populated : new int[]{3, 4}) {
            int[] count = {0};
            byte[] response = appendAtManeuvers(ByteBuffer.wrap(preview), 0, populated, count);
            equal(4, count[0]);
            Object routes = RouteResponseArt.parseRoutes(host, response);
            Object trip = routes.getClass().getMethod("x", int.class).invoke(routes, 0);
            Object description = RouteResponseArt.describe(host, context, routes, 0, origin, destination);
            Object[] nativeSteps = (Object[]) field(description, "j");
            equal(4, nativeSteps.length);
            for (int i = 0; i < nativeSteps.length; i++) {
                Object step = nativeSteps[i];
                equal(i, field(step, "j"));
                equal(ACTION[i], ((Enum<?>) field(step, "c")).name());
                Object elapsed = field(step, "m");
                equal(i == 0 ? 0L : (long) ROAD_SECONDS[i - 1],
                        elapsed.getClass().getMethod("getSeconds").invoke(elapsed));
                List<?> cues = (List<?>) field(step, "E");
                if (i >= populated) {
                    equal(0, cues.size());
                    continue;
                }
                equal(1, cues.size());
                Object cue = cues.get(0);
                equal("ACT", ((Enum<?>) field(cue, "a")).name());
                equal(SPOKEN[i], cue.getClass().getMethod("b").invoke(cue));
                equal(RANGE_END[i], field(cue, "b"));
                equal(i, field(cue, "f"));
                equal(step, cue.getClass().getMethod("a").invoke(cue));
            }
            equal(populated == nativeSteps.length, field(description, "Q"));
            equal("TURN_BY_TURN_STEPS", ((Enum<?>) trip.getClass().getMethod("w").invoke(trip)).name());
            equal(false, trip.getClass().getMethod("aa").invoke(trip));
            boolean upgrade = (Boolean) host.loadClass("vtq").getMethod("v", trip.getClass(), int.class)
                    .invoke(null, trip, 1);
            equal(true, upgrade);
            System.out.println("guidanceCues=" + populated + "/4 nativeModelNavigable=" + field(description, "Q")
                    + " stepsAndSpeechMatch=true fullNavigationUpgradeNeeded=" + upgrade);
        }
        // A single batch can contain one confirmed arrival and another plan whose
        // provider supplied no arrival data. Eligibility belongs to the selected trip.
        RoutePlan confirmed = new RoutePlan(Provider.AMAP, RoutePlan.Mode.DRIVING, distance, 100, steps, true);
        byte[] normal = NativeRouteResponse.build(Collections.singletonList(confirmed),
                RouteResponseArt.waypoint(origin), origin, RouteResponseArt.waypoint(destination),
                destination, Collections.emptyList(), -1);
        Object normalRoutes = RouteResponseArt.parseRoutes(host, normal);
        Object normalTrip = normalRoutes.getClass().getMethod("x", int.class).invoke(normalRoutes, 0);
        equal("TURN_BY_TURN", ((Enum<?>) normalTrip.getClass().getMethod("w").invoke(normalTrip)).name());
        equal(false, field(RouteResponseArt.describe(host, context, normalRoutes, 0, origin, destination), "Q"));
        equal(false, host.loadClass("vtq").getMethod("v", normalTrip.getClass(), int.class).invoke(null, normalTrip, 2));
        byte[] trial = NativeRouteResponse.build(Arrays.asList(plan, confirmed), current.toByteArray(),
                origin, RouteResponseArt.waypoint(destination), destination, Collections.emptyList(), -1, true);
        Object routes = RouteResponseArt.parseRoutes(host, trial);
        for (int i = 0; i < 2; i++) {
            boolean complete = i == 1;
            Object trip = routes.getClass().getMethod("x", int.class).invoke(routes, i);
            Object model = RouteResponseArt.describe(host, context, routes, i, origin, destination);
            equal(complete, field(model, "Q"));
            equal(complete ? "TURN_BY_TURN" : "TURN_BY_TURN_STEPS",
                    ((Enum<?>) trip.getClass().getMethod("w").invoke(trip)).name());
            equal(false, trip.getClass().getMethod("aa").invoke(trip));
            equal(false, trip.getClass().getMethod("P").invoke(trip));
            equal(!complete, host.loadClass("vtq").getMethod("v", trip.getClass(), int.class).invoke(null, trip, 1));
            System.out.println("drivingTrialAlternative=" + i + " explicitProviderArrival=" + complete
                    + " nativeModelNavigable=" + field(model, "Q"));
        }
    }

    private static RoutePlan.Step step(Coordinates from, Coordinates to, int i) {
        return new RoutePlan.Step(RoutePlan.Mode.DRIVING, SPOKEN[i], Arrays.asList(from.toGcj02(), to.toGcj02()),
                (int) Math.round(from.distanceMetersTo(to)), ROAD_SECONDS[i]);
    }

    // The unchanged 0.9.0 response supplies waypoints, polyline, trip identity and detail level.
    // Add only the fixture’s spoken instructions and trigger distances to each step on the nested protobuf path.
    private static final int[] PATH = {1, 1, 2, 2, 2, 2};
    private static byte[] appendAtManeuvers(ByteBuffer data, int depth, int populated, int[] count) {
        return appendCues(data, depth, Arrays.asList(SPOKEN), Arrays.asList(0, 15, 15, 0),
                populated, count);
    }

    /** Test-only. Inputs follow the trip and maneuver order, including arrival. */
    static byte[] withActionCues(byte[] response, List<String> words, List<Integer> rangeEndMeters) {
        if (words.size() != rangeEndMeters.size()) throw new IllegalArgumentException("Cue count mismatch");
        int[] count = {0};
        byte[] bytes = appendCues(ByteBuffer.wrap(response), 0, words, rangeEndMeters, words.size(), count);
        equal(words.size(), count[0]);
        return bytes;
    }

    private static byte[] appendCues(ByteBuffer data, int depth, List<String> words,
                                     List<Integer> rangeEndMeters, int populated, int[] count) {
        Wire out = new Wire();
        if (depth == PATH.length) {
            out.write(data.array(), data.arrayOffset() + data.position(), data.remaining());
            int i = count[0]++;
            if (i < populated) {
                Wire cue = new Wire(); // cjox
                cue.integer(1, 1); // ACT
                int meters = rangeEndMeters.get(i);
                cue.integer(2, (meters << 1) ^ (meters >> 31)); // sint32
                String text = words.get(i);
                if (text == null || text.trim().isEmpty()) throw new IllegalArgumentException("Empty cue text");
                cue.text(6, text);
                out.message(15, cue); // cjrw.r: repeated step guidance
            }
            return out.toByteArray();
        }
        while (data.hasRemaining()) {
            int start = data.position();
            int key = (int) readVarint(data);
            int wireType = key & 7;
            if (wireType == 2) {
                int length = Math.toIntExact(readVarint(data));
                ByteBuffer child = data.slice();
                child.limit(length);
                data.position(data.position() + length);
                if ((key >>> 3) == PATH[depth]) {
                    Wire message = new Wire();
                    byte[] replacement = appendCues(child, depth + 1, words, rangeEndMeters, populated, count);
                    message.write(replacement, 0, replacement.length);
                    out.message(PATH[depth], message);
                    continue;
                }
            } else if (wireType == 0) {
                readVarint(data);
            } else if (wireType == 1 || wireType == 5) {
                data.position(data.position() + (wireType == 1 ? 8 : 4));
            } else {
                throw new AssertionError("Unexpected wire type " + wireType);
            }
            out.write(data.array(), data.arrayOffset() + start, data.position() - start);
        }
        return out.toByteArray();
    }

    private static long readVarint(ByteBuffer data) {
        long value = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            int next = data.get() & 255;
            value |= (long) (next & 127) << shift;
            if (next < 128) return value;
        }
        throw new AssertionError("Invalid fixture varint");
    }

    private static Object field(Object o, String name) throws ReflectiveOperationException {
        return o.getClass().getField(name).get(o);
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }

    private NativeGuidanceDataFixture() {}
}
