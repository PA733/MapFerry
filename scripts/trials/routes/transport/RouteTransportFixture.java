package cn.mapsbridge.hook;

import android.os.Handler;
import com.google.common.util.concurrent.AbstractFuture;
import com.google.common.util.concurrent.ListenableFuture;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import cn.mapsbridge.ipc.SearchClient;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;

/** Runs the installed hook against a deterministic host network executor and real Guava futures. */
public final class RouteTransportFixture implements NativeRouteTransport.Delegate {
    public static final class HostFuture extends AbstractFuture<Object> {
        public boolean m(Object value) { return set(value); }
        public boolean n(Throwable failure) { return setException(failure); }
        public boolean o(ListenableFuture<?> original) { return setFuture(original); }
    }

    public static class Proto {
        byte[] payload;
        public byte[] toByteArray() { return payload; }
        public static Proto parseFrom(Proto prototype, byte[] bytes) {
            check(prototype == Response.a && bytes.length > 0, "decoded provider response");
            Response result = new Response();
            result.payload = bytes;
            return result;
        }
    }
    public static final class Request extends Proto {
        public final Directions c = new Directions();
        Request(int context, int mode) { payload = RouteRequestFixture.sampleRequest(context, mode); }
        Request(byte[] payload) { this.payload = payload; }
    }
    public static final class Directions { public List<?> e = List.of(); }
    public record Feature(String m) {}
    public record Waypoint(String C, String B, Feature k) {}
    public static final class Writer {
        public Object av(Waypoint waypoint, boolean withName) { throw new AssertionError(); }
    }
    public static final class Response extends Proto { public static final Response a = new Response(); }
    public static final class Network {
        final ArrayDeque<Runnable> queued = new ArrayDeque<>();
        public final Executor c = queued::add;
        void drain() { while (!queued.isEmpty()) queued.remove().run(); }
    }

    public final class Call {
        public final Network a = network;
        public final Proto d;
        final Object argument = new Object();
        final HostFuture original = new HostFuture();
        int attempts;
        Call(Proto message) { d = message; }
        public ListenableFuture<?> a(Object arg) {
            check(arg == argument, "same transport argument");
            return (ListenableFuture<?>) hooks.callback.apply(new HostHooks.Chain(this, arg, () -> {
                attempts++;
                return original;
            }));
        }
    }

    private final HostHooks hooks = new HostHooks();
    private final Network network = new Network();
    private final NativeRouteTransport transport;
    private SearchClient.RouteListener callback;
    private List<RoutePlan> plans;
    private Provider requestedProvider;
    private int starts, releases;
    private final List<String> notices = new ArrayList<>();
    private boolean enabled = true;
    private Set<RoutePlan.Mode> allowedModes = Set.of(RoutePlan.Mode.DRIVING);
    private Set<RoutePlan.Mode> navigationRequested;
    private RoutePlan.Mode rerouteMode;
    private Consumer<String> aliasReply;
    private int aliasCancels;

    private RouteTransportFixture() throws Exception {
        ClassLoader symbols = new ClassLoader(getClass().getClassLoader()) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return switch (name) {
                    case "azql" -> Call.class;
                    case "azqr" -> Network.class;
                    case "cqzl" -> Request.class;
                    case "cqzm" -> Response.class;
                    case "cqzd" -> Directions.class;
                    case "yjm" -> Waypoint.class;
                    case "bkal" -> Feature.class;
                    case "bgxn" -> Writer.class;
                    case "cnrh" -> Proto.class;
                    case "com.google.common.util.concurrent.SettableFuture" -> HostFuture.class;
                    default -> super.loadClass(name);
                };
            }
        };
        transport = NativeRouteTransport.install(hooks, new HostSymbols(symbols), this);
        transport.useWaypointNames(RouteWaypointNames.install(hooks, new HostSymbols(symbols),
                () -> "地图上的点", this::enabled));
    }

    static NativeRouteTransport transportWithOwner(NativeRouteTransport.Reroutes owner) throws Exception {
        NativeRouteTransport transport = new RouteTransportFixture().transport;
        transport.enableRerouting(owner);
        return transport;
    }

    @Override public boolean enabled() { return enabled; }
    @Override public void showRouteIssues(String message) { notices.add(message); }
    @Override public Set<RoutePlan.Mode> navigationModes() { return allowedModes; }
    @Override public Runnable localAliasName(long high, long low, Consumer<String> reply) {
        check(high == 0xfff1000000000001L && low == -1L, "lookup uses complete feature ID");
        aliasReply = reply;
        return () -> aliasCancels++;
    }
    @Override public Coordinates currentMainlandFix() { throw new AssertionError("fixed-endpoint query requested GPS"); }
    @Override public Runnable plan(List<RoutePlan.Mode> modes, Coordinates start, Coordinates end,
            SearchClient.RouteListener listener) {
        throw new AssertionError("Missing per-mode navigation consent");
    }

    @Override public Runnable plan(List<RoutePlan.Mode> modes, Coordinates start, Coordinates end,
            Set<RoutePlan.Mode> withNavigation, SearchClient.RouteListener listener) {
        navigationRequested = Set.copyOf(withNavigation);
        starts++;
        callback = listener;
        plans = new ArrayList<>();
        for (var mode : modes) plans.add(plan(mode, start, end));
        return () -> releases++;
    }

    @Override public Runnable reroute(Provider expected, RoutePlan.Mode mode, Coordinates start, Coordinates end,
            SearchClient.RouteListener listener) {
        check(start == RouteRequestFixture.REROUTE_FIX && end == RouteRequestFixture.REROUTE_DESTINATION,
                "use the current navigation sample and original destination");
        starts++;
        callback = listener;
        requestedProvider = expected;
        rerouteMode = mode;
        plans = List.of(plan(expected, mode, start, end), guidedPlan(expected, mode, start, end));
        return () -> releases++;
    }

    private static final class Ticket implements NativeRouteTransport.RerouteTicket {
        private final Provider source;
        private final RoutePlan.Mode mode;
        Ticket(Provider source, RoutePlan.Mode mode) {
            this.source = source;
            this.mode = mode;
        }
        public RoutePlan.Mode mode() { return mode; }
        boolean current = true;
        boolean done;
        RoutePlan issuedPlan;
        String id;
        public Provider provider() { return source; }
        public Coordinates origin() { return RouteRequestFixture.REROUTE_FIX; }
        public Coordinates destination() { return RouteRequestFixture.REROUTE_DESTINATION; }
        public boolean isCurrent() { return current; }
        public boolean hostFinished() { return done; }
        public void issued(String id, RoutePlan plan) { this.id = id; issuedPlan = plan; }
    }

    private enum Outcome {
        COMPLETE, STALE, CANCEL, HOST_FINISHED, FAILURE, INCOMPLETE, WRONG_SOURCE, MIXED_SOURCES,
        NAV_DISABLED, NAV_REVOKED, WRONG_REQUEST_MODE, WRONG_RESULT_MODE, ALREADY_BACKGROUND, ACTIVITY_PAUSED, CONFIG_CHANGED
    }

    private void rerouteTrial(Provider source, RoutePlan.Mode mode, Outcome outcome) throws Exception {
        RoutePlan.Mode otherMode = mode == RoutePlan.Mode.DRIVING ? RoutePlan.Mode.WALKING : RoutePlan.Mode.DRIVING;
        allowedModes = Set.of(mode, RoutePlan.Mode.TRANSIT);
        Ticket ticket = new Ticket(source, mode);
        Request owned = new Request(RouteRequestFixture.sampleReroute(outcome == Outcome.WRONG_REQUEST_MODE ? otherMode : mode));
        transport.enableRerouting(payload -> payload == owned ? ticket : null);
        if (outcome == Outcome.NAV_DISABLED) {
            allowedModes = Set.of(otherMode);
            pass(owned);
            return;
        }
        if (outcome == Outcome.WRONG_REQUEST_MODE) {
            pass(owned);
            return;
        }
        if (outcome == Outcome.ALREADY_BACKGROUND) {
            enabled = false;
            transport.clearPreviews();
            pass(new Request(2, 0)); // An active navigation session does not authorize a background preview.
        }
        pass(new Request(owned.payload)); // Byte-identical Google request.
        Call call = new Call(owned);
        var result = call.a(call.argument);
        mainQueue();
        check(starts == 1 && call.attempts == 0 && requestedProvider == source && rerouteMode == mode,
                "send only to the source of the selected navigation route");
        if (outcome == Outcome.ACTIVITY_PAUSED) {
            enabled = false;
            transport.clearPreviews();
        }
        if (outcome == Outcome.CANCEL) result.cancel(false);
        if (outcome == Outcome.FAILURE) callback.onUnavailable();
        else if (outcome == Outcome.INCOMPLETE) callback.onRoutes(plans.subList(0, 1));
        else if (outcome == Outcome.WRONG_RESULT_MODE) {
            callback.onRoutes(List.of(guidedPlan(source, otherMode, ticket.origin(), ticket.destination())));
        } else if (outcome == Outcome.WRONG_SOURCE || outcome == Outcome.MIXED_SOURCES) {
            Provider other = source == Provider.AMAP ? Provider.BAIDU : Provider.AMAP;
            RoutePlan foreign = guidedPlan(other, mode, ticket.origin(), ticket.destination());
            callback.onRoutes(outcome == Outcome.MIXED_SOURCES ? List.of(plans.get(1), foreign) : List.of(foreign));
        } else callback.onRoutes(plans);
        network.drain();
        ticket.done = outcome == Outcome.HOST_FINISHED;
        if (outcome == Outcome.STALE || ticket.done) ticket.current = false;
        if (outcome == Outcome.NAV_REVOKED) allowedModes = Set.of(otherMode);
        if (outcome == Outcome.CONFIG_CHANGED) {
            // A settings notification invalidates outstanding work even if navigation stays enabled.
            transport.clear();
        }
        mainQueue();
        network.drain();
        check(releases == 1, "reroute subscription closed once");
        if (outcome == Outcome.COMPLETE || outcome == Outcome.ALREADY_BACKGROUND || outcome == Outcome.ACTIVITY_PAUSED) {
            var response = (Response) result.get(1, TimeUnit.SECONDS);
            check(transport.isIssuedNavigation(ticket.id), "only a delivered guided trip can own arrival");
            check(!transport.isIssuedNavigation(ticket.id + "-another"), "a similar opaque ID is not an arrival owner");
            transport.clearPreviews();
            check(transport.isIssuedNavigation(ticket.id), "activity pause keeps the active arrival owner");
            transport.clear();
            check(!transport.isIssuedNavigation(ticket.id), "reauthorizing cannot revive old trip ownership");
            check(ticket.issuedPlan == plans.get(1) && NativeRouteResponse.navigationTripProvider(ticket.id) == source
                    && NativeRouteResponse.navigationTripMode(ticket.id) == mode
                    && new String(response.payload, StandardCharsets.ISO_8859_1).contains(ticket.id)
                    && call.attempts == 0, "first complete alternative and its actual issued ID");
        } else if (outcome == Outcome.CANCEL || outcome == Outcome.HOST_FINISHED) {
            check(result.isCancelled() && ticket.id == null && call.attempts == 0, "cancel drops provider work");
        } else {
            check(ticket.id == null && call.attempts == 1, "restore original attempt and its parameters");
            Response fallback = new Response();
            call.original.m(fallback);
            check(result.get(1, TimeUnit.SECONDS) == fallback, "host fallback delivered");
        }
    }

    private static RoutePlan plan(RoutePlan.Mode mode, Coordinates start, Coordinates end) {
        return plan(Provider.AMAP, mode, start, end);
    }

    private static RoutePlan plan(Provider source, RoutePlan.Mode mode, Coordinates start, Coordinates end) {
        var step = new RoutePlan.Step(mode, "继续前行 " + mode.name(), List.of(start.toGcj02(), end.toGcj02()));
        return new RoutePlan(source, mode, 2000, 300, List.of(step));
    }

    private static RoutePlan guidedPlan(Provider source, RoutePlan.Mode mode, Coordinates start, Coordinates end) {
        String words = mode.name() + (mode == RoutePlan.Mode.DRIVING ? " 继续行驶" : " 沿人行道步行");
        var step = new RoutePlan.Step(mode, words, List.of(start.toGcj02(), end.toGcj02()), 715, 90)
                .withEnteringInstruction(words);
        return new RoutePlan(source, mode, 715, 90, List.of(step), true);
    }

    private static void mainQueue() {
        // Handler is supplied by a virtual main looper at runtime, with the Android SDK at compile time.
        try { Handler.class.getMethod("advance", long.class).invoke(null, 0L); }
        catch (ReflectiveOperationException wrongHandler) { throw new AssertionError(wrongHandler); }
    }

    private static void check(boolean value, String what) {
        if (!value) throw new AssertionError(what);
    }

    private void success(int mode) throws Exception {
        Call call = new Call(new Request(2, mode));
        var result = call.a(call.argument);
        mainQueue();
        var requested = NativeRouteRequest.parse(RouteRequestFixture.sampleRequest(2, mode)).selectedMode();
        check(navigationRequested.equals(allowedModes.contains(requested) ? Set.of(requested) : Set.of()),
                "navigation consent is specific to the queried mode");
        callback.onRoutes(plans);
        network.drain();
        mainQueue();
        Object value = result.get(1, TimeUnit.SECONDS);
        check(value instanceof Response && value != Response.a, "real route encoder completed the host future");
        check(starts == 1 && releases == 1 && call.attempts == 0, "single provider response");
        check(!result.cancel(false), "cancel after delivery");
    }

    private void mixed() throws Exception {
        Call call = new Call(new Request(RouteRequestFixture.sampleMixedRequest()));
        var result = call.a(call.argument);
        mainQueue();
        var modes = List.of(RoutePlan.Mode.DRIVING, RoutePlan.Mode.TRANSIT, RoutePlan.Mode.WALKING);
        check(navigationRequested.equals(allowedModes), "mixed queries preserve per-mode navigation consent");
        check(plans.stream().map(p -> p.mode).toList().equals(modes), "requested modes in order");
        var query = NativeRouteRequest.parse(call.d.payload);
        plans.replaceAll(p -> {
            if (p.mode != RoutePlan.Mode.TRANSIT) return guidedPlan(p.provider, p.mode, query.origin, query.destination);
            var ride = new RoutePlan.Step(p.mode, "TRANSIT 公交", List.of(query.origin.toGcj02(), query.destination.toGcj02()),
                    "1路", "甲站", "乙站", 2000, 300, RoutePlan.Vehicle.BUS, -1, "乙站", 1);
            return new RoutePlan(p.provider, p.mode, 2000, 300, List.of(ride), false, System.currentTimeMillis() / 1000 + 300);
        });
        callback.onRoutes(plans);
        network.drain();
        mainQueue();
        var response = (Response) result.get(1, TimeUnit.SECONDS);
        String encoded = new String(response.payload, StandardCharsets.ISO_8859_1);
        for (var mode : modes) check(encoded.contains(mode.name()), "mixed response missing " + mode);
        var ids = Pattern.compile("mapsbridge-(?:drive|walk|transit)-[a-f0-9-]+/AMAP/guidance/[a-f0-9-]+").matcher(encoded);
        var grantedModes = EnumSet.noneOf(RoutePlan.Mode.class);
        while (ids.find()) {
            String id = ids.group();
            check(transport.isIssuedNavigation(id), "delivered guided trip is tracked by exact ID");
            grantedModes.add(NativeRouteResponse.navigationTripMode(id));
        }
        check(grantedModes.equals(allowedModes), "only authorized modes carry navigation IDs in a mixed response");
        check(starts == 1 && releases == 1 && call.attempts == 0, "mixed provider response completed once");
    }

    private void revokeMixedMode() throws Exception {
        allowedModes = Set.of(RoutePlan.Mode.DRIVING, RoutePlan.Mode.WALKING);
        Call call = new Call(new Request(RouteRequestFixture.sampleMixedRequest()));
        var result = call.a(call.argument);
        mainQueue();
        callback.onRoutes(plans);
        allowedModes = Set.of(RoutePlan.Mode.DRIVING); // Walking revoked while the mixed response is queued.
        network.drain();
        mainQueue();
        network.drain();
        assertRestored(call, result);
    }

    private void missingWaypointName() throws Exception {
        // Different objects with identical protobuf value/coordinates must keep separate names.
        Object first = new String("same encoded point"), second = new String("same encoded point");
        hooks.waypointWriter.apply(new HostHooks.Chain(null,
                new Object[]{new Waypoint("Gate A", null, null), false}, () -> first));
        hooks.waypointWriter.apply(new HostHooks.Chain(null,
                new Object[]{new Waypoint(null, "Gate B", null), false}, () -> second));
        for (Object encoded : List.of(first, second, new String("same encoded point"))) {
            Request request = new Request(2, 0);
            request.c.e = List.of(new Object(), encoded);
            Call call = new Call(request);
            var result = call.a(call.argument);
            mainQueue();
            callback.onRoutes(plans);
            network.drain();
            mainQueue();
            String response = new String(((Proto) result.get()).payload, StandardCharsets.ISO_8859_1);
            check(response.contains("Gate A") == (encoded == first), "first exact selected title");
            check(response.contains("Gate B") == (encoded == second), "host label alone names only the same waypoint");
            check(aliasReply == null, "coordinate selections never resolve aliases");
        }
    }

    private void localizedCoordinateTitle() throws Exception {
        String placeholder = "地图上的点";
        Object anonymous = new Object(), genuine = new Object(), labeled = new Object();
        Waypoint[] models = {
                new Waypoint(placeholder, null, null),
                new Waypoint(placeholder, null, new Feature("0x1:0x72")),
                new Waypoint(placeholder, "East lobby", null)
        };
        Object[] encoded = {anonymous, genuine, labeled};
        for (int i = 0; i < models.length; i++) {
            Object end = encoded[i];
            hooks.waypointWriter.apply(new HostHooks.Chain(null, new Object[]{models[i], false}, () -> end));
            Request request = i == 1 ? new Request(RouteRequestFixture.sampleAliasDestination("0x1:0x72"))
                    : new Request(2, 0);
            request.c.e = List.of(new Object(), end);
            Call call = new Call(request);
            var result = call.a(call.argument);
            mainQueue();
            callback.onRoutes(plans);
            network.drain();
            mainQueue();
            String response = new String(((Proto) result.get()).payload, StandardCharsets.UTF_8);
            check(response.contains(placeholder) == (end == genuine), "only a named feature can retain the localized placeholder");
            check(response.contains("East lobby") == (end == labeled), "explicit label survives a generated title");
        }
    }

    private void aliasName(boolean revoke) throws Exception {
        Request request = new Request(RouteRequestFixture.sampleAliasDestination("0xfff1000000000001:0xffffffffffffffff"));
        Call call = new Call(request);
        var result = call.a(call.argument);
        mainQueue();
        check(aliasReply != null && starts == 0, "resolve local alias before projection");
        if (revoke) transport.clear();
        aliasReply.accept("Gate from stored alias");
        if (revoke) {
            network.drain();
            check(starts == 0 && aliasCancels == 1 && call.attempts == 1, "revoked lookup is discarded");
            return;
        }
        callback.onRoutes(plans);
        network.drain();
        mainQueue();
        String response = new String(((Proto) result.get()).payload, StandardCharsets.ISO_8859_1);
        check(response.contains("Gate from stored alias") && aliasCancels == 1, "alias title sent to native model");
    }

    private void emptyTransit(int activeTab) throws Exception {
        Call call = new Call(new Request(RouteRequestFixture.mixedRequest(activeTab)));
        var result = call.a(call.argument);
        mainQueue();
        callback.onRoutes(plans.stream().filter(plan -> plan.mode != RoutePlan.Mode.TRANSIT).toList());
        network.drain();
        mainQueue();
        var response = (Response) result.get(1, TimeUnit.SECONDS);
        String encoded = new String(response.payload, StandardCharsets.ISO_8859_1);
        check(encoded.contains("WALKING") && encoded.contains("DRIVING") && !encoded.contains("TRANSIT"),
                "available routes survive a successfully empty transit tab");
        check(starts == 1 && releases == 1 && call.attempts == 0, "one provider batch serves all three tabs");
    }

    private void missingTransit(Request request, boolean failed) throws Exception {
        Call call = new Call(request);
        var result = call.a(call.argument);
        mainQueue();
        if (failed) callback.onUnavailable();
        else callback.onRoutes(List.of());
        network.drain();
        mainQueue();
        network.drain();
        assertRestored(call, result);
    }

    private void previewIssues(Request request, Map<RoutePlan.Mode, Integer> issues, String expected, boolean cancel)
            throws Exception {
        Call call = new Call(request);
        var result = call.a(call.argument);
        mainQueue();
        var available = plans.stream().filter(plan -> !issues.containsKey(plan.mode)).toList();
        callback.onRoutes(available, issues);
        network.drain();
        check(notices.isEmpty(), "no warning before host delivery");
        if (cancel) result.cancel(false);
        mainQueue();
        callback.onRoutes(available, issues);
        mainQueue();
        check(call.attempts == 0 && releases == 1, "no native retry or duplicate");
        check(notices.equals(cancel ? List.of() : List.of(expected)), "one summary only for a delivered preview");
        if (cancel) return;
        String body = new String(((Response) result.get(1, TimeUnit.SECONDS)).payload, StandardCharsets.ISO_8859_1);
        for (RoutePlan plan : plans) {
            check(body.contains(plan.mode.name()) == available.contains(plan), "only available modes have trips");
        }
    }

    private void unexpectedMode() throws Exception {
        Request request = new Request(2, 0);
        Call call = new Call(request);
        var result = call.a(call.argument);
        mainQueue();
        var endpoints = NativeRouteRequest.parse(request.payload);
        plans.add(plan(RoutePlan.Mode.WALKING, endpoints.origin, endpoints.destination));
        callback.onRoutes(plans); // Driving-only request with an extraneous walking plan.
        network.drain();
        mainQueue();
        network.drain();
        assertRestored(call, result);
    }

    private void assertRestored(Call call, ListenableFuture<?> result) throws Exception {
        check(starts == 1 && releases == 1 && call.attempts == 1, "unsupported response resumes once");
        Object google = new Object();
        call.original.m(google);
        check(result.get(1, TimeUnit.SECONDS) == google, "returned the original host result");
    }

    private void restore(boolean pause, boolean cancelRelay) throws Exception {
        Call call = new Call(new Request(2, 0));
        var result = call.a(call.argument);
        mainQueue();
        if (pause) {
            callback.onRoutes(plans); // The encoder is queued but has not run.
            enabled = false;
            transport.clearPreviews();
            enabled = true; // Resuming before queued work completes must not resurrect it.
        } else {
            callback.onUnavailable();
        }
        callback.onRoutes(plans); // Late arrival after hand-off must not replace the original response.
        network.drain();
        mainQueue();
        network.drain();
        check(call.attempts == 1 && starts == 1 && releases == 1 && !result.isDone(), "resumed exactly once");
        if (cancelRelay) {
            check(result.cancel(false) && call.original.isCancelled(), "cancel propagated after hand-off");
            mainQueue();
        } else {
            Object nativeValue = new Object();
            call.original.m(nativeValue);
            check(result.get(1, TimeUnit.SECONDS) == nativeValue, "original response was relayed");
        }
    }

    private void cancel(Proto request, boolean beforeStart) {
        Call call = new Call(request);
        var result = call.a(call.argument);
        if (!beforeStart) {
            mainQueue();
            callback.onRoutes(plans); // The provider has replied; Maps cancels before projection is delivered.
        }
        check(result.cancel(false), "cancel host result");
        mainQueue();
        network.drain();
        mainQueue();
        int expected = beforeStart ? 0 : 1;
        check(result.isCancelled() && starts == expected && releases == expected && call.attempts == 0, "cancel suppresses stale reply");
    }

    private void pauseBeforePreviewStarts() throws Exception {
        Call preview = new Call(new Request(2, 0));
        var result = preview.a(preview.argument);
        enabled = false;
        transport.clearPreviews();
        enabled = true;
        mainQueue();
        network.drain();
        check(starts == 0 && releases == 0 && preview.attempts == 1,
                "a queued preview is invalidated even if the activity already resumed");
        Response fallback = new Response();
        preview.original.m(fallback);
        check(result.get(1, TimeUnit.SECONDS) == fallback, "original queued preview response is relayed");
    }

    private void pass(Proto payload) {
        Call call = new Call(payload);
        check(call.a(call.argument) == call.original && call.attempts == 1, "native pass-through");
        mainQueue();
        check(starts == 0 && releases == 0, "no provider dispatch");
    }

    private void replace() throws Exception {
        Call old = new Call(new Request(2, 0));
        var oldResult = old.a(old.argument);
        mainQueue();
        var late = callback;
        var oldPlans = plans;
        oldResult.cancel(false);
        Call next = new Call(new Request(2, 2));
        var nextResult = next.a(next.argument);
        mainQueue();
        late.onRoutes(oldPlans);
        callback.onRoutes(plans);
        network.drain();
        mainQueue();
        check(oldResult.isCancelled() && nextResult.get(1, TimeUnit.SECONDS) instanceof Response,
                "new mode receives its own response");
        check(starts == 2 && releases == 2 && old.attempts == 0 && next.attempts == 0,
                "replaced query never restarted");
    }

    public static void main(String[] args) throws Exception {
        for (Provider source : List.of(Provider.AMAP, Provider.BAIDU)) {
            for (RoutePlan.Mode mode : List.of(RoutePlan.Mode.DRIVING, RoutePlan.Mode.WALKING)) {
                for (Outcome outcome : Outcome.values()) new RouteTransportFixture().rerouteTrial(source, mode, outcome);
            }
        }
        for (int mode : new int[]{0, 2, 3}) new RouteTransportFixture().success(mode);
        var previewOnly = new RouteTransportFixture();
        previewOnly.allowedModes = Set.of();
        previewOnly.success(0);
        for (var consent : List.of(Set.of(RoutePlan.Mode.WALKING), Set.of(RoutePlan.Mode.TRANSIT, RoutePlan.Mode.DRIVING))) {
            var mixed = new RouteTransportFixture();
            mixed.allowedModes = consent;
            mixed.mixed();
        }
        new RouteTransportFixture().revokeMixedMode();
        new RouteTransportFixture().missingWaypointName();
        new RouteTransportFixture().localizedCoordinateTitle();
        new RouteTransportFixture().aliasName(false);
        new RouteTransportFixture().aliasName(true);
        new RouteTransportFixture().emptyTransit(2); // Walking selected.
        new RouteTransportFixture().emptyTransit(1); // Transit selected.
        new RouteTransportFixture().missingTransit(new Request(RouteRequestFixture.mixedRequest(1)), false);
        new RouteTransportFixture().missingTransit(new Request(RouteRequestFixture.mixedRequest(1)), true);
        new RouteTransportFixture().missingTransit(new Request(2, 3), false);
        var mixedRequest = new Request(RouteRequestFixture.mixedRequest(0)); // Unavailable driving selected.
        var partial = Map.of(RoutePlan.Mode.WALKING, 20803, RoutePlan.Mode.DRIVING, 20803);
        for (boolean cancel : List.of(false, true)) {
            new RouteTransportFixture().previewIssues(mixedRequest, partial, "路线查询异常：步行[20803]、驾车[20803]", cancel);
        }
        new RouteTransportFixture().previewIssues(mixedRequest,
                Map.of(RoutePlan.Mode.WALKING, SearchClient.QUERY_FAILED, RoutePlan.Mode.TRANSIT, SearchClient.NO_ROUTES,
                        RoutePlan.Mode.DRIVING, 20803), "路线查询异常：步行[查询失败]、公交[无可用路线]、驾车[20803]", false);
        new RouteTransportFixture().previewIssues(new Request(2, 3), Map.of(RoutePlan.Mode.TRANSIT, SearchClient.NO_ROUTES),
                "路线查询异常：公交[无可用路线]", false);
        new RouteTransportFixture().unexpectedMode();
        new RouteTransportFixture().restore(false, false);
        new RouteTransportFixture().restore(true, false);
        new RouteTransportFixture().restore(false, true);
        new RouteTransportFixture().pauseBeforePreviewStarts();
        for (Proto request : List.of(new Request(2, 2), new Request(RouteRequestFixture.sampleMixedRequest()))) {
            new RouteTransportFixture().cancel(request, true);
            new RouteTransportFixture().cancel(request, false);
        }
        new RouteTransportFixture().replace();
        var bypass = new RouteTransportFixture();
        bypass.pass(new Request(12, 0)); // Navigation.
        bypass.pass(new Proto()); // Another RPC on the same transport.
        bypass.enabled = false;
        bypass.pass(new Request(2, 0)); // Route replacement disabled.
        System.out.println("OK route-transport");
    }
}

final class HostHooks {
    interface Callback { Object apply(Chain chain); }
    record Chain(Object receiver, Object argument, Supplier<Object> original) {
        Object getThisObject() { return receiver; }
        Object getArg(int index) { return argument instanceof Object[] all ? all[index] : argument; }
        Object proceed() { return original.get(); }
    }
    Callback callback, placeClick, placeCache, drivePreview, waypointWriter;
    final java.util.Map<String, Callback> rerouteHooks = new java.util.HashMap<>();
    void add(Method target, String id, Callback installed) {
        if (id.equals("route-waypoint-name")) { waypointWriter = installed; return; }
        if (id.startsWith("trial-reroute-")) {
            if (rerouteHooks.put(id, installed) != null) throw new AssertionError(id);
            return;
        }
        if (id.equals("provider-drive-step-preview")) {
            if (!target.getName().equals("g") || drivePreview != null) throw new AssertionError(target);
            drivePreview = installed;
            return;
        }
        if (id.equals("place-directions-click")) { placeClick = installed; return; }
        if (id.equals("place-directions-click-preview")) { placeCache = installed; return; }
        if (!id.equals("mainland-route-transport") || callback != null
                || target.getDeclaringClass() != RouteTransportFixture.Call.class) throw new AssertionError(id);
        callback = installed;
    }
}
