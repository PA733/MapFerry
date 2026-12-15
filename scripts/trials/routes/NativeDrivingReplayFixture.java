package com.ypemc.mapferry.hook;

import android.content.Context;
import android.os.SystemClock;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Drives the installed 26.49 legacy guider in an isolated process with fixed input samples. */
final class NativeDrivingReplayFixture {
    private static final Coordinates START = Coordinates.wgs84(39.9100, 116.4010);
    private static final Coordinates LEFT = Coordinates.wgs84(39.9100, 116.4030);
    private static final Coordinates RIGHT = Coordinates.wgs84(39.9120, 116.4030);
    private static final Coordinates END = Coordinates.wgs84(39.9120, 116.4050);
    private static final String[] INSTRUCTIONS = {"向东出发", "左转向北", "右转向东", "到达终点"};

    static void verify(ClassLoader host, Context context) throws Exception {
        List<RoutePlan.Step> steps = new ArrayList<>();
        Coordinates[] corners = {START, LEFT, RIGHT, END};
        RoutePlan.Turn[] turns = {RoutePlan.Turn.UNKNOWN, RoutePlan.Turn.LEFT, RoutePlan.Turn.RIGHT};
        int meters = 0;
        for (int i = 0; i < turns.length; i++) {
            Coordinates from = corners[i], to = corners[i + 1];
            int length = (int) Math.round(from.distanceMetersTo(to));
            steps.add(new RoutePlan.Step(RoutePlan.Mode.DRIVING, INSTRUCTIONS[i],
                    Arrays.asList(from.toGcj02(), to.toGcj02()), length).withTurn(turns[i]));
            meters += length;
        }
        RoutePlan plan = new RoutePlan(Provider.AMAP, RoutePlan.Mode.DRIVING, meters, 100, steps);
        byte[] preview = NativeRouteResponse.build(Collections.singletonList(plan),
                RouteResponseArt.waypoint(START), START, RouteResponseArt.waypoint(END), END,
                Collections.emptyList(), -1);
        byte[] withCues = NativeGuidanceDataFixture.withActionCues(preview, Arrays.asList(INSTRUCTIONS),
                Arrays.asList(0, 15, 15, 0));
        Object routes = RouteResponseArt.parseRoutes(host, withCues);
        Object model = RouteResponseArt.describe(host, context, routes, 0, START, END);
        if (!model.getClass().getField("Q").getBoolean(model)) throw new AssertionError("Missing guidance events");
        for (boolean accurate : new boolean[]{false, true}) {
            for (boolean detour : new boolean[]{false, true}) {
                new Replay(host, model, START, accurate).run(detour);
            }
        }
        ProviderDriveResult replay = verifyProviderPlan(host, model, plan, END);
        if (!replay.steps.equals(Arrays.asList(0, 1, 2, 3))) {
            throw new AssertionError("Synthetic route did not reach the destination step");
        }
        verifyShortFinalRoad(host, context);
    }

    private static void verifyShortFinalRoad(ClassLoader host, Context context) throws Exception {
        Coordinates end = Coordinates.wgs84(RIGHT.latitude, RIGHT.longitude + 0.000082);
        Coordinates[] corners = {START, LEFT, RIGHT, end};
        RoutePlan.Turn[] actions = {RoutePlan.Turn.UNKNOWN, RoutePlan.Turn.LEFT, RoutePlan.Turn.RIGHT};
        List<RoutePlan.Step> steps = new ArrayList<>();
        int total = 0;
        for (int i = 0; i < actions.length; i++) {
            int meters = (int) Math.round(corners[i].distanceMetersTo(corners[i + 1]));
            total += meters;
            steps.add(new RoutePlan.Step(RoutePlan.Mode.DRIVING, INSTRUCTIONS[i],
                    Arrays.asList(corners[i].toGcj02(), corners[i + 1].toGcj02()),
                    meters, Math.max(1, meters / 5)).withTurn(actions[i]));
        }
        RoutePlan plan = new RoutePlan(Provider.AMAP, RoutePlan.Mode.DRIVING, total, total / 5, steps, true);
        // Same geometry and maneuvers. The former penultimate ACT range overlapped
        // the destination seven metres down the final road.
        for (String version : Arrays.asList("overlap", "anchored", "provider")) {
            byte[] response = NativeRouteResponse.build(Collections.singletonList(plan),
                    RouteResponseArt.waypoint(START), START, RouteResponseArt.waypoint(end), end,
                    Collections.emptyList(), -1, version.equals("provider"));
            if (!version.equals("provider")) {
                int range = version.equals("overlap") ? 15 : 0;
                response = NativeGuidanceDataFixture.withActionCues(response, Arrays.asList(INSTRUCTIONS),
                        Arrays.asList(0, 15, range, 0));
            }
            Object routes = RouteResponseArt.parseRoutes(host, response);
            Object model = RouteResponseArt.describe(host, context, routes, 0, START, end);
            ProviderDriveResult result = verifyProviderPlan(host, model, plan, end);
            boolean expectedCompletion = !version.equals("overlap");
            if (!result.steps.equals(Arrays.asList(0, 1, 2, 3))
                    || result.completeAfterGoalHold != expectedCompletion) {
                throw new AssertionError("Unexpected native arrival for " + version);
            }
            System.out.println("shortFinalRoad=" + version + " nativeCompleted=" + result.completeAfterGoalHold);
        }
    }

    /** Replay an actual provider alternative received through the module's IPC and Maps decoder. */
    static ProviderDriveResult verifyProviderPlan(ClassLoader host, Object model, RoutePlan plan,
                                                 Coordinates requestedGoal) throws Exception {
        if (!Boolean.TRUE.equals(field(model, "Q"))) throw new AssertionError("Non-navigable model");
        List<Coordinates> line = checkedShape(host, model, plan, requestedGoal.crs);
        // The guider takes untagged degrees. Replay its own coordinate frame for every
        // sample, including interpolated points and the final hold.
        requestedGoal = Coordinates.wgs84(requestedGoal.latitude, requestedGoal.longitude);
        Coordinates start = line.get(0), end = line.get(line.size() - 1);
        boolean walking = plan.mode == RoutePlan.Mode.WALKING;
        double speedMps = walking ? 1.4 : 8.0;
        int sampleMeters = walking ? 3 : 12;
        long durationMs = 150_000; // Two 60-second holds, the first fix and spare time.
        for (int i = 1; i < line.size(); i++) {
            double length = line.get(i - 1).distanceMetersTo(line.get(i));
            int pieces = (int) Math.ceil(length / sampleMeters);
            durationMs += pieces * sampleInterval(length, pieces, speedMps);
        }
        Replay replay = new Replay(host, model, start, true, durationMs);
        try {
            double distanceWalked = 0, firstCompleteAt = Double.NaN;
            float heading = bearing(start, line.get(1));
            replay.sample(start, 0, heading, false);
            for (int i = 1; i < line.size(); i++) {
                Coordinates a = line.get(i - 1), b = line.get(i);
                double length = a.distanceMetersTo(b);
                int pieces = (int) Math.ceil(length / sampleMeters);
                int intervalMs = sampleInterval(length, pieces, speedMps);
                float speed = (float) (length * 1000 / (intervalMs * (double) pieces));
                heading = bearing(a, b);
                for (int part = 1; part <= pieces; part++) {
                    double f = (double) part / pieces;
                    Coordinates point = Coordinates.wgs84(a.latitude + (b.latitude - a.latitude) * f,
                            a.longitude + (b.longitude - a.longitude) * f);
                    replay.sample(point, speed, heading, false, intervalMs);
                    distanceWalked += length / pieces;
                    if (replay.completed && Double.isNaN(firstCompleteAt)) firstCompleteAt = distanceWalked;
                }
            }
            long metersAtEnd = Math.round(replay.remaining);
            boolean completeAtEnd = replay.completed;
            List<Integer> onShapeSteps = new ArrayList<>(replay.visitedSteps);
            for (int i = 0; i < 20; i++) replay.sample(end, 0, heading, false);
            boolean completeAfterRoadHold = replay.completed;
            // A POI coordinate can be separated from the driving endpoint. Check it in a distinct
            // stationary control, never inserting a made-up road into the provider's polyline.
            for (int i = 0; i < 20; i++) replay.sample(requestedGoal, 0, heading, false);
            ProviderDriveResult result = new ProviderDriveResult(onShapeSteps, metersAtEnd, completeAtEnd,
                    completeAfterRoadHold, replay.completed, line.size(), firstCompleteAt);
            System.out.println("provider=" + plan.provider + " planMeters=" + plan.distanceMeters
                    + " shapeVertices=" + line.size() + " shapeMatches=true steps=" + result.steps
                    + " metersAtEnd=" + metersAtEnd + " firstCompletionRemaining=" + replay.remainingAtFirstCompletion
                    + " firstCompletionGoalGap=" + (replay.firstCompletionFix == null ? "absent"
                    : Math.round(replay.firstCompletionFix.distanceMetersTo(requestedGoal)))
                    + " firstCompletionRoadEndGap=" + (replay.firstCompletionFix == null ? "absent"
                    : Math.round(replay.firstCompletionFix.distanceMetersTo(end)))
                    + " completedAtEnd=" + completeAtEnd + " completedAfterRoadHold=" + completeAfterRoadHold
                    + " goalGapMeters=" + Math.round(end.distanceMetersTo(requestedGoal))
                    + " completedAfterGoalHold=" + replay.completed);
            if (onShapeSteps.isEmpty() || onShapeSteps.get(0) != 0
                    || onShapeSteps.size() < 2 && plan.steps.size() > 1) throw new AssertionError("No step progress");
            int last = -1;
            for (int index : onShapeSteps) {
                if (index <= last || index > plan.steps.size()) throw new AssertionError("Unexpected step order");
                last = index;
            }
            return result;
        } finally {
            call(replay.guider, "c");
        }
    }

    static void verifyWalkingDetour(ClassLoader host, Object model, RoutePlan plan) throws Exception {
        List<Coordinates> line = checkedShape(host, model, plan, Coordinates.Crs.WGS84);
        Coordinates start = line.get(0), corner = line.get(1);
        Coordinates midpoint = Coordinates.wgs84((start.latitude + corner.latitude) / 2,
                (start.longitude + corner.longitude) / 2);
        Coordinates away = Coordinates.wgs84(midpoint.latitude - 0.0015, midpoint.longitude);
        Replay replay = new Replay(host, model, start, true, 600_000);
        try {
            replay.sample(start, 0f, bearing(start, corner), false);
            walk(replay, start, midpoint, false);
            walk(replay, midpoint, away, true);
            walk(replay, away, midpoint, true);
            walk(replay, midpoint, corner, false);
            if (!replay.offOnDetour || !replay.rejoined || replay.completed) {
                throw new AssertionError("Walking guider did not distinguish detour and return");
            }
            System.out.println("walkDetourMeters=167 offRoute=true rejoined=true");
        } finally {
            call(replay.guider, "c");
        }
    }

    private static void walk(Replay replay, Coordinates a, Coordinates b, boolean away) throws Exception {
        double length = a.distanceMetersTo(b);
        int count = Math.max(1, (int) Math.ceil(length / 3));
        int intervalMs = sampleInterval(length, count, 1.4);
        for (int i = 1; i <= count; i++) {
            double part = i / (double) count;
            replay.sample(Coordinates.wgs84(a.latitude + (b.latitude - a.latitude) * part,
                    a.longitude + (b.longitude - a.longitude) * part), 1.4f, bearing(a, b), away, intervalMs);
        }
    }

    private static int sampleInterval(double length, int pieces, double speedMps) {
        return Math.max(250, (int) Math.round(1000 * length / (speedMps * pieces)));
    }

    private static float bearing(Coordinates a, Coordinates b) {
        double east = (b.longitude - a.longitude) * Math.cos(Math.toRadians((a.latitude + b.latitude) * 0.5));
        return (float) ((Math.toDegrees(Math.atan2(east, b.latitude - a.latitude)) + 360) % 360);
    }

    private static List<Coordinates> checkedShape(ClassLoader host, Object model, RoutePlan plan, Coordinates.Crs crs) throws Exception {
        Object shape = field(model, "k");
        Class<?> polyline = host.loadClass("bkbe");
        int size = (Integer) polyline.getMethod("g").invoke(shape);
        Method vertex = polyline.getMethod("n", int.class), point = host.loadClass("bkaz").getMethod("v");
        List<Coordinates> line = new ArrayList<>(size);
        long lastLat = Long.MIN_VALUE, lastLon = Long.MIN_VALUE;
        for (RoutePlan.Step step : plan.steps) {
            for (Coordinates providerPoint : step.geometry) {
                Coordinates p = providerPoint.to(crs);
                long lat = Math.round(p.latitude * 1e7), lon = Math.round(p.longitude * 1e7);
                if (lat == lastLat && lon == lastLon) continue;
                if (line.size() >= size) throw new AssertionError("Short host polyline");
                Object actual = point.invoke(vertex.invoke(shape, line.size()));
                if (Math.abs((Double) field(actual, "a") - p.latitude) > 1e-6
                        || Math.abs((Double) field(actual, "b") - p.longitude) > 1e-6) {
                    throw new AssertionError("Different host polyline");
                }
                line.add(Coordinates.wgs84(p.latitude, p.longitude));
                lastLat = lat;
                lastLon = lon;
            }
        }
        if (line.size() != size || size < 2) throw new AssertionError("Unexpected host polyline size");
        return line;
    }

    static final class ProviderDriveResult {
        final List<Integer> steps;
        final long metersAtEnd;
        final boolean completeAtEnd, completeAfterRoadHold, completeAfterGoalHold;
        final int routeVertices;
        final double firstCompleteAt;

        ProviderDriveResult(List<Integer> steps, long metersAtEnd, boolean completeAtEnd,
                            boolean completeAfterRoadHold, boolean completeAfterGoalHold, int routeVertices, double firstCompleteAt) {
            this.steps = Collections.unmodifiableList(steps);
            this.metersAtEnd = metersAtEnd;
            this.completeAtEnd = completeAtEnd;
            this.completeAfterRoadHold = completeAfterRoadHold;
            this.completeAfterGoalHold = completeAfterGoalHold;
            this.routeVertices = routeVertices;
            this.firstCompleteAt = firstCompleteAt;
        }
    }

    private static final class Replay {
        private final Object controller, guider;
        private final Constructor<?> newFix;
        private final Method millis, update;
        private long elapsed;
        private final List<Integer> visitedSteps = new ArrayList<>();
        private final boolean gpsAccurate;
        private boolean offOnDetour, rejoined, completed;
        private Long remainingAtFirstCompletion;
        private Coordinates firstCompletionFix;
        private double fromStart, remaining;
        private int metersToStep;

        Replay(ClassLoader host, Object model, Coordinates start, boolean accurate) throws Exception {
            this(host, model, start, accurate, 240_000);
        }

        Replay(ClassLoader host, Object model, Coordinates start, boolean accurate, long historyMs) throws Exception {
            gpsAccurate = accurate;
            elapsed = SystemClock.elapsedRealtime() - historyMs;
            Class<?> duration = host.loadClass("j$.time.Duration");
            millis = duration.getMethod("ofMillis", long.class);
            newFix = host.loadClass("ajtz").getDeclaredConstructor(duration, duration);
            newFix.setAccessible(true);
            Class<?> flagsType = host.loadClass("cqsl"), options = host.loadClass("azda");
            Object defaults = options.getConstructor(flagsType).newInstance(flagsType.getField("a").get(null));
            Class<?> sourceType = host.loadClass("axlv");
            Object source = Proxy.newProxyInstance(host, new Class<?>[]{sourceType}, (proxy, method, args) -> {
                if (method.getName().equals("d")) return defaults;
                throw new UnsupportedOperationException(method.getName());
            });
            Class<?> configType = host.loadClass("cgmx");
            Object experiment = host.loadClass("cwbh").getConstructor(sourceType).newInstance(source);
            // bmdh creates its own native guider from the route model and installed default config.
            // The optional active-route monitor and metrics backend are absent in this isolated process.
            controller = host.loadClass("bmdh").getConstructors()[0].newInstance(model, defaults,
                    configType.getField("a").get(null), fix(start, 0, 90), null, false, false, experiment, null, 0L);
            guider = field(controller, "c");
            call(guider, "b"); // Host verifies successful native initialization.
            update = controller.getClass().getMethod("h", host.loadClass("ajua"), boolean.class);
        }

        Object fix(Coordinates point, float speed, float bearing) throws Exception {
            Object time = millis.invoke(null, elapsed);
            Object builder = newFix.newInstance(time, time);
            Class<?> b = builder.getClass();
            b.getMethod("s", double.class, double.class).invoke(builder, point.latitude, point.longitude);
            b.getMethod("m", float.class).invoke(builder, 4f);       // Accuracy in meters.
            b.getMethod("w", float.class).invoke(builder, speed);    // Meters/second.
            b.getMethod("x", float.class).invoke(builder, 0.3f);    // Speed accuracy.
            b.getMethod("o", float.class).invoke(builder, bearing);
            b.getMethod("p", float.class).invoke(builder, 4f);       // Bearing accuracy in degrees.
            // The legacy guider receives this quality bit separately from horizontal accuracy.
            // Both controls report identical synthetic satellite count and all other measurements.
            Object quality = call(builder, "b");
            java.lang.reflect.Field trusted = quality.getClass().getDeclaredField("a");
            java.lang.reflect.Field satellites = quality.getClass().getDeclaredField("b");
            trusted.setAccessible(true);
            satellites.setAccessible(true);
            trusted.setBoolean(quality, gpsAccurate);
            satellites.setInt(quality, 12);
            return call(builder, "a");
        }

        void run(boolean detour) throws Exception {
            try {
                sample(START, 0, 90, false);
                if (detour) {
                    Coordinates exit = Coordinates.wgs84(39.9100, 116.4020);
                    Coordinates off = Coordinates.wgs84(39.9085, 116.4020);
                    Coordinates parallel = Coordinates.wgs84(39.9085, 116.4030);
                    drive(START, exit, 90, false);
                    drive(exit, off, 180, true);
                    drive(off, parallel, 90, true);
                    drive(parallel, LEFT, 0, true);
                } else {
                    drive(START, LEFT, 90, false);
                }
                drive(LEFT, RIGHT, 0, false);
                drive(RIGHT, END, 90, false);
                boolean completedAtEndpoint = completed;
                long endpointFrom = Math.round(fromStart), endpointRemaining = Math.round(remaining);
                for (int i = 0; i < 8; i++) sample(END, 0, 90, false);
                boolean completedAfterStop = completed;
                Coordinates beyond = Coordinates.wgs84(END.latitude, END.longitude + 0.0008);
                drive(END, beyond, 90, false);
                System.out.println("gpsAccurate=" + gpsAccurate + " detour=" + detour + " metersFromStart=" + Math.round(fromStart)
                        + " metersRemaining=" + Math.round(remaining) + " endpointFromStart=" + endpointFrom
                        + " endpointRemaining=" + endpointRemaining + " stepsVisited=" + visitedSteps
                        + " metersToNextStep=" + metersToStep + " firstCompletionRemaining=" + remainingAtFirstCompletion
                        + " atEndpoint=" + completedAtEndpoint + " afterStop=" + completedAfterStop
                        + " afterOvershoot=" + completed
                        + " offRouteWhileAway=" + offOnDetour + " onRouteAfterReturn=" + rejoined);
                if (gpsAccurate && !visitedSteps.equals(Arrays.asList(0, 1, 2, 3)))
                    throw new AssertionError("Expected each maneuver in route order");
                if (!gpsAccurate && (endpointRemaining > 4 || Math.abs(endpointFrom - 564) > 4))
                    throw new AssertionError("Wrong route distance");
                if (detour && !(offOnDetour && rejoined)) throw new AssertionError("Detour was not distinguished");
            } finally {
                call(guider, "c"); // Host's native delete and reset.
            }
        }

        void drive(Coordinates from, Coordinates to, float bearing, boolean away) throws Exception {
            float speed = (float) (from.distanceMetersTo(to) / 30);
            for (int i = 1; i <= 10; i++) {
                double fraction = i / 10.0;
                sample(Coordinates.wgs84(from.latitude + fraction * (to.latitude - from.latitude),
                        from.longitude + fraction * (to.longitude - from.longitude)), speed, bearing, away);
            }
        }

        void sample(Coordinates point, float speed, float bearing, boolean away) throws Exception {
            sample(point, speed, bearing, away, 3000);
        }

        private void sample(Coordinates point, float speed, float bearing, boolean away, int intervalMs) throws Exception {
            elapsed += intervalMs;
            update.invoke(controller, fix(point, speed, bearing), true); // Active member, not a standby alternative.
            Object state = call(controller, "e");
            Object step = field(state, "d");
            if (step != null) {
                Integer index = (Integer) field(step, "h");
                if (visitedSteps.isEmpty() || !index.equals(visitedSteps.get(visitedSteps.size() - 1))) visitedSteps.add(index);
            }
            boolean onRoute = (Boolean) field(state, "q");
            if (away && !onRoute) offOnDetour = true;
            if (!away && offOnDetour && onRoute) rejoined = true;
            boolean nowComplete = (Boolean) field(state, "s");
            fromStart = (Double) call(controller, "a");
            remaining = (Double) call(controller, "b");
            if (nowComplete && !completed) {
                remainingAtFirstCompletion = Math.round(remaining);
                firstCompletionFix = point;
            }
            completed |= nowComplete;
            metersToStep = (Integer) field(state, "i");
        }
    }

    private static Object field(Object object, String name) throws ReflectiveOperationException {
        return object.getClass().getField(name).get(object);
    }

    private static Object call(Object object, String name) throws ReflectiveOperationException {
        return object.getClass().getMethod(name).invoke(object);
    }
}
