package com.ypemc.mapferry.hook;

import android.content.Context;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import com.ypemc.mapferry.hook.NativePlaceResponse.Wire;
import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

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

    private Object allocate(String name) throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        var instance = unsafe.getDeclaredField("theUnsafe");
        instance.setAccessible(true);
        return unsafe.getMethod("allocateInstance", Class.class).invoke(instance.get(null), type(name));
    }

    private void set(Object target, String name, Object value) throws Exception {
        var f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    // Recreate the reviewed fields on the actual Maps classes without starting a trip.
    private void validateEnvelope(Object model, String id, Object request) throws Exception {
        Object network = allocate("caud"), job = allocate("bmmc"), fix = syntheticFix();
        Object future = construct("com.google.common.util.concurrent.SettableFuture", new Class<?>[0]);
        set(job, "r", request);
        set(job, "B", true);
        set(job, "q", model);
        set(job, "t", new HostSymbols(host).enumValue("bmlz", "REROUTE"));
        set(job, "G", fix);
        set(job, "K", future);
        set(job, "O", network);
        Object callback = construct("aylz", new Class<?>[]{Object.class, int.class}, job, 19);
        Object online = construct("bmlx", new Class<?>[]{type("j$.time.Instant"), type("bhrb"),
                Context.class, boolean.class, type("azyi")}, null, null, context, false, callback);
        Object wrapper = construct("xsj", new Class<?>[]{type("xsh")}, online);
        Object packet = construct("xsi", new Class<?>[]{type("cqzl"), type("azyg"), boolean.class,
                long.class, type("azyi"), boolean.class}, request, null, false, 0L, wrapper, false);
        HostSymbols symbols = new HostSymbols(host);
        RerouteOwner owner = new RerouteOwner(symbols, id::equals, (a, b) -> a.distanceMetersTo(origin) < 1
                && b.distanceMetersTo(destination) < 1);
        RouteEnvelope envelope = new RouteEnvelope(symbols);
        Object handle = java.lang.reflect.Proxy.newProxyInstance(host, new Class<?>[]{type("azyb")},
                (receiver, method, args) -> false);
        check(owner.sending(network, online, request) == null);
        synchronized (job) {
            check(owner.sending(network, online, new Object()) == null);
            var publish = owner.sending(network, envelope.subscriber(packet), envelope.body(packet));
            check(publish != null);
            publish.accept(handle);
            set(job, "k", handle);
        }
        var ticket = owner.take(request);
        check(ticket != null && ticket.isCurrent() && owner.take(request) == null && ticket.provider() == Provider.AMAP);
        set(job, "k", null);
        check(!ticket.isCurrent());
        set(job, "k", handle);
        ((java.util.concurrent.Future<?>) future).cancel(false);
        check(ticket.hostFinished() && !ticket.isCurrent());
        System.out.println("onlineCallbackMatched=true jobFutureAndHandleChecked=true staleJobRejected=true");
    }

    // Run the same state reducers as wdt.p/o/f without a Maps account, GPS or RPC.
    private void validatePrefetch() throws Exception {
        HostSymbols symbols = new HostSymbols(host);
        Object mixed = symbols.enumValue("cjqq", "MIXED"), summary = symbols.enumValue("cjqq", "SUMMARY");
        Object packet = proto("cqzl", RouteRequestFixture.samplePlacePrefetch());
        byte[] original = (byte[]) call(packet, "toByteArray");
        Object body = field(packet, "c");
        Object end = ((List<?>) field(body, "e")).get(1);
        Object selected = type("yjm").getMethod("aa", type("cjur"), Context.class).invoke(null, end, context);
        Coordinates fix = Coordinates.wgs84(39.901434, 116.421122);
        Object from = type("yjm").getMethod("Y", String.class, type("bkas")).invoke(null, null,
                construct("bkas", new Class<?>[]{double.class, double.class}, fix.latitude, fix.longitude));
        Method update = type("wdt").getMethod("j", java.util.function.Function.class);
        Class<?>[] change = {Object.class, int.class};
        Object network = allocate("caud");
        RouteWaypointNames online = new RouteWaypointNames(symbols, context.getResources());
        for (boolean downgrade : new boolean[]{false, true}) {
            Object builder = construct("ykf", new Class<?>[0]);
            set(builder, "q", mixed);
            set(builder, "a", field(body, "i"));
            set(builder, "c", field(body, "u"));
            Method add = type("ykf").getMethod("b", type("yjm"));
            add.invoke(builder, from);
            add.invoke(builder, selected);
            Object selection = call(builder, "a"), cancellation = field(selection, "u");
            Constructor<?> create = type("wdt").getDeclaredConstructors()[0];
            create.setAccessible(true);
            Object[] services = new Object[create.getParameterCount()];
            services[0] = context;
            services[7] = network;
            Object fetcher = create.newInstance(services);
            var subscriber = symbols.declaredField(type("wdt"), "D");
            subscriber.setAccessible(true);
            Object callback = subscriber.get(fetcher);
            synchronized (fetcher) {
                update.invoke(fetcher, construct("wdr", new Class<?>[]{type("wdv"), boolean.class, boolean.class, type("ykg")},
                        constant("wdv", "b"), false, true, selection));
                update.invoke(fetcher, construct("aio", change, packet, 20));
                check(call(call(fetcher, "b"), "d") == mixed);
                if (downgrade) {
                    check(online.observe(network, callback, packet, () -> null) == null);
                    var commit = online.observe(network, callback, packet, () -> fix);
                    check(commit != null);
                    commit.afterSend().accept(new Object());
                }
                // Change only the response in the control. Then apply the unmodified
                // full response after downgrading the matching network dispatch.
                Wire reply = new Wire(), tactile = new Wire(), directions = new Wire(), trip = new Wire();
                trip.integer(42, downgrade ? 4 : 1);
                directions.message(2, trip);
                tactile.message(1, directions);
                reply.message(1, tactile);
                Object routes = RouteResponseArt.parseRoutes(host, reply.toByteArray());
                Object first = type("yho").getMethod("x", int.class).invoke(routes, 0);
                check(call(first, "w") == (downgrade ? symbols.enumValue("cjqq", "TURN_BY_TURN") : summary));
                Object response = construct("yhr", new Class<?>[0]);
                set(response, "b", routes);
                set(response, "d", call(selection, "c"));
                set(response, "e", field(selection, "j"));
                type("yhr").getMethod("c", type("cqzl")).invoke(response, packet);
                Object snapshot = construct("yhs", new Class<?>[]{type("yhr")}, response);
                update.invoke(fetcher, construct("aio", change, snapshot, 16));
                Object cache = call(fetcher, "b");
                check(call(cache, "d") == (downgrade ? summary : mixed));
                verifyClick(cache, selected, downgrade);
                check(packet.equals(field(cache, "f")) && field(cache, "e") == selection && field(cache, "g") == snapshot);
                check(field(selection, "u") == cancellation && Arrays.equals(original, (byte[]) call(packet, "toByteArray")));
            }
        }
        System.out.println("prefetch responseOnly=MIXED networkDispatch=SUMMARY originalRequestResponseAndToken=true");
    }

    private Object returning(String api, Object value) throws Exception {
        return Proxy.newProxyInstance(host, new Class<?>[]{type(api)}, (p, m, args) -> value);
    }

    // End the native click at vxz.f's executor. The two request classes differ
    // in whether they carry a pre-existing fetcher. Nothing is sent from here.
    private void verifyClick(Object cache, Object selected, boolean fresh) throws Exception {
        Object fix = syntheticFix(), position = allocate("ajsa"), state = construct("ajro", new Class<?>[]{});
        set(state, "a", constant("ajrn", "c"));
        set(position, "A", fix);
        set(position, "B", state);
        set(position, "F", allocate("ajxf"));
        set(position, "ad", true);
        Object settings = allocate("bkxy"), config = allocate("bkri");
        set(config, "g", new java.util.concurrent.atomic.AtomicBoolean(true));
        set(config, "a", returning("bwto", false));
        set(settings, "f", config);
        Object fetcher = Proxy.newProxyInstance(host, new Class<?>[]{type("vyo")},
                (p, m, args) -> "b".equals(m.getName()) ? cache : null);
        Object[] submission = {null};
        Object router = allocate("vxz");
        set(router, "s", (java.util.concurrent.Executor) task -> submission[0] = task);
        Object card = allocate("anix");
        set(card, "J", position);
        set(card, "D", fix);
        set(card, "x", returning("bhrb", 1001L));
        set(card, "C", 1000L);
        set(card, "n", true);
        set(card, "j", fetcher);
        set(card, "i", selected);
        set(card, "h", returning("ooc", null));
        set(card, "l", constant("ckpk", "a"));
        set(card, "c", returning("cuks", router));
        set(card, "f", returning("crko", settings));
        check(Boolean.TRUE.equals(type("anix").getMethod("l", boolean.class).invoke(card, true)));
        Object button = allocate("aveb");
        set(button, "d", card);
        set(button, "f", returning("bwjl", returning("bwhm", null)));
        set(button, "l", allocate("beet"));
        set(button, "m", RouteResponseArt.defaultFlags(host, "cgtk"));
        type("aveb").getMethod("d", type("bdor")).invoke(button, constant("bdor", "a"));
        check(submission[0] != null);
        Object action = field(submission[0], "b");
        check(type(fresh ? "vyy" : "vyw").isInstance(action));
        check(call(action, "d") == (fresh ? null : fetcher));
        if (fresh) {
            List<?> endpoints = (List<?>) field(action, "h");
            check(endpoints.size() == 1 && endpoints.get(0) == selected);
        }
        System.out.println("placeDirectionsClick cacheUsable=true reuse=" + !fresh + " fresh=" + fresh);
    }

    private void verifyResponse(Object request, byte[] bytes, String expected) throws Exception {
        Object network = allocate("caud");
        set(network, "a", (java.util.concurrent.Executor) Runnable::run);
        Object[] delivered = {null};
        Object notify = Proxy.newProxyInstance(host, new Class<?>[]{type("azyi")}, (p, m, args) -> {
            if (!m.getName().equals("qX") || delivered[0] != null || field(args[0], "a") != request)
                throw new AssertionError("Response reached a different request");
            delivered[0] = args[1];
            return null;
        });
        Class<?> instant = type("j$.time.Instant");
        Method instantAt = instant.getMethod("ofEpochMilli", long.class);
        Object clock = Proxy.newProxyInstance(host, new Class<?>[]{type("bhrb")}, (p, m, args) -> {
            if ("f".equals(m.getName())) return instantAt.invoke(null, 12545L);
            if ("a".equals(m.getName())) return 200L;
            throw new AssertionError("Unexpected timing request");
        });
        Object online = construct("bmlx", new Class<?>[]{instant, type("bhrb"), Context.class, boolean.class, type("azyi")},
                instantAt.invoke(null, 12345L), clock, context, false, notify);
        Object wrapper = construct("xsj", new Class<?>[]{type("xsh")}, online);
        Object packet = construct("xsi", new Class<?>[]{type("cqzl"), type("azyg"), boolean.class,
                long.class, type("azyi"), boolean.class}, request, null, false, 0L, wrapper, false);
        RouteEnvelope envelope = new RouteEnvelope(new HostSymbols(host));
        Object proto = proto("cqzm", bytes);
        for (boolean reason : new boolean[]{false, true}) {
            RouteEnvelope.Call canceled = envelope.new Call(network, packet, request);
            Object handle = canceled.handle;
            boolean stopped = reason ? (boolean) type("azyb").getMethod("b", String.class).invoke(handle, "test")
                    : (boolean) type("azyb").getMethod("a").invoke(handle);
            check(stopped && canceled.result.isCancelled() && !canceled.success(proto) && delivered[0] == null);
        }
        RouteEnvelope.Call live = envelope.new Call(network, packet, request);
        check(live.success(proto) && !live.success(proto) && delivered[0] != null);
        Object model = call(field(delivered[0], "b"), "f");
        check(expected.equals(call(field(model, "ac"), "M")));
        System.out.println("typedResponse=xsj+bmlx bothCancellations=true duplicateIgnored=true");
    }

    private void verifyPolicy() throws Exception {
        RouteEnvelope envelope = new RouteEnvelope(new HostSymbols(host));
        Object network = allocate("caud");
        boolean[] allowed = {true, true};
        Object policy = Proxy.newProxyInstance(host, new Class<?>[]{type("axkb")}, (p, m, args) -> {
            if ("q".equals(m.getName())) return allowed[0];
            if ("r".equals(m.getName())) return allowed[1];
            throw new AssertionError("Unexpected network check");
        });
        set(network, "b", construct("bgxn", new Class<?>[]{Object.class}, policy));
        Object client = allocate("axmg");
        set(client, "b", construct("azyf", new Class<?>[0]));
        Object factory = construct("xsk", new Class<?>[]{type("axmg"), type("crko")}, client, null);
        Method pack = type("xsk").getMethod("a", type("cqzl"), boolean.class, boolean.class, long.class,
                type("xsh"), boolean.class);
        Object subscriber = returning("xsh", null);
        for (boolean preview : new boolean[]{true, false}) {
            Object packet = pack.invoke(factory, constant("cqzl", "a"), false, false, 0L, subscriber, preview);
            check(envelope.subscriber(packet) == subscriber);
            allowed[0] = false;
            check(!envelope.allowed(network, packet));
            allowed[0] = true;
            allowed[1] = false;
            check(envelope.allowed(network, packet) == preview);
            allowed[1] = true;
            check(envelope.allowed(network, packet));
        }
        System.out.println("verifiedOnlineAndOfflinePolicy=true nativePacketFactory=true");
    }

    private void run() throws Exception {
        verifyPolicy();
        validatePrefetch();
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
        validateEnvelope(selected, issued[0], request);
        verifyResponse(request, bytes, issued[0]);
        NamedDestinationFixture.verify(host, context, this, complete, OFF_ROUTE, DESTINATION);
        System.out.println("activeNavigation=true myLocationResolvedFromPacketFix=true ordinaryPreviewIgnored=true"
                + " mismatchedEndpointsRejected=true previewCandidateEligible=false replacementCandidateEligible=true"
                + " issuedIdRetained=true");
    }

    private static void check(boolean value) { if (!value) throw new AssertionError("Unexpected reroute contract"); }
}
