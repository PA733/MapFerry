package com.ypemc.mapferry.hook;

import android.content.Context;
import android.os.Bundle;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import io.github.libxposed.api.XposedModule;

/** Read-only Maps 26.49 measurements restricted to four fixed public landmark pairs. */
final class ArrivalObservation {
    private static final String TAG = "MapsBridgeArrival";
    private static final Coordinates GUANGZHOU = NavigationTrialArea.ORIGIN;
    private static final Coordinates SHORT_GOAL = NavigationTrialArea.ROAD_JUNCTION;
    private static final Coordinates LONG_GOAL = NavigationTrialArea.STADIUM;
    private static final Coordinates TAIL_START = NavigationTrialArea.STADIUM_APPROACH;
    private static final Coordinates HK = Coordinates.wgs84(22.4261572, 114.2100632);
    private static final Coordinates HK_GOAL = Coordinates.wgs84(22.4267266, 114.2121166);

    private WeakReference<Object> last = new WeakReference<>(null);
    private Coordinates goal;
    private String source;
    private String lastState = "";
    private String lastManager = "";
    private final List<PublicRoute> corridors = new ArrayList<>();
    private Coordinates[] activeVertices;
    private double[] activeMeters;

    static void install(XposedModule module, HostSymbols symbols) {
        HostHooks hooks = new HostHooks(module);
        ArrivalObservation probe = new ArrivalObservation();
        try {
            Class<?> rerouteController = symbols.type("bmkr");
            java.lang.reflect.Method activeRoute = symbols.declaredMethod(rerouteController, "e");
            activeRoute.setAccessible(true);
            hooks.add(symbols.declaredMethod(rerouteController, "G", symbols.type("ajua"), symbols.type("aipo"),
                    boolean.class, boolean.class, boolean.class, int.class), "arrival-reroute-cause", chain -> {
                if (enabled()) {
                    try {
                        if (probe.setModel(activeRoute.invoke(chain.getThisObject()))) {
                            Log.d(TAG, "public-arrival-reroute cause=" + rerouteCaller((Integer) chain.getArg(5))
                                    + " flags=" + chain.getArg(2) + "," + chain.getArg(3)
                                    + "," + chain.getArg(4) + " code=" + chain.getArg(5));
                        }
                    } catch (Exception | LinkageError ignored) { }
                }
                return chain.proceed();
            });
            hooks.add(symbols.method(symbols.type("yif"), "b", Context.class), "arrival-model", chain -> {
                Object model = chain.proceed();
                if (model != null && enabled()) {
                    try { probe.setModel(model); }
                    catch (Exception | LinkageError ignored) { }
                }
                return model;
            });
            hooks.add(symbols.declaredMethod(symbols.type("bmdh"), "h", symbols.type("ajua"), boolean.class),
                    "arrival-native-location", chain -> {
                Object result = chain.proceed();
                if (enabled() && Boolean.TRUE.equals(chain.getArg(1))) {
                    try { probe.observeState(chain.getThisObject(), chain.getArg(0)); }
                    catch (Exception | LinkageError ignored) { }
                }
                return result;
            });
            hooks.add(symbols.declaredMethod(symbols.type("bmag"), "call"), "arrival-manager-state", chain -> {
                Object result = chain.proceed();
                if (enabled()) {
                    try {
                        Object engine = field(field(chain.getThisObject(), "b"), "a");
                        Object controller = call(field(engine, "D"), "h");
                        probe.observeManager(engine, controller);
                    } catch (Exception | LinkageError ignored) { }
                }
                return result;
            });
            hooks.add(symbols.declaredMethod(symbols.type("bmio"), "f", symbols.type("bmpn")),
                    "arrival-dispatch", chain -> {
                Object result = chain.proceed();
                if (enabled()) {
                    try {
                        Object model = call(chain.getArg(0), "b");
                        if (probe.setModel(model)) Log.d(TAG, "public-arrival-dispatch source=" + source(model));
                    } catch (Exception | LinkageError ignored) { }
                }
                return result;
            });
            hooks.add(symbols.declaredMethod(symbols.type("aoeq"), "j", Bundle.class), "arrival-dashboard", chain -> {
                Object result = chain.proceed();
                if (enabled()) {
                    try {
                        Object model = field(field(chain.getThisObject(), "e"), "j");
                        if (probe.setModel(model)) Log.d(TAG, "public-arrival-dashboard source=" + source(model));
                    } catch (Exception | LinkageError ignored) { }
                }
                return result;
            });
            hooks.add(symbols.declaredMethod(symbols.type("anzh"), "b", symbols.type("yij")),
                    "arrival-placemark", chain -> {
                Object result = chain.proceed();
                if (enabled()) {
                    try {
                        Object model = chain.getArg(0);
                        if (probe.setModel(model)) Log.d(TAG, "public-arrival-placemark source=" + source(model));
                    } catch (Exception | LinkageError ignored) { }
                }
                return result;
            });
            hooks.activate();
            Log.d(TAG, "arrival-observation-ready");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            hooks.discard();
            Log.w(TAG, "arrival-observation-unavailable " + unavailable.getClass().getSimpleName());
        }
    }

    private static boolean enabled() { return Log.isLoggable(TAG, Log.DEBUG); }

    private static String rerouteCaller(int code) {
        // Inspect only the four verified callers. Never write stack frames to a log.
        for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
            String type = frame.getClassName(), method = frame.getMethodName();
            if (type.equals("bmag") && method.equals("call")) return "LOCATION_PROCESSING";
            if (type.equals("bmkq") && method.equals("b")) return "TRIP_UPDATE";
            if (type.equals("bmkv") && method.equals("a")) return code == 1 ? "ROUTE_OPTIONS" : "HOST_EVENT";
            if (type.equals("blnp") && method.equals("run")) return "SYSTEM_LOCALE";
        }
        return "OTHER";
    }

    private static Object last(Object list) {
        List<?> values = (List<?>) list;
        return values.get(values.size() - 1);
    }

    private synchronized boolean setModel(Object model) throws Exception {
        if (model == null) return false;
        if (last.get() == model) return goal != null;
        last = new WeakReference<>(model);
        goal = null;
        activeVertices = null;
        lastState = "";
        lastManager = "";
        if (!"DRIVE".equals(((Enum<?>) field(model, "g")).name()) || ((Integer) call(model, "n")) != 2) return false;
        Coordinates destination = coordinate(call(call(model, "w"), "m"));
        if (destination == null) return false;
        Object line = field(model, "k");
        int size = (Integer) call(line, "g");
        if (size < 2 || size > 4096) return false;
        Coordinates start = vertex(line, 0);
        Coordinates origin = coordinate(call(call(model, "u"), "m"));
        Coordinates allowedGoal = destination.distanceMetersTo(SHORT_GOAL) < 20 ? SHORT_GOAL
                : destination.distanceMetersTo(LONG_GOAL) < 20 ? LONG_GOAL
                : destination.distanceMetersTo(HK_GOAL) < 20 ? HK_GOAL : null;
        if (allowedGoal == null) return false;
        Coordinates end = vertex(line, size - 1);
        if (end.distanceMetersTo(allowedGoal) > 250) return false;
        Coordinates landmark = allowedGoal == HK_GOAL ? HK
                : allowedGoal == LONG_GOAL && start.distanceMetersTo(TAIL_START) < 100 ? TAIL_START : GUANGZHOU;
        boolean original = start.distanceMetersTo(landmark) < (landmark == GUANGZHOU ? 150 : 100)
                && (origin == null || origin.distanceMetersTo(landmark) < 100);
        Object trip = field(model, "ac");
        String id = (String) call(trip, "M");
        Provider signed = NativeRouteResponse.navigationTripProvider(id);
        boolean publicTrial = signed != null && id.contains("/" + DrivingNavigationTrial.MARKER) && allowedGoal != HK_GOAL;
        boolean replacement = publicTrial && id.contains("/" + DrivingNavigationTrial.MARKER + "reroute/");
        if (replacement) {
            landmark = publicRouteOrigin(signed, allowedGoal, start, origin);
            if (landmark == null) return false;
        } else {
            if (!original) return false;
            if (publicTrial) rememberRoute(signed, landmark, allowedGoal, id, line, size);
        }
        goal = allowedGoal;
        source = source(model);
        activeVertices = new Coordinates[size];
        activeMeters = new double[size];
        for (int i = 0; i < size; i++) {
            activeVertices[i] = vertex(line, i);
            if (i > 0) activeMeters[i] = activeMeters[i - 1] + activeVertices[i - 1].distanceMetersTo(activeVertices[i]);
        }
        Object[] steps = (Object[]) field(model, "j");
        Object rawTrip = field(trip, "c");
        String label = goal == HK_GOAL ? "HK" : goal == SHORT_GOAL ? "GZ-short"
                : landmark == TAIL_START ? "GZ-stadium-approach" : "GZ-long";
        Log.d(TAG, "public-arrival-model source=" + source + " pair=" + label
                + " detail=" + ((Enum<?>) call(trip, "w")).name() + " navigable=" + field(model, "Q")
                + " steps=" + steps.length + " vertices=" + size + " endToGoalM=" + Math.round(end.distanceMetersTo(goal))
                + " shapeFlags=" + field(model, "l") + " tripFields=" + schema(rawTrip));
        Object leg = last(field(rawTrip, "i"));
        Object group = last(field(leg, "e"));
        List<?> maneuvers = (List<?>) field(group, "e");
        Object previous = maneuvers.get(Math.max(0, maneuvers.size() - 2));
        Log.d(TAG, "public-arrival-terminal-fields leg=" + schema(leg) + " group=" + schema(group)
                + " previous=" + schema(previous) + " last=" + schema(last(maneuvers)));
        for (int i = Math.max(0, steps.length - 2); i < steps.length; i++) {
            Object step = steps[i];
            Object anchor = call(field(step, "b"), "v");
            List<?> cues = (List<?>) field(step, "E");
            Log.d(TAG, "public-arrival-maneuver fromLast=" + (steps.length - 1 - i)
                    + " type=" + ((Enum<?>) field(step, "c")).name() + " vertex=" + field(step, "j")
                    + " metersFromPrevious=" + field(step, "k") + " anchorToGoalM="
                    + Math.round(coordinate(anchor).distanceMetersTo(goal)) + " cues=" + cues.size());
            for (Object cue : cues) Log.d(TAG, "public-arrival-cue type=" + ((Enum<?>) field(cue, "a")).name()
                    + " distance=" + field(cue, "b") + " durationMs=" + call(field(cue, "c"), "toMillis")
                    + " range=" + field(cue, "d") + " next=" + field(cue, "e"));
        }
        return true;
    }

    private record PublicRoute(Provider provider, Coordinates origin, Coordinates destination, String id, String query, Coordinates[] vertices) {}

    private void rememberRoute(Provider provider, Coordinates origin, Coordinates destination, String id, Object line, int size) throws Exception {
        // The initial response assigns one query ID to all its alternatives, followed by "-<plan index>".
        int suffix = id.lastIndexOf('-');
        if (suffix < 0) return;
        String query = id.substring(0, suffix);
        corridors.removeIf(route -> route.provider == provider && route.destination == destination && route.origin != origin);
        for (PublicRoute route : corridors) {
            if (route.provider == provider && route.destination == destination
                    && (route.id.equals(id) || !route.query.equals(query))) return;
        }
        Coordinates[] vertices = new Coordinates[size];
        for (int i = 0; i < size; i++) vertices[i] = vertex(line, i);
        corridors.add(new PublicRoute(provider, origin, destination, id, query, vertices));
    }

    // A replacement can start partway along the original public drive. Never add a
    // replacement geometry to the corridor, so successive reroutes cannot expand it.
    private Coordinates publicRouteOrigin(Provider provider, Coordinates destination, Coordinates start, Coordinates origin) {
        for (PublicRoute route : corridors) {
            if (route.provider == provider && route.destination == destination && nearLine(start, route.vertices)
                    && (origin == null || nearLine(origin, route.vertices))) return route.origin;
        }
        return null;
    }

    private static boolean nearLine(Coordinates point, Coordinates[] line) {
        double east = 111_320 * Math.cos(Math.toRadians(point.latitude));
        double north = 111_320;
        for (int i = 1; i < line.length; i++) {
            Coordinates a = line[i - 1], b = line[i];
            double x = (a.longitude - point.longitude) * east, y = (a.latitude - point.latitude) * north;
            double dx = (b.longitude - a.longitude) * east, dy = (b.latitude - a.latitude) * north;
            double length2 = dx * dx + dy * dy;
            double t = length2 == 0 ? 0 : Math.max(0, Math.min(1, -(x * dx + y * dy) / length2));
            if (Math.hypot(x + t * dx, y + t * dy) <= 200) return true;
        }
        return false;
    }

    private synchronized void observeState(Object controller, Object fix) throws Exception {
        Object model = field(controller, "d");
        if (!setModel(model)) return;
        Object state = field(controller, "a"), step = field(state, "d");
        Coordinates position = coordinate(call(call(fix, "q"), "v"));
        if (position == null) return;
        String status = "source=" + source + " goalDistance=" + band(position.distanceMetersTo(goal))
                + " routeRemaining=" + band(((Number) field(state, "m")).doubleValue())
                + " step=" + (step == null ? -1 : field(step, "h")) + " onRoute=" + field(state, "q")
                + " gpsAccurate=" + field(call(fix, "n"), "b") + " complete=" + field(state, "s");
        if (!lastState.equals(status)) {
            lastState = status;
            Log.d(TAG, "public-arrival-state " + status);
        }
        observeCourse(fix, state, position);
    }

    private record Nearest(int edge, long lateral, long along, double heading) {}

    private Nearest nearest(Coordinates point) {
        return nearest(point, 0, activeVertices.length - 1);
    }

    private Nearest nearest(Coordinates point, int first, int last) {
        double north = Math.PI * 6_371_008.8 / 180;
        double east = north * Math.cos(Math.toRadians(point.latitude));
        double best = Double.POSITIVE_INFINITY, along = 0, heading = 0;
        int edge = -1;
        for (int i = first + 1; i <= last; i++) {
            Coordinates a = activeVertices[i - 1], b = activeVertices[i];
            double x = (a.longitude - point.longitude) * east, y = (a.latitude - point.latitude) * north;
            double dx = (b.longitude - a.longitude) * east, dy = (b.latitude - a.latitude) * north;
            double length2 = dx * dx + dy * dy;
            if (length2 == 0) continue;
            double t = Math.max(0, Math.min(1, -(x * dx + y * dy) / length2));
            double distance = Math.hypot(x + t * dx, y + t * dy);
            if (distance < best) {
                best = distance;
                along = activeMeters[i - 1] + t * (activeMeters[i] - activeMeters[i - 1]);
                heading = Math.toDegrees(Math.atan2(dx, dy));
                edge = i - 1;
            }
        }
        if (edge < 0) return new Nearest(-1, Math.round(point.distanceMetersTo(activeVertices[first])),
                Math.round(activeMeters[first]), 0);
        return new Nearest(edge, Math.round(best), Math.round(along), heading);
    }

    // Only the current whitelisted model and relative distances. The nested raw fix
    // and native route projection are independent, optional observations on 26.49.
    private void observeCourse(Object fix, Object state, Coordinates position) throws Exception {
        Nearest cursor = nearest(position);
        Object raw = field(fix, "s");
        Coordinates rawPoint = raw == null ? null : coordinate(call(call(raw, "q"), "v"));
        Object projection = field(state, "u");
        Coordinates snapped = projection == null ? null : coordinate(call(field(projection, "a"), "v"));
        Object bearing = field(fix, "h");
        long headingError = -1;
        if (Boolean.TRUE.equals(call(bearing, "isPresent"))) {
            double degrees = ((Number) call(bearing, "getAsDouble")).doubleValue();
            headingError = Math.round(Math.abs(Math.IEEEremainder(degrees - cursor.heading, 360)));
        }
        Object speed = field(fix, "j");
        long speedMps = Boolean.TRUE.equals(call(speed, "isPresent"))
                ? Math.round(((Number) call(speed, "getAsDouble")).doubleValue()) : -1;
        Object step = field(state, "d");
        Object[] steps = (Object[]) field(field(state, "b"), "j");
        int index = step == null ? -1 : (Integer) field(step, "h");
        int vertex = step == null ? -1 : (Integer) field(step, "j");
        int previous = index > 0 && index <= steps.length ? (Integer) field(steps[index - 1], "j") : 0;
        int next = index >= 0 && index < steps.length - 1 ? (Integer) field(steps[index + 1], "j")
                : activeVertices.length - 1;
        long inbound = previous >= 0 && previous <= vertex && vertex < activeVertices.length
                ? nearest(position, previous, vertex).lateral : -1;
        long outbound = vertex >= 0 && vertex <= next && next < activeVertices.length
                ? nearest(position, vertex, next).lateral : -1;
        Log.d(TAG, "public-arrival-course source=" + source + " vertices=" + activeVertices.length
                + " fixCrossM=" + cursor.lateral + " fixAlongM=" + cursor.along + " fixEdge=" + cursor.edge
                + " step=" + index + " prevVertex=" + previous + " stepVertex=" + vertex + " nextVertex=" + next
                + " stepMeters=" + (step == null ? -1 : field(step, "k"))
                + " inboundCrossM=" + inbound + " localCrossM=" + outbound
                + " rawCrossM=" + (rawPoint == null ? -1 : nearest(rawPoint).lateral)
                + " rawToFixM=" + (rawPoint == null ? -1 : Math.round(rawPoint.distanceMetersTo(position)))
                + " projectionCrossM=" + (snapped == null ? -1 : nearest(snapped).lateral)
                + " projectionToFixM=" + (snapped == null ? -1 : Math.round(snapped.distanceMetersTo(position)))
                + " projectionIndex=" + (projection == null ? -1 : field(projection, "d"))
                + " engineAlongM=" + Math.round(((Number) field(state, "l")).doubleValue())
                + " onRoute=" + field(state, "q") + " headingErrorDeg=" + headingError + " speedMps=" + speedMps);
    }

    private synchronized void observeManager(Object engine, Object controller) throws Exception {
        if (!setModel(field(controller, "d"))) return;
        Object phase = field(engine, "r");
        String status = "source=" + source + " managerEnabled=" + call(field(engine, "K"), "aq")
                + " managerState=" + (phase == null ? "unset" : ((Enum<?>) phase).name())
                + " complete=" + field(field(controller, "a"), "s");
        if (!lastManager.equals(status)) {
            lastManager = status;
            Log.d(TAG, "public-arrival-manager " + status);
        }
    }

    private static String band(double meters) {
        if (meters < 0) return "unknown";
        for (int limit : new int[]{3, 10, 30, 60, 100, 200}) if (meters <= limit) return "le" + limit;
        return "far";
    }

    private static String source(Object model) throws Exception {
        Object trip = field(model, "ac");
        Provider provider = NativeRouteResponse.driveTripProvider((String) call(trip, "M"));
        return provider == null ? "host" : provider.name();
    }

    private static Coordinates vertex(Object line, int index) throws Exception {
        Object projected = line.getClass().getMethod("n", int.class).invoke(line, index);
        return coordinate(call(projected, "v"));
    }

    private static Coordinates coordinate(Object ll) throws Exception {
        return ll == null ? null : Coordinates.wgs84((Double) field(ll, "a"), (Double) field(ll, "b"));
    }

    private static Object field(Object obj, String name) throws Exception {
        for (Class<?> type = obj.getClass(); type != null; type = type.getSuperclass()) {
            try {
                java.lang.reflect.Field f = type.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(obj);
            } catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(name);
    }

    private static Object call(Object obj, String name) throws Exception {
        return obj.getClass().getMethod(name).invoke(obj);
    }

    // Presence only. Never emit opaque payloads, strings, coordinates or IDs.
    private static TreeSet<Integer> schema(Object message) throws Exception {
        ByteBuffer in = ByteBuffer.wrap((byte[]) call(message, "toByteArray"));
        TreeSet<Integer> fields = new TreeSet<>();
        while (in.hasRemaining()) {
            int key = (int) varint(in);
            fields.add(key >>> 3);
            switch (key & 7) {
                case 0 -> varint(in);
                case 1 -> in.position(in.position() + 8);
                case 2 -> { int count = Math.toIntExact(varint(in)); in.position(in.position() + count); }
                case 5 -> in.position(in.position() + 4);
                default -> throw new IllegalArgumentException("Unknown wire type");
            }
        }
        return fields;
    }

    private static long varint(ByteBuffer b) {
        long value = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            int part = b.get() & 255;
            value |= (long) (part & 127) << shift;
            if (part < 128) return value;
        }
        throw new IllegalArgumentException("Invalid varint");
    }
}
