package cn.mapsbridge.hook;

import android.content.Context;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.RoutePlan;

/** Exercise 26.49's Live Trips request serializer, callback envelopes and replacement consumer in ART. */
final class TransitRerouteFixture {
    private final ClassLoader host;
    private final Context context;
    private TransitRerouteFixture(ClassLoader host, Context context) {
        this.host = host;
        this.context = context;
    }

    static void verify(ClassLoader host, Context context, Object model, RoutePlan plan,
                       Coordinates start, Coordinates goal) throws Exception {
        new TransitRerouteFixture(host, context).run(model, plan, start, goal);
    }

    private Class<?> type(String name) throws Exception { return host.loadClass(name); }
    private Object constant(String name, String key) throws Exception { return field(type(name), key).get(null); }
    private static Object call(Object self, String name) throws Exception { return self.getClass().getMethod(name).invoke(self); }
    private static Field field(Class<?> type, String name) throws Exception {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
    private Object allocate(String name) throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        return unsafe.getMethod("allocateInstance", Class.class).invoke(field(unsafe, "theUnsafe").get(null), type(name));
    }
    private Object newInstance(String name, Class<?>[] types, Object... args) throws Exception {
        var ctor = type(name).getDeclaredConstructor(types);
        ctor.setAccessible(true);
        return ctor.newInstance(args);
    }
    private Object prototype(String name, byte[] bytes) throws Exception {
        return type("cnrh").getMethod("parseFrom", type("cnrh"), byte[].class).invoke(null, constant(name, "a"), bytes);
    }

    private void run(Object model, RoutePlan plan, Coordinates start, Coordinates goal) throws Exception {
        // Leave the original walking access path and query from a distinct public position.
        Coordinates original = start;
        start = Coordinates.wgs84(start.latitude + 0.0003, start.longitude + 0.0007);
        RoutePlan.Step first = plan.steps.get(0);
        Coordinates board = first.geometry.get(first.geometry.size() - 1);
        int meters = (int) Math.round(start.distanceMetersTo(board.toWgs84()));
        ArrayList<RoutePlan.Step> remainder = new ArrayList<>(plan.steps);
        remainder.set(0, new RoutePlan.Step(RoutePlan.Mode.WALKING, first.instruction,
                List.of(start.toGcj02(), board), meters, 70));
        RoutePlan replacement = new RoutePlan(plan.provider, plan.mode, plan.distanceMeters - first.distanceMeters + meters,
                plan.durationSeconds - first.durationSeconds + 70, remainder, false, plan.estimatedArrivalEpochSeconds);
        Class<?> d = type("j$.time.Duration");
        Object epoch = d.getMethod("ofMillis", long.class).invoke(null, System.currentTimeMillis());
        Object input = newInstance("ajtz", new Class<?>[]{d, d}, epoch, epoch);
        input.getClass().getMethod("s", double.class, double.class).invoke(input, start.latitude, start.longitude);
        input.getClass().getMethod("m", float.class).invoke(input, 4f);
        Object fix = call(input, "a");
        Class<?> futureType = type("com.google.common.util.concurrent.SettableFuture");
        Object future = futureType.getConstructor().newInstance();
        futureType.getMethod("m", Object.class).invoke(future, constant("cjnr", "d"));
        Object stream = Proxy.newProxyInstance(host, new Class<?>[]{type("bntn")}, (p, m, args) -> {
            if (m.getName().equals("b")) return future;
            throw new AssertionError("Unexpected device preference");
        });
        Object device = newInstance("bfoz", new Class<?>[]{Object.class}, stream);
        Object selector = newInstance("bgxn", new Class<?>[]{Object.class}, RouteResponseArt.defaultFlags(host, "cgmx"));
        Object pointWriter = newInstance("bgxn", new Class<?>[]{Object.class}, selector);
        Object serializer = newInstance("xsv", new Class<?>[]{type("bgxn")}, pointWriter);
        Object network = allocate("caud");
        Object service = type("yao").getConstructors()[0].newInstance(null, device, network, null, null, null, serializer,
                null, null, null, null, null);
        field(type("yao"), "a").set(service, context);
        Object responseToken = Proxy.newProxyInstance(host, new Class<?>[]{type("cuks")},
                (p, m, args) -> "public-art-control");
        field(type("yao"), "q").set(service, responseToken);
        Class<?> holder = type("yiq");
        Object active = holder.getMethod("g", type("yij")).invoke(null, model);
        Object tracker = allocate("yat");
        field(type("yat"), "d").set(tracker, service);
        field(type("yat"), "m").set(tracker, active);

        NativePlaceResponse.Wire mode = new NativePlaceResponse.Wire(), options = new NativePlaceResponse.Wire();
        mode.integer(1, 3);
        mode.integer(2, 3);
        options.message(17, mode);
        Object preferences = prototype("cqzi", options.toByteArray());
        Method serialize = type("yao").getDeclaredMethod("r", type("ajua"), type("yij"), type("cqzj"), type("cqzi"), type("cqzr"));
        serialize.setAccessible(true);
        Object request = serialize.invoke(service, fix, model, constant("cqzj", "a"), preferences, constant("yao", "l"));
        Object update = serialize.invoke(service, fix, model, constant("cqzj", "a"), preferences, constant("yao", "m"));
        Method reason = type("xsk").getMethod("b", type("cqzl"));
        Object requestReason = reason.invoke(null, request), refreshReason = reason.invoke(null, update);
        Object position = field(type("coei"), "f").get(field(type("cqzl"), "f").get(request));
        Object resolved = type("bkas").getMethod("f", type("coeg")).invoke(null, position);
        Coordinates recorded = Coordinates.wgs84(field(type("bkas"), "a").getDouble(resolved),
                field(type("bkas"), "b").getDouble(resolved));
        System.err.println("live-transit-exact routeReason=" + field(type("ckpn"), "i").getInt(requestReason)
                + " refreshReason=" + field(type("ckpn"), "i").getInt(refreshReason)
                + " recordedFixMatches=" + (recorded.distanceMetersTo(start) < 1));
        String id = (String) call(field(type("yij"), "ac").get(model), "M");
        boolean[] authorized = {true};
        TransitRerouteOwner owner = new TransitRerouteOwner(new HostSymbols(host), k -> authorized[0] && id.equals(k));
        if (owner.bind(tracker, network, envelope(service, fix, model, update, 0)) != null) throw new AssertionError("Refresh claimed");
        Object packet = envelope(service, fix, model, request, 1);
        if (owner.bind(null, network, packet) != null || owner.bind(tracker, allocate("caud"), packet) != null)
            throw new AssertionError("Foreign request claimed");
        NativeRouteTransport.RerouteTicket ticket = owner.bind(tracker, network, packet);
        if (ticket == null || owner.take(request) != ticket || owner.take(request) != null || !ticket.isCurrent()
                || ticket.provider() != plan.provider || ticket.mode() != RoutePlan.Mode.TRANSIT
                || ticket.origin().distanceMetersTo(start) > 1 || ticket.destination().distanceMetersTo(goal) > 1)
            throw new AssertionError("Transit callback did not match actual request");
        byte[] body = (byte[])call(request, "toByteArray");

        byte[] refresh = (byte[])call(update, "toByteArray");

        NativeRouteRequest decoded = NativeRouteRequest.parseReroute(body, start, goal, RoutePlan.Mode.TRANSIT,
                reasonCode -> { throw new AssertionError("Live Trips reroute rejected: " + reasonCode); });
        if (decoded == null || NativeRouteRequest.parseReroute(refresh, start, goal, RoutePlan.Mode.TRANSIT, ignored -> {}) != null
                || NativeRouteRequest.parseReroute(body, goal, start, RoutePlan.Mode.TRANSIT, ignored -> {}) != null)
            throw new AssertionError("Reroute/refresh or endpoint identity mixed");
        String[] newId = {null};
        byte[] bytes = NativeRouteResponse.buildReroute(List.of(replacement), decoded, (key, route) -> newId[0] = key);
        Object handle = Proxy.newProxyInstance(host, new Class<?>[]{type("azyb")}, (p, method, args) -> false);
        field(ticket.getClass(), "handle").set(ticket, new WeakReference<>(handle));
        field(ticket.getClass(), "sending").setBoolean(ticket, false);
        field(type("yao"), "s").set(service, handle);
        if (!ticket.isCurrent() || owner.bind(tracker, network, packet) != null)
            throw new AssertionError("Concurrent Live Trips task replaced active request");
        Object callback = field(type("xsj"), "a").get(field(type("xsi"), "c").get(packet));
        Object reply = allocate("azyn");
        field(type("azyn"), "a").set(reply, request);
        Method deliver = type("yam").getMethod("qX", type("azyn"), Object.class);
        // This is the request's actual callback. It publishes the replacement candidate into yao's state.
        deliver.invoke(callback, reply, RouteResponseArt.parseRoutes(host, bytes));
        Object candidate = null;
        for (String channel : new String[]{"n", "o"}) {
            Object state = field(type("yao"), channel).get(service);
            Object value = call(field(type("bntq"), "a").get(state), "c");
            if (value != null)candidate = value;
        }
        if (candidate == null) throw new AssertionError("No Live Trips candidate");
        Object group = field(type("yba"), "a").get(type("ybb").getMethod("c").invoke(candidate));
        Object activeCandidate = type("yiq").getMethod("f").invoke(group);
        if (!newId[0].equals(call(field(type("yij"), "ac").get(activeCandidate), "M")))
            throw new AssertionError("Different Live Trips candidate selected");
        Object endpoint = type("yjm").getMethod("m").invoke(type("yij").getMethod("u").invoke(activeCandidate));
        Coordinates candidateOrigin = Coordinates.wgs84(field(type("bkas"), "a").getDouble(endpoint),
                field(type("bkas"), "b").getDouble(endpoint));
        if (candidateOrigin.distanceMetersTo(start) > 2 || candidateOrigin.distanceMetersTo(original) < 50)
            throw new AssertionError("Live Trips selected incorrect replacement origin");
        if (ticket.isCurrent() || !ticket.hostFinished())
            throw new AssertionError("Completed Live Trips task reused");
        verifyGuider(model, group, fix);
        field(type("yao"), "s").set(service, handle);
        System.err.println("live-transit-callback recommendedIdAndOriginMatched = true nativeOnTripsUpdated = true source=" + plan.provider);
        field(type("yat"), "m").set(tracker, null);
        if (ticket.isCurrent()) throw new AssertionError("Stopped session counted as current");
        field(type("yat"), "m").set(tracker, active);
        owner.clear();
        if (ticket.isCurrent()) throw new AssertionError("Stale ticket reused");
        authorized[0] = false;
        if (owner.bind(tracker, network, packet) != null) throw new AssertionError("Revoked request claimed");
    }

    private void verifyGuider(Object original, Object group, Object fix) throws Exception {
        Class<?> type = type("com.google.android.apps.gmm.directions.livetrips.jni.LiveTripsGuiderJni");
        Object engine = type.getConstructor().newInstance();
        long ptr = (long) call(engine, "e");
        Method project = type("yzq").getMethod("aC", Iterable.class);
        byte[] sample = (byte[]) call(type("yzq").getMethod("az", type("ajua")).invoke(null, fix), "toByteArray");
        try {
            Method begin = type.getMethod("nativeStartGuiding", long.class, byte[].class, byte[].class,
                    int.class, int.class, byte[].class);
            if (!(boolean) begin.invoke(engine, ptr, project.invoke(null, List.of(original)), sample, 0, 3, new byte[0]))
                throw new AssertionError("Real Live Trips engine rejected original trip");
            type.getMethod("nativeForceStartSession", long.class).invoke(engine, ptr);
            Method replace = type.getMethod("nativeOnTripsUpdated", long.class, byte[].class, byte[].class, int.class);
            if (!(boolean) replace.invoke(engine, ptr, project.invoke(null, group), sample, 0))
                throw new AssertionError("Real Live Trips engine rejected replacement trip");
        } finally {
            type.getMethod("nativeStopGuiding", long.class).invoke(engine, ptr);
            call(engine, "c");
        }
    }

    private Object envelope(Object service, Object fix, Object model, Object request, int reason) throws Exception {
        Object callback = newInstance("yam", new Class<?>[]{type("yao"), type("ajua"), boolean.class, type("yij"), int.class},
                service, fix, false, model, reason);
        Object wrapper = newInstance("xsj", new Class<?>[]{type("xsh")}, callback);
        return newInstance("xsi", new Class<?>[]{type("cqzl"), type("azyg"), boolean.class, long.class, type("azyi"), boolean.class},
                request, null, false, 0L, wrapper, false);
    }
}
