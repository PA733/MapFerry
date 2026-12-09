package cn.mapsbridge.hook;

import android.content.Context;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import cn.mapsbridge.hook.NativePlaceResponse.Wire;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;

/** Offline Maps 26.49 navigation serializer, provider projection and online reroute candidate reader. */
final class NativeRerouteFixture {
    private static final Coordinates OFF_ROUTE = Coordinates.wgs84(39.9110, 116.4010);
    private static final Coordinates JUNCTION = Coordinates.wgs84(39.9110, 116.4030);
    private static final Coordinates DESTINATION = Coordinates.wgs84(39.9130, 116.4030);
    private final ClassLoader host;
    private final Context context;
    private final Coordinates origin;
    private final Coordinates destination;

    static void verify(ClassLoader host, Context context) throws Exception {
        new NativeRerouteFixture(host, context, OFF_ROUTE, DESTINATION).run();
    }

    private NativeRerouteFixture(ClassLoader host, Context context, Coordinates origin, Coordinates destination) {
        this.host = host;
        this.context = context;
        this.origin = origin;
        this.destination = destination;
    }

    private Class<?> type(String name) throws ClassNotFoundException { return host.loadClass(name); }
    private Object field(Object object, String name) throws Exception { return object.getClass().getField(name).get(object); }
    private Object constant(String name, String field) throws Exception { return type(name).getField(field).get(null); }
    private Object construct(String type, Class<?>[] signature, Object... args) throws Exception {
        Constructor<?> constructor = type(type).getDeclaredConstructor(signature);
        constructor.setAccessible(true);
        return constructor.newInstance(args);
    }
    private static Object call(Object object, String method) throws Exception {
        return object.getClass().getMethod(method).invoke(object);
    }
    private Object proto(String name, byte[] bytes) throws Exception {
        return type("cnrh").getMethod("parseFrom", type("cnrh"), byte[].class).invoke(null, constant(name, "a"), bytes);
    }

    private Object syntheticFix() throws Exception {
        Class<?> duration = type("j$.time.Duration");
        Object time = duration.getMethod("ofMillis", long.class).invoke(null, 12000L);
        Object fix = construct("ajtz", new Class<?>[]{duration, duration}, time, time);
        fix.getClass().getMethod("s", double.class, double.class).invoke(fix, origin.latitude, origin.longitude);
        fix.getClass().getMethod("m", float.class).invoke(fix, 4f);
        return call(fix, "a");
    }

    private Object serializeRequest() throws Exception {
        return serializeRequest(RoutePlan.Mode.DRIVING);
    }

    private Object serializeRequest(RoutePlan.Mode travelMode) throws Exception {
        Wire waypoint = new Wire();
        byte[] point = RouteResponseArt.waypoint(destination);
        waypoint.write(point, 0, point.length);
        waypoint.integer(5, 4); // Ordinary place, not My location.
        waypoint.integer(6, 2);
        Object place = type("yjm").getMethod("aa", type("cjur"), Context.class)
                .invoke(null, proto("cjur", waypoint.toByteArray()), context);
        return serializeRequest(place, travelMode);
    }

    Object serializeRequest(Object place) throws Exception {
        return serializeRequest(place, RoutePlan.Mode.DRIVING);
    }

    private Object serializeRequest(Object place, RoutePlan.Mode travelMode) throws Exception {
        // Reproduce the inputs to bmmn.e. Use preset driving preferences rather than starting
        // the account/settings backend used by bmmn.g in the Maps application.
        Wire mode = new Wire();
        mode.integer(1, NativeRouteTrip.travelMode(travelMode));
        mode.integer(2, 3); // Same filtering enum emitted by ykw.a for the active drive mode.
        Wire options = new Wire();
        options.message(17, mode);
        Wire purpose = new Wire();
        purpose.integer(1, 11);
        purpose.integer(2, 4); // ACTIVE_NAVIGATION
        Object builder = construct("ykf", new Class<?>[]{});
        Object fix = syntheticFix();
        builder.getClass().getField("a").set(builder, proto("cqzi", options.toByteArray()));
        builder.getClass().getField("c").set(builder, proto("ckno", purpose.toByteArray()));
        builder.getClass().getField("e").set(builder, type("bjlf").getMethod("c", type("ajua")).invoke(null, fix));
        builder.getClass().getField("f").set(builder, call(fix, "a"));
        Object myLocation = type("yjm").getMethod("Y", String.class, type("bkas")).invoke(null, null, call(fix, "p"));
        Method add = type("ykf").getMethod("b", type("yjm"));
        add.invoke(builder, myLocation);
        add.invoke(builder, place);

        Object flags = RouteResponseArt.defaultFlags(host, "cgmx");
        Object inner = construct("bgxn", new Class<?>[]{Object.class}, flags);
        Object waypointWriter = construct("bgxn", new Class<?>[]{Object.class}, inner);
        Object packetWriter = construct("xsv", new Class<?>[]{type("bgxn")}, waypointWriter);
        Object preferences = Proxy.newProxyInstance(host, new Class<?>[]{type("bagn")}, (p, m, args) -> {
            if (m.getName().equals("W")) return args[1];
            throw new AssertionError("Unexpected feature flag access: " + m.getName());
        });
        Object service = construct("bmmn", new Class<?>[]{type("bdza"), type("bozi"), type("bagn"), type("bvsz"),
                type("xsu"), type("bfoz"), type("bwmf"), type("azkk")}, null, null, preferences, null,
                packetWriter, null, null, null);
        Method serialize = type("bmmn").getDeclaredMethod("e", type("ykg"), type("cqzr"), type("cqzj"));
        serialize.setAccessible(true);
        return serialize.invoke(service, call(builder, "a"), constant("bmmn", "a"), constant("cqzj", "a"));
    }

    Object candidate(Object request, byte[] response) throws Exception {
        Class<?> instant = type("j$.time.Instant");
        Class<?> duration = type("j$.time.Duration");
        Object epoch = instant.getMethod("ofEpochMilli", long.class).invoke(null, 12345L);
        Object elapsed = duration.getMethod("ofMillis", long.class).invoke(null, 200L);
        Object routes = RouteResponseArt.parseRoutes(host, response);
        return type("bmmj").getMethod("a", type("cqzl"), instant, instant, duration, type("yho"), Context.class,
                boolean.class, type("ckpn"), type("yii")).invoke(null, request, epoch, epoch, elapsed,
                routes, context, false, constant("ckpn", "c"), constant("yii", "a"));
    }

    /** Replay supplied provider plans through the same online request and candidate reader as a real deviation. */
    static Object readReplacement(ClassLoader host, Context context, Coordinates origin, Coordinates destination,
                                  List<RoutePlan> plans) throws Exception {
        NativeRerouteFixture fixture = new NativeRerouteFixture(host, context, origin, destination);
        RoutePlan.Mode travelMode = plans.get(0).mode;
        Object request = fixture.serializeRequest(travelMode);
        NativeRouteRequest decoded = NativeRouteRequest.parseReroute((byte[]) call(request, "toByteArray"),
                origin, destination, travelMode, reason -> { throw new AssertionError("Rejected native " + travelMode + " request: " + reason); });
        check(decoded != null && decoded.selectedMode() == travelMode);
        String[] issued = new String[1];
        byte[] response = NativeRouteResponse.buildReroute(plans, decoded, (id, chosen) -> issued[0] = id);
        Object group = fixture.field(fixture.candidate(request, response), "b");
        Method eligible = fixture.type("bmmc").getDeclaredMethod("j", fixture.type("yiq"));
        eligible.setAccessible(true);
        check((Boolean) eligible.invoke(null, group));
        Object selected = call(group, "f");
        check(issued[0] != null && issued[0].equals(call(fixture.field(selected, "ac"), "M")));
        return selected;
    }

    private void run() throws Exception {
        Constructor<RerouteOwner> owner = RerouteOwner.class.getDeclaredConstructor(HostSymbols.class, java.util.function.BooleanSupplier.class, java.util.function.BiPredicate.class, boolean.class);
        owner.setAccessible(true);
        owner.newInstance(new HostSymbols(host), (java.util.function.BooleanSupplier) () -> true, (java.util.function.BiPredicate<Coordinates, Coordinates>) NavigationTrialArea::allowsReroute, true); // Resolve every member to which tickets are bound.
        Object request = serializeRequest();
        Object body = field(request, "c");
        List<?> waypoints = (List<?>) field(body, "e");
        check(field(field(body, "u"), "c").equals(11) && field(field(body, "u"), "d").equals(4));
        check(field(body, "g").equals(4));
        check(waypoints.size() == 2 && field(waypoints.get(0), "f") == null); // My location on the wire.
        check(field(waypoints.get(1), "f") != null);
        List<?> resolved = (List<?>) type("bmmj").getMethod("b", type("cqzl"), Context.class)
                .invoke(null, request, context);
        for (int i = 0; i < 2; i++) {
            Object point = call(resolved.get(i), "m");
            Coordinates actual = Coordinates.wgs84((double) field(point, "a"), (double) field(point, "b"));
            check(actual.distanceMetersTo(i == 0 ? OFF_ROUTE : DESTINATION) < 0.1);
        }
        byte[] packet = (byte[]) call(request, "toByteArray");
        check(NativeRouteRequest.parse(packet) == null);
        NativeRouteRequest decoded = NativeRouteRequest.parseReroute(packet, OFF_ROUTE, DESTINATION, RoutePlan.Mode.DRIVING,
                reason -> { throw new AssertionError("Rejected Maps packet: " + reason); });
        check(decoded != null && decoded.selectedMode() == RoutePlan.Mode.DRIVING);
        check(Arrays.equals(decoded.originWaypoint, (byte[]) call(waypoints.get(0), "toByteArray")));
        check(Arrays.equals(decoded.destinationWaypoint, (byte[]) call(waypoints.get(1), "toByteArray")));
        check(NativeRouteRequest.parseReroute(packet, JUNCTION, DESTINATION) == null);
        check(NativeRouteRequest.parseReroute(packet, OFF_ROUTE, JUNCTION) == null);

        List<RoutePlan.Step> steps = Arrays.asList(
                new RoutePlan.Step(RoutePlan.Mode.DRIVING, "向东行驶后左转",
                        Arrays.asList(OFF_ROUTE.toGcj02(), JUNCTION.toGcj02()), 171, 30),
                new RoutePlan.Step(RoutePlan.Mode.DRIVING, "行驶至目的地",
                        Arrays.asList(JUNCTION.toGcj02(), DESTINATION.toGcj02()), 222, 44).withTurn(RoutePlan.Turn.LEFT));
        RoutePlan previewOnly = new RoutePlan(Provider.AMAP, RoutePlan.Mode.DRIVING, 393, 74, steps);
        RoutePlan complete = new RoutePlan(Provider.AMAP, RoutePlan.Mode.DRIVING, 393, 74, steps, true);
        Method eligible = type("bmmc").getDeclaredMethod("j", type("yiq")); // Used by the online REROUTE callback.
        eligible.setAccessible(true);
        Object preview = candidate(request, NativeRouteResponse.build(Collections.singletonList(previewOnly),
                decoded.originWaypoint, decoded.origin, decoded.destinationWaypoint, decoded.destination,
                decoded.tabModes, decoded.selectedTab));
        check(Boolean.FALSE.equals(eligible.invoke(null, field(preview, "b"))));
        String[] issued = {null};
        byte[] bytes = NativeRouteResponse.buildReroute(Arrays.asList(previewOnly, complete), decoded, (id, plan) -> {
            check(plan == complete && issued[0] == null);
            issued[0] = id;
        });
        Object batch = field(candidate(request, bytes), "b");
        Object selected = call(batch, "f");
        check(Boolean.TRUE.equals(eligible.invoke(null, batch)) && Boolean.TRUE.equals(field(selected, "Q")));
        check(issued[0] != null && issued[0].equals(call(field(selected, "ac"), "M")));
        NamedDestinationFixture.verify(host, context, this, complete, OFF_ROUTE, DESTINATION);
        System.out.println("activeNavigation=true myLocationResolvedFromPacketFix=true ordinaryPreviewIgnored=true"
                + " mismatchedEndpointsRejected=true previewCandidateEligible=false replacementCandidateEligible=true"
                + " issuedIdRetained=true");
    }

    private static void check(boolean value) { if (!value) throw new AssertionError("Unexpected reroute contract"); }
}
