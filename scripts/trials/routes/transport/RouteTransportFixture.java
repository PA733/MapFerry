package com.ypemc.mapferry.hook;

import android.os.Handler;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;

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

import com.ypemc.mapferry.ipc.SearchClient;
import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Runs the installed hook against Maps' directed callbacks and cancellation groups on a deterministic executor. */
public final class RouteTransportFixture implements NativeRouteTransport.Delegate {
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
        Request(int context, int mode) { payload = RouteRequestFixture.sampleRequest(context, mode); }
        Request(byte[] payload) { this.payload = payload; }
    }
    public record Feature(String m) {}
    public static final class Point {
        public final double a, b;
        Point(Coordinates goal) { a = goal.latitude; b = goal.longitude; }
    }
    public record Waypoint(String C, String B, Feature k, Point m) {}
    public enum Detail { MIXED, SUMMARY }
    public static final class Selection {
        public final Detail level;
        public final List<?> j;
        Selection(Waypoint end) { this(end, Detail.MIXED); }
        Selection(Waypoint end, Detail level) { j = List.of(new Object(), end); this.level = level; }
    }
    public record Snapshot(Request request, Selection selection) {}
    public interface Receiver {}
    public record Subscriber(Object fetcher) implements Receiver {}
    public record Update() implements Receiver {}
    public interface Handle { boolean a(); }
    public static final class Task implements Handle {
        final Future<?> work;
        public Task(Future<?> work) { this.work = work; }
        @Override public boolean a() { return work.cancel(true); }
    }
    public static final class Group implements Handle {
        final List<Handle> jobs = new ArrayList<>();
        boolean canceled;
        public void c(Handle handle) {
            if (canceled) handle.a();
            else jobs.add(handle);
        }
        public boolean a() {
            boolean stopped = false;
            canceled = true;
            for (Handle job : jobs) stopped |= job.a();
            return stopped;
        }
    }
    public record Timing(Object clock) {}
    public static final class Metadata {
        public Object a, b = "GET", c, d, e = "unused";
    }
    public record Context(Metadata source) {
        public Context { check(source.c instanceof Request && source.d instanceof Timing
                && source.b == null && source.e == null, "request and empty RPC timing without account"); }
    }
    public enum Failure { g }
    public static final class Access {
        boolean online = true, connected = true;
        public boolean q() { return online; }
        public boolean r() { return connected; }
    }
    public static final class Availability { public final Object a = new Access(); }
    public static final class Policy { public int d = 2; }
    public static final class Options { public final Policy policy = new Policy(); }
    public static final class Dispatch {
        public Executor a;
        public final Object b = new Availability();
        private java.util.function.Function<Packet, Handle> send;
        public Handle aq(Packet packet) { return send.apply(packet); }
    }
    public static final class Fetcher {
        private final Subscriber D = new Subscriber(this);
        private final Dispatch network = new Dispatch();
        public Snapshot snapshot;
        public Snapshot b() { return snapshot; }
    }
    public static final class Packet {
        public final Request a;
        public final Options options = new Options();
        public final Wrapper c;
        public boolean d;
        Packet(Request message, Receiver callback) { a = message; c = new Wrapper(callback); }
    }
    public static final class Wrapper {
        final Receiver receiver;
        final CompletableFuture<Object> delivered = new CompletableFuture<>();
        Wrapper(Receiver receiver) { this.receiver = receiver; }
        public void qX(Context context, Object value) {
            check(delivered.complete(value), "duplicate response callback");
        }
        public void pw(Context context, Failure error) {
            check(delivered.completeExceptionally(new IllegalStateException()), "duplicate failure callback");
        }
    }
    public static final class Response extends Proto { public static final Response a = new Response(); }
    public static final class Network {
        final ArrayDeque<Runnable> queued = new ArrayDeque<>();
        public final Executor c = queued::add;
        void drain() { while (!queued.isEmpty()) queued.remove().run(); }
    }

    private final Map<Request, Fetcher> displayed = new java.util.IdentityHashMap<>();
    private Request rerouting;
    public final class Call {
        final Fetcher owner;
        final Packet packet;
        final CompletableFuture<Object> original = new CompletableFuture<>();
        final Handle nativeHandle = new Task(original);
        int attempts;
        Call(Request request) {
            Fetcher selected = displayed.remove(request);
            owner = selected == null ? new Fetcher() : selected;
            if (selected == null) owner.snapshot = new Snapshot(request, new Selection(new Waypoint(null, null, null, null)));
            packet = new Packet(request, request == rerouting ? new Update() : owner.D);
            owner.network.a = network.c;
            owner.network.send = envelope -> {
                check(envelope == packet, "resumed a different request");
                return (Handle) hooks.rerouteHooks.get("navigation-online-request").apply(new HostHooks.Chain(
                        owner.network, packet, () -> {
                    attempts++;
                    original.thenAccept(packet.c.delivered::complete);
                    return nativeHandle;
                }));
            };
        }

        CompletableFuture<Object> send() {
            Handle result;
            synchronized (owner) { result = owner.network.aq(packet); }
            if (result == nativeHandle) return original;
            check(result instanceof Group, "preserved original handle or returned cancellation group");
            var completion = packet.c.delivered;
            Group group = (Group) result;
            var attempt = (CompletableFuture<?>) ((Task) group.jobs.get(0)).work;
            attempt.whenComplete((v, e) -> {
                if (attempt.isCancelled()) completion.cancel(false);
            });
            completion.whenComplete((v, e) -> {
                if (completion.isCancelled()) group.a();
            });
            return completion;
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
                    case "xsh" -> Receiver.class;
                    case "azyb" -> Handle.class;
                    case "azyc" -> Group.class;
                    case "azqh" -> Task.class;
                    case "azyr" -> Failure.class;
                    case "azyn" -> Context.class;
                    case "cvtz" -> Metadata.class;
                    case "bhrb" -> Object.class;
                    case "azyy" -> Timing.class;
                    case "cqzl" -> Request.class;
                    case "cqzm" -> Response.class;
                    case "yjm" -> Waypoint.class;
                    case "bkal" -> Feature.class;
                    case "wdt" -> Fetcher.class;
                    case "wdw" -> Snapshot.class;
                    case "wds" -> Subscriber.class;
                    case "cjqq" -> Detail.class;
                    case "ykg" -> Selection.class;
                    case "caud" -> Dispatch.class;
                    case "bgxn" -> Availability.class;
                    case "azyg" -> Options.class;
                    case "bntg" -> Policy.class;
                    case "axkb" -> Access.class;
                    case "bkas" -> Point.class;
                    case "xsi" -> Packet.class;
                    case "xsj" -> Wrapper.class;
                    case "cnrh" -> Proto.class;
                    default -> super.loadClass(name);
                };
            }
        };
        HostSymbols host = new HostSymbols(symbols);
        transport = NativeRouteTransport.install(hooks, host, this, new RouteWaypointNames(host, () -> "地图上的点"));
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
    private Coordinates cachedFix;
    @Override public Coordinates cachedMainlandFix() { return cachedFix; }
    private boolean roadMap;
    private Coordinates liveFix, sentStart, sentEnd;
    @Override public boolean usesRoadCoordinates() { return roadMap; }
    @Override public Coordinates currentMainlandFix() {
        if (liveFix == null) throw new AssertionError("fixed-endpoint query requested GPS");
        return liveFix;
    }
    @Override public Runnable plan(List<RoutePlan.Mode> modes, Coordinates start, Coordinates end,
            SearchClient.RouteListener listener) {
        throw new AssertionError("Missing per-mode navigation consent");
    }

    @Override public Runnable plan(List<RoutePlan.Mode> modes, Coordinates start, Coordinates end,
            Set<RoutePlan.Mode> withNavigation, SearchClient.RouteListener listener) {
        sentStart = start;
        sentEnd = end;
        navigationRequested = Set.copyOf(withNavigation);
        starts++;
        callback = listener;
        plans = new ArrayList<>();
        for (var mode : modes) plans.add(plan(mode, start, end));
        return () -> releases++;
    }

    @Override public Runnable reroute(Provider expected, RoutePlan.Mode mode, Coordinates start, Coordinates end,
            SearchClient.RouteListener listener) {
        sentStart = start;
        sentEnd = end;
        if (liveFix == null) check(start == RouteRequestFixture.REROUTE_FIX && end == RouteRequestFixture.REROUTE_DESTINATION,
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
        public String tripId() { return id; }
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
        rerouting = owned;
        transport.enableRerouting(new NativeRouteTransport.Reroutes() {
            @Override public Consumer<Object> sending(Object network, Object callback, Object payload) {
                return callback instanceof Update && payload == owned ? handle -> check(handle != null, "published handle") : null;
            }
            @Override public Ticket take(Object payload) { return payload == owned ? ticket : null; }
        });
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
        var result = call.send();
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
            call.original.complete(fallback);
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

    private static Coordinates resolvedPoint(Response response, int index) {
        var directions = new NativeProto.Message(java.nio.ByteBuffer.wrap(response.payload)).message(1).message(1);
        var point = new NativeProto.Message(directions.all(1).get(index).bytes(2)).message(1).message(1).message(3);
        return Coordinates.wgs84(point.coordinate(3), point.coordinate(4));
    }

    private Response walk(Coordinates from, Coordinates to, boolean live) throws Exception {
        var result = new Call(new Request(RouteRequestFixture.sampleWalk(from, to, live))).send();
        mainQueue();
        callback.onRoutes(List.of(guidedPlan(Provider.AMAP, RoutePlan.Mode.WALKING, sentStart, sentEnd)));
        network.drain();
        mainQueue();
        network.drain();
        return (Response) result.get(1, TimeUnit.SECONDS);
    }

    private void projections() throws Exception {
        Coordinates a = RouteRequestFixture.REROUTE_FIX, b = RouteRequestFixture.REROUTE_DESTINATION;
        roadMap = true;
        allowedModes = Set.of(RoutePlan.Mode.WALKING);
        Response response = walk(a, b, false);
        for (int i = 0; i < 3; i++) {
            Coordinates start = resolvedPoint(response, 0), end = resolvedPoint(response, 1);
            check(start.latitude == a.toGcj02().latitude && end.longitude == b.toGcj02().longitude,
                    "road endpoints must match the provider pins");
            response = walk(end, start, false);
            check(sentStart.distanceMetersTo(b) < .001 && sentEnd.distanceMetersTo(a) < .001,
                    "swap must not accumulate offsets");
            Coordinates previous = a;
            a = b;
            b = previous;
        }
        roadMap = false;
        response = walk(resolvedPoint(response, 0), resolvedPoint(response, 1), false);
        check(resolvedPoint(response, 0).distanceMetersTo(a) < .001 && resolvedPoint(response, 1).distanceMetersTo(b) < .001,
                "satellite refresh returns both endpoints to WGS84");

        // Raw packet coordinates can be the already-shifted samples read by Maps.
        // Use the same untagged numbers as the fixture's real reroute packet.
        Coordinates fix = RouteRequestFixture.REROUTE_FIX, goal = RouteRequestFixture.REROUTE_DESTINATION;
        liveFix = Coordinates.gcj02(fix.latitude, fix.longitude);
        Coordinates geographic = Coordinates.gcj02(goal.latitude, goal.longitude).toWgs84();
        roadMap = true;
        response = walk(liveFix, geographic, true);
        check(sentStart.distanceMetersTo(liveFix.toWgs84()) < .001 && sentEnd.distanceMetersTo(geographic) < .001,
                "only the live endpoint needs inversion");
        check(resolvedPoint(response, 0).distanceMetersTo(fix) < .001 && resolvedPoint(response, 1).distanceMetersTo(goal) < .001,
                "live walk is aligned with the shifted blue dot and the destination pin");
        var ids = Pattern.compile("mapsbridge-walk-[a-f0-9-]+/AMAP/guidance/[a-f0-9-]+")
                .matcher(new String(response.payload, StandardCharsets.ISO_8859_1));
        check(ids.find() && transport.isIssuedNavigation(ids.group()), "projected guided trip issued");
        Ticket ticket = new Ticket(Provider.AMAP, RoutePlan.Mode.WALKING);
        ticket.id = ids.group();
        rerouting = new Request(RouteRequestFixture.sampleReroute(ticket.mode()));
        transport.enableRerouting(new NativeRouteTransport.Reroutes() {
            @Override public Consumer<Object> sending(Object network, Object callback, Object payload) {
                return payload == rerouting ? handle -> {} : null;
            }
            @Override public Ticket take(Object payload) { return payload == rerouting ? ticket : null; }
        });
        roadMap = enabled = false;
        transport.clearPreviews();
        var result = new Call(rerouting).send();
        mainQueue();
        check(rerouteMode == RoutePlan.Mode.WALKING && sentStart.distanceMetersTo(liveFix.toWgs84()) < .001
                && sentEnd.distanceMetersTo(geographic) < .001, "reroute restores both projected endpoints");
        callback.onRoutes(plans);
        network.drain();
        mainQueue();
        network.drain();
        response = (Response) result.get(1, TimeUnit.SECONDS);
        check(resolvedPoint(response, 1).distanceMetersTo(goal) < .001 && transport.isIssuedNavigation(ticket.id),
                "background replacement keeps the active coordinate system");
    }

    private void success(int mode) throws Exception {
        Call call = new Call(new Request(2, mode));
        var result = call.send();
        mainQueue();
        var requested = NativeRouteRequest.parse(RouteRequestFixture.sampleRequest(2, mode)).selectedMode();
        check(navigationRequested.equals(allowedModes.contains(requested) ? Set.of(requested) : Set.of()),
                "navigation consent is specific to the queried mode");
        callback.onRoutes(plans);
        network.drain();
        mainQueue();
        network.drain();
        Object value = result.get(1, TimeUnit.SECONDS);
        check(value instanceof Response && value != Response.a, "real route encoder completed the host future");
        check(starts == 1 && releases == 1 && call.attempts == 0, "single provider response");
        check(!result.cancel(false), "cancel after delivery");
        if (requested == RoutePlan.Mode.DRIVING) {
            String wire = new String(((Response) value).payload, StandardCharsets.ISO_8859_1);
            var ids = Pattern.compile("mapsbridge-drive-[a-f0-9-]+/AMAP/[a-f0-9-]+").matcher(wire);
            check(ids.find() && !transport.isIssuedNavigation(ids.group()), "step preview is not guidance");
            var trip = new NativeProto.Message(java.nio.ByteBuffer.wrap(((Response) value).payload))
                    .message(1).message(1).message(2);
            check(trip.integer(42, -1) == 4, "fixed-origin drive supports local step preview");
        }
    }

    private void mixed() throws Exception {
        Call call = new Call(new Request(RouteRequestFixture.sampleMixedRequest()));
        var result = call.send();
        mainQueue();
        var modes = List.of(RoutePlan.Mode.DRIVING, RoutePlan.Mode.TRANSIT, RoutePlan.Mode.WALKING);
        check(navigationRequested.equals(allowedModes), "mixed queries preserve per-mode navigation consent");
        check(plans.stream().map(p -> p.mode).toList().equals(modes), "requested modes in order");
        var query = NativeRouteRequest.parse(call.packet.a.payload);
        plans.replaceAll(p -> {
            if (p.mode != RoutePlan.Mode.TRANSIT) return guidedPlan(p.provider, p.mode, query.origin, query.destination);
            var ride = new RoutePlan.Step(p.mode, "TRANSIT 公交", List.of(query.origin.toGcj02(), query.destination.toGcj02()),
                    "1路", "甲站", "乙站", 2000, 300, RoutePlan.Vehicle.BUS, -1, "乙站", 1);
            return new RoutePlan(p.provider, p.mode, 2000, 300, List.of(ride), false, System.currentTimeMillis() / 1000 + 300);
        });
        callback.onRoutes(plans);
        network.drain();
        mainQueue();
        network.drain();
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

    private void mixedTransit(boolean consent) throws Exception {
        allowedModes = consent ? Set.of(RoutePlan.Mode.TRANSIT) : Set.of();
        int[] activations = new int[1];
        transport.onFirstPlan(() -> activations[0]++);
        for (int count = 1; count <= 3; count++) {
            Request request = new Request(2, 3);
            var query = NativeRouteRequest.parse(request.payload);
            Call call = new Call(request);
            var result = call.send();
            mainQueue();
            var ride = new RoutePlan.Step(RoutePlan.Mode.TRANSIT, "公交", List.of(query.origin.toGcj02(), query.destination.toGcj02()),
                    "1路", "甲站", "乙站", 2000, 300, RoutePlan.Vehicle.BUS, -1, "乙站", count);
            List<RoutePlan> alternatives = new ArrayList<>();
            for (int index = 0; index < count; index++) {
                alternatives.add(new RoutePlan(Provider.AMAP, RoutePlan.Mode.TRANSIT, 2000, 300,
                        List.of(ride), false, index == 0 ? System.currentTimeMillis() / 1000 + 300 : 0));
            }
            callback.onRoutes(alternatives);
            network.drain();
            mainQueue();
            network.drain();
            String body = new String(((Response) result.get(1, TimeUnit.SECONDS)).payload, StandardCharsets.ISO_8859_1);
            check(body.split("/guidance/", -1).length == (consent ? 2 : 1), "only the eligible ride gets a guidance ID");
            check(activations[0] == 1, "single initialization across mixed transit groups");
            check(hooks.rerouteHooks.size() == 1, "stop count must use the existing network response");
        }
    }

    private void revokeMixedMode() throws Exception {
        allowedModes = Set.of(RoutePlan.Mode.DRIVING, RoutePlan.Mode.WALKING);
        Call call = new Call(new Request(RouteRequestFixture.sampleMixedRequest()));
        var result = call.send();
        mainQueue();
        callback.onRoutes(plans);
        allowedModes = Set.of(RoutePlan.Mode.DRIVING); // Walking revoked while the mixed response is queued.
        network.drain();
        mainQueue();
        network.drain();
        assertRestored(call, result);
    }

    private void offline() {
        for (int mode : new int[]{0, 1, 2, 3}) {
            Call blocked = new Call(new Request(2, 0));
            var access = (Access) ((Availability) blocked.owner.network.b).a;
            access.online = mode != 2;
            access.connected = mode != 1;
            blocked.packet.d = mode == 1;
            blocked.packet.options.policy.d = mode;
            check(blocked.send() == blocked.original, "honor both availability policies and unknown modes");
        }
        Call pending = new Call(new Request(2, 0));
        pending.send();
        ((Access) ((Availability) pending.owner.network.b).a).online = false;
        mainQueue();
        network.drain();
        check(starts == 0 && pending.attempts == 1, "availability lost before provider handoff");
    }

    private void placePreview() {
        var req = new Request(RouteRequestFixture.samplePlacePrefetch());
        var end = new Waypoint("天安门", null, null, new Point(Coordinates.wgs84(39.907316, 116.391247)));
        var other = new Waypoint("北京站", null, null, new Point(Coordinates.wgs84(39.901434, 116.421122)));
        check(publish(req, end).snapshot.selection.level == Detail.MIXED, "unconfirmed origin");
        cachedFix = Coordinates.wgs84(39.901434, 116.421122);
        check(publish(req, other).snapshot.selection.level == Detail.MIXED, "different destination");
        check(publish(new Request(2, 0), end).snapshot.selection.level == Detail.MIXED, "formal preview");
        enabled = false;
        check(publish(req, end).snapshot.selection.level == Detail.MIXED, "source disabled");
        enabled = true;
        Fetcher f = new Fetcher();
        var old = new Selection(end);
        f.snapshot = new Snapshot(req, old);
        dispatch(f.network, f.D, req);
        synchronized (f) {
            dispatch(new Dispatch(), f.D, req);
            dispatch(f.network, new Subscriber(f), req);
            dispatch(f.network, f.D, new Request(req.payload));
            check(old.level == Detail.MIXED, "unrelated and offline dispatch");
            var hook = hooks.rerouteHooks.get("navigation-online-request");
            hook.apply(new HostHooks.Chain(f.network, new Packet(req, f.D), () -> null));
            check(old.level == Detail.MIXED, "unpublished request");
            hook.apply(new HostHooks.Chain(f.network, new Packet(req, f.D), () -> {
                enabled = false;
                return new Object();
            }));
            check(old.level == Detail.MIXED, "authorization revoked during prefetch");
            enabled = true;
            hook.apply(new HostHooks.Chain(f.network, new Packet(req, f.D), () -> {
                transport.clearPreviews();
                return new Object();
            }));
            check(old.level == Detail.MIXED, "foreground page changed during prefetch");
            hook.apply(new HostHooks.Chain(f.network, new Packet(req, f.D), () -> {
                cachedFix = null;
                return new Object();
            }));
            check(old.level == Detail.MIXED, "lost fix during prefetch");
            cachedFix = Coordinates.wgs84(39.901434, 116.421122);
            hook.apply(new HostHooks.Chain(f.network, new Packet(req, f.D), () -> {
                f.snapshot = new Snapshot(req, new Selection(end));
                return new Object();
            }));
            check(old.level == Detail.MIXED && f.snapshot.selection.level == Detail.MIXED, "replaced selection");
            Selection current = f.snapshot.selection;
            dispatch(f.network, f.D, req);
            check(f.snapshot.selection == current && current.level == Detail.SUMMARY, "summary on exact dispatch");
            dispatch(f.network, f.D, req);
            check(current.level == Detail.SUMMARY, "already summary");
        }
        pass(req);
        System.out.println("OK place-preview");
    }

    private Fetcher publish(Request request, Waypoint selected) {
        Fetcher fetcher = new Fetcher();
        fetcher.snapshot = new Snapshot(request, new Selection(selected));
        if (NativeRouteRequest.placePrefetch(request.payload) != null) {
            synchronized (fetcher) { dispatch(fetcher.network, fetcher.D, request); }
        } else {
            displayed.put(request, fetcher);
        }
        return fetcher;
    }

    private void dispatch(Dispatch service, Subscriber subscriber, Request request) {
        Object handle = new Object();
        Object returned = hooks.rerouteHooks.get("navigation-online-request").apply(
                new HostHooks.Chain(service, new Packet(request, subscriber), () -> handle));
        check(returned == handle, "untouched dispatch handle");
    }

    private String response(Request request) throws Exception {
        Call call = new Call(request);
        var result = call.send();
        mainQueue();
        callback.onRoutes(plans);
        network.drain();
        mainQueue();
        network.drain();
        return new String(((Proto) result.get()).payload, StandardCharsets.UTF_8);
    }

    private void missingWaypointName() throws Exception {
        // Identical serialized coordinates in separate requests cannot share a destination.
        Request first = new Request(2, 0), second = new Request(2, 0);
        Point goal = new Point(NativeRouteRequest.parse(first.payload).destination);
        Waypoint a = new Waypoint("Gate A", null, null, goal);
        Waypoint b = new Waypoint(null, "Gate B", null, goal);
        Fetcher one = publish(first, a), two = publish(second, b);
        synchronized (two) { dispatch(two.network, two.D, first); } // stale callback, different packet
        for (Request request : List.of(first, second, new Request(2, 0))) {
            String reply = response(request);
            check(reply.contains("Gate A") == (request == first), "first exact selected title");
            check(reply.contains("Gate B") == (request == second), "host label belongs to its own request");
            check(aliasReply == null, "coordinate selections never resolve aliases");
        }
        Request unowned = new Request(2, 0);
        one.snapshot = new Snapshot(unowned, new Selection(a));
        dispatch(one.network, one.D, unowned); // not sent by the fetcher
        synchronized (one) {
            dispatch(one.network, new Subscriber(one), unowned); // offline or unrelated callback
            dispatch(two.network, one.D, unowned); // unrelated network instance
        }
        check(!response(unowned).contains("Gate A"), "foreign callback claimed a label");
        Request changed = new Request(2, 0);
        publish(changed, new Waypoint("Other destination", null, null, new Point(Coordinates.wgs84(31, 121))));
        check(!response(changed).contains("Other destination"), "changed endpoint claimed a label");
        Request revoked = new Request(2, 0);
        publish(revoked, b);
        transport.clear();
        displayed.remove(revoked); // A fresh fetcher owns the next dispatch.
        check(!response(revoked).contains("Gate B"), "cleared request retained a label");
    }

    private void localizedCoordinateTitle() throws Exception {
        String placeholder = "地图上的点";
        for (int i = 0; i < 4; i++) {
            Request request = i == 1 || i == 3 ? new Request(RouteRequestFixture.sampleAliasDestination("0x1:0x72"))
                    : new Request(2, 0);
            Point goal = new Point(NativeRouteRequest.parse(request.payload).destination);
            Feature id = i == 1 ? new Feature("0x1:0x72") : i == 3 ? new Feature("0x1:0x73") : null;
            publish(request, new Waypoint(placeholder, i == 2 ? "East lobby" : null, id, goal));
            String response = response(request);
            check(response.contains(placeholder) == (i == 1), "only a matching feature can retain the localized placeholder");
            check(response.contains("East lobby") == (i == 2), "explicit label survives a generated title");
        }
    }

    private void aliasName(boolean revoke) throws Exception {
        Request request = new Request(RouteRequestFixture.sampleAliasDestination("0xfff1000000000001:0xffffffffffffffff"));
        Call call = new Call(request);
        var result = call.send();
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
        network.drain();
        String response = new String(((Proto) result.get()).payload, StandardCharsets.ISO_8859_1);
        check(response.contains("Gate from stored alias") && aliasCancels == 1, "alias title sent to native model");
    }

    private void emptyTransit(int activeTab) throws Exception {
        Call call = new Call(new Request(RouteRequestFixture.mixedRequest(activeTab)));
        var result = call.send();
        mainQueue();
        callback.onRoutes(plans.stream().filter(plan -> plan.mode != RoutePlan.Mode.TRANSIT).toList());
        network.drain();
        mainQueue();
        network.drain();
        var response = (Response) result.get(1, TimeUnit.SECONDS);
        String encoded = new String(response.payload, StandardCharsets.ISO_8859_1);
        check(encoded.contains("WALKING") && encoded.contains("DRIVING") && !encoded.contains("TRANSIT"),
                "available routes survive a successfully empty transit tab");
        check(starts == 1 && releases == 1 && call.attempts == 0, "one provider batch serves all three tabs");
    }

    private void missingTransit(Request request, boolean failed) throws Exception {
        Call call = new Call(request);
        var result = call.send();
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
        var result = call.send();
        mainQueue();
        var available = plans.stream().filter(plan -> !issues.containsKey(plan.mode)).toList();
        callback.onRoutes(available, issues);
        network.drain();
        check(notices.isEmpty(), "no warning before host delivery");
        if (cancel) result.cancel(false);
        mainQueue();
        callback.onRoutes(available, issues);
        mainQueue();
        network.drain();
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
        var result = call.send();
        mainQueue();
        var endpoints = NativeRouteRequest.parse(request.payload);
        plans.add(plan(RoutePlan.Mode.WALKING, endpoints.origin, endpoints.destination));
        callback.onRoutes(plans); // Driving-only request with an extraneous walking plan.
        network.drain();
        mainQueue();
        network.drain();
        assertRestored(call, result);
    }

    private void assertRestored(Call call, CompletableFuture<?> result) throws Exception {
        check(starts == 1 && releases == 1 && call.attempts == 1, "unsupported response resumes once");
        Object google = new Object();
        call.original.complete(google);
        check(result.get(1, TimeUnit.SECONDS) == google, "returned the original host result");
    }

    private void restore(boolean pause, boolean cancelRelay) throws Exception {
        Call call = new Call(new Request(2, 0));
        var result = call.send();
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
            call.original.complete(nativeValue);
            check(result.get(1, TimeUnit.SECONDS) == nativeValue, "original response was relayed");
        }
    }

    private void cancel(Request request, boolean beforeStart) {
        Call call = new Call(request);
        var result = call.send();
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
        var result = preview.send();
        enabled = false;
        transport.clearPreviews();
        enabled = true;
        mainQueue();
        network.drain();
        check(starts == 0 && releases == 0 && preview.attempts == 1,
                "a queued preview is invalidated even if the activity already resumed");
        Response fallback = new Response();
        preview.original.complete(fallback);
        check(result.get(1, TimeUnit.SECONDS) == fallback, "original queued preview response is relayed");
    }

    private void pass(Request payload) {
        Call call = new Call(payload);
        check(call.send() == call.original && call.attempts == 1, "native pass-through");
        mainQueue();
        check(starts == 0 && releases == 0, "no provider dispatch");
    }

    private void replace() throws Exception {
        Call old = new Call(new Request(2, 0));
        var oldResult = old.send();
        mainQueue();
        var late = callback;
        var oldPlans = plans;
        oldResult.cancel(false);
        Call next = new Call(new Request(2, 2));
        var nextResult = next.send();
        mainQueue();
        late.onRoutes(oldPlans);
        callback.onRoutes(plans);
        network.drain();
        mainQueue();
        network.drain();
        check(oldResult.isCancelled() && nextResult.get(1, TimeUnit.SECONDS) instanceof Response,
                "new mode receives its own response");
        check(starts == 2 && releases == 2 && old.attempts == 0 && next.attempts == 0,
                "replaced query never restarted");
    }

    public static void main(String[] args) throws Exception {
        new RouteTransportFixture().offline();
        new RouteTransportFixture().projections();
        new RouteTransportFixture().placePreview();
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
        new RouteTransportFixture().mixedTransit(true);
        new RouteTransportFixture().mixedTransit(false);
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
        for (Request request : List.of(new Request(2, 2), new Request(RouteRequestFixture.sampleMixedRequest()))) {
            new RouteTransportFixture().cancel(request, true);
            new RouteTransportFixture().cancel(request, false);
        }
        new RouteTransportFixture().replace();
        var bypass = new RouteTransportFixture();
        bypass.pass(new Request(12, 0)); // Navigation.
        bypass.dispatch(new Dispatch(), new Subscriber(null), new Request(2, 0)); // Unrelated callback.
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
    final java.util.Map<String, Callback> rerouteHooks = new java.util.HashMap<>();
    void add(Method target, String id, Callback installed) {
        if (id.startsWith("trial-reroute-") || id.startsWith("navigation-")) {
            if (rerouteHooks.put(id, installed) != null) throw new AssertionError(id);
            return;
        }
        throw new AssertionError("Unexpected route hook " + id);
    }
}
