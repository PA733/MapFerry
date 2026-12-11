package cn.mapsbridge.hook;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.EnumMap;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import cn.mapsbridge.ipc.PlaceAliasStore;
import cn.mapsbridge.ipc.SearchClient;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;

/** Replaces the online GetDirections attempt's response future, before its RPC is sent. */
final class NativeRouteTransport {
    interface Delegate {
        boolean enabled();
        default void showRouteIssues(String message) {}
        default Set<RoutePlan.Mode> navigationModes() { return Collections.emptySet(); }
        default boolean navigationSessionAllowed() { return !navigationModes().isEmpty(); }
        default Runnable localAliasName(long high, long low, Consumer<String> reply) {
            reply.accept(null);
            return () -> {};
        }
        Coordinates currentMainlandFix();
        Runnable plan(List<RoutePlan.Mode> modes, Coordinates origin, Coordinates destination,
                      SearchClient.RouteListener listener);
        default Runnable plan(List<RoutePlan.Mode> modes, Coordinates origin, Coordinates destination,
                              Set<RoutePlan.Mode> navigationModes, SearchClient.RouteListener listener) {
            return plan(modes, origin, destination, listener);
        }
        default Runnable reroute(Provider provider, RoutePlan.Mode mode, Coordinates origin, Coordinates destination,
                                 SearchClient.RouteListener listener) {
            listener.onUnavailable();
            return () -> {};
        }
    }

    interface Reroutes {
        RerouteTicket take(Object payload);
        default void clear() {}
    }

    interface RerouteTicket {
        Provider provider();
        RoutePlan.Mode mode();
        Coordinates origin();
        Coordinates destination();
        default Object activeDestinationWaypoint() { return null; }
        boolean isCurrent();
        default boolean hostFinished() { return false; }
        void issued(String tripId, RoutePlan plan);
    }

    private static final String TAG = "MapsBridgeRoute";
    private final Delegate delegate;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Attempt> pending = new HashSet<>(); // Main looper only.
    private final ThreadLocal<Object> resuming = new ThreadLocal<>();
    private volatile int generation;
    private volatile int previewGeneration;
    private final List<Reroutes> reroutes = new CopyOnWriteArrayList<>();
    private volatile RouteWaypointNames waypointNames;
    // A settings change invalidates old trips. Keep only opaque, delivered navigation IDs.
    private final LinkedHashSet<String> issuedNavigation = new LinkedHashSet<>();
    private Runnable clearArrival;

    private final Class<?> requestType;
    private final Field message, network, executor;
    private final Method start, serialize, parse, listen, deliver, fail, relay;
    private final Constructor<?> future;
    private final Object defaultResponse;

    private NativeRouteTransport(HostSymbols symbols, Delegate delegate) throws ReflectiveOperationException {
        this.delegate = delegate;
        Class<?> attempt = symbols.type("azql");
        Class<?> networkType = symbols.type("azqr");
        Class<?> proto = symbols.type("cnrh");
        Class<?> listenable = symbols.type("com.google.common.util.concurrent.ListenableFuture");
        Class<?> settable = symbols.type("com.google.common.util.concurrent.SettableFuture");
        requestType = symbols.type("cqzl");
        message = symbols.declaredField(attempt, "d");
        network = symbols.declaredField(attempt, "a");
        executor = symbols.declaredField(networkType, "c");
        start = symbols.declaredMethod(attempt, "a", Object.class);
        serialize = symbols.method(proto, "toByteArray");
        parse = symbols.method(proto, "parseFrom", proto, byte[].class);
        defaultResponse = symbols.field(symbols.type("cqzm"), "a").get(null);
        future = settable.getConstructor();
        listen = listenable.getMethod("addListener", Runnable.class, Executor.class);
        deliver = settable.getMethod("m", Object.class);
        fail = settable.getMethod("n", Throwable.class);
        relay = settable.getMethod("o", listenable);
        if (start.getReturnType() != listenable || !listenable.isAssignableFrom(settable)
                || !Future.class.isAssignableFrom(listenable) || network.getType() != networkType
                || !Executor.class.isAssignableFrom(executor.getType()) || !message.getType().isAssignableFrom(requestType)
                || !proto.isAssignableFrom(requestType) || deliver.getReturnType() != boolean.class
                || fail.getReturnType() != boolean.class || relay.getReturnType() != boolean.class) {
            throw new NoSuchMethodException("Unsupported route transport");
        }
        for (Field field : new Field[]{message, network, executor}) field.setAccessible(true);
        for (Method method : new Method[]{start, deliver, fail, relay}) method.setAccessible(true);
    }

    static NativeRouteTransport install(HostHooks hooks, HostSymbols symbols, Delegate delegate)
            throws ReflectiveOperationException {
        NativeRouteTransport result = new NativeRouteTransport(symbols, delegate);
        hooks.add(result.start, "mainland-route-transport", chain -> {
            Future<?> deferred = result.intercept(chain.getThisObject(), chain.getArg(0));
            return deferred == null ? chain.proceed() : deferred;
        });
        return result;
    }

    private Future<?> intercept(Object owner, Object argument) {
        int epoch = generation;
        int previewEpoch = previewGeneration;
        if (owner == resuming.get()) return null;
        boolean enabled = delegate.enabled();
        if (!enabled && reroutes.isEmpty()) return null;
        try {
            Object payload = message.get(owner);
            if (!requestType.isInstance(payload)) return null;
            RerouteTicket ticket = takeReroute(payload);
            if (ticket == null ? !enabled : !delegate.navigationModes().contains(ticket.mode())) {
                if (ticket != null) trace("route-reroute-reject-authorization");
                return null;
            }
            if (ticket != null) trace("route-reroute-ticket-matched");
            byte[] bytes = (byte[]) serialize.invoke(payload);
            NativeRouteRequest request = ticket == null ? NativeRouteRequest.parse(bytes)
                    : NativeRouteRequest.parseReroute(bytes, ticket.origin(), ticket.destination(), ticket.mode(),
                            reason -> trace("route-reroute-reject-" + reason));
            if (request == null) {
                if (ticket != null && Log.isLoggable(TAG, Log.DEBUG)) {
                    trace("route-reroute-shape " + NativeRouteRequest.rerouteShape(bytes));
                }
                trace("unsupported-request");
                return null;
            }
            RouteWaypointNames names = waypointNames;
            if (names != null) {
                try {
                    String existing = NativeRouteRequest.waypointTitle(request.destinationWaypoint);
                    if (names.syntheticTitle(existing, request.destinationWaypoint)) {
                        request = request.withoutDestinationTitle();
                        existing = null;
                    }
                    if (existing == null) {
                        String feature = NativeRouteRequest.waypointFeature(request.destinationWaypoint);
                        String name = ticket == null ? null : names.activeTitle(ticket.activeDestinationWaypoint(), feature);
                        if (name == null) name = names.selectedTitle(payload);
                        if (name != null) request = request.withDestinationName(name);
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                    // The original request still carries any name Maps serialized.
                }
            }
            Executor worker = (Executor) executor.get(network.get(owner));
            Future<?> result = (Future<?>) future.newInstance();
            Attempt job = new Attempt(owner, argument, worker, result, epoch, previewEpoch, request, ticket);
            // The host cancels its own future chain when a mode or route changes.
            listen.invoke(result, (Runnable) () -> {
                if (result.isCancelled()) {
                    if (ticket != null) trace("route-reroute-cancel");
                    main.post(job::cancelProvider);
                }
            }, (Executor) Runnable::run);
            return main.post(job::begin) ? result : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            trace("transport-pass");
            return null;
        }
    }

    void enableRerouting(Reroutes owner) {
        reroutes.add(owner);
    }

    private RerouteTicket takeReroute(Object payload) {
        for (Reroutes source : reroutes) {
            RerouteTicket ticket = source.take(payload);
            if (ticket != null) return ticket;
        }
        return null;
    }

    void useWaypointNames(RouteWaypointNames names) {
        waypointNames = names;
    }

    synchronized boolean isIssuedNavigation(String tripId) {
        return issuedNavigation.contains(tripId)
                && delegate.navigationModes().contains(NativeRouteResponse.navigationTripMode(tripId));
    }

    String activeDestinationTitle(Object waypoint) {
        RouteWaypointNames names = waypointNames;
        if (names == null) return null;
        try {
            return names.activeTitle(waypoint, null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    void clearArrivalWith(Runnable clear) {
        clearArrival = clear;
    }

    private synchronized void rememberIssued(List<String> ids) {
        issuedNavigation.addAll(ids);
        while (issuedNavigation.size() > 128) issuedNavigation.remove(issuedNavigation.iterator().next());
    }

    void clear() {
        synchronized (this) {
            generation++;
            issuedNavigation.clear();
        }
        if (clearArrival != null) clearArrival.run();
        for (Reroutes source : reroutes) source.clear();
        RouteWaypointNames names = waypointNames;
        if (names != null) names.clear();
        for (Attempt job : pending.toArray(new Attempt[0])) job.restore();
    }

    void clearPreviews() {
        previewGeneration++;
        for (Attempt job : pending.toArray(new Attempt[0])) {
            if (job.ticket == null) job.restore();
        }
    }

    private final class Attempt implements SearchClient.RouteListener {
        final Object owner, argument;
        final Executor worker;
        final Future<?> result;
        final int epoch;
        final int previewEpoch;
        final RerouteTicket ticket;
        NativeRouteRequest request;
        Runnable cancel;
        Runnable cancelLookup;
        String issuedId;
        final List<String> guidedIds = new ArrayList<>();
        Set<RoutePlan.Mode> navigationModes = Collections.emptySet();
        RoutePlan replacement;
        boolean closed;

        Attempt(Object owner, Object argument, Executor worker, Future<?> result, int epoch,
                int previewEpoch, NativeRouteRequest request, RerouteTicket ticket) {
            this.owner = owner;
            this.argument = argument;
            this.worker = worker;
            this.result = result;
            this.epoch = epoch;
            this.previewEpoch = previewEpoch;
            this.request = request;
            this.ticket = ticket;
        }

        boolean current() {
            if (closed || result.isDone() || epoch != generation) return false;
            if (ticket != null) return delegate.navigationModes().contains(ticket.mode()) && ticket.isCurrent();
            return previewEpoch == previewGeneration && delegate.enabled()
                    && delegate.navigationModes().containsAll(navigationModes);
        }

        void begin() {
            if (!current()) { restore(); return; }
            try {
                if (ticket == null) trace("route-preview selected=" + request.selectedMode() + " modes=" + request.modes
                        + " currentLocation=" + request.needsCurrentLocation());
                else trace("route-reroute-request");
                if (request.needsCurrentLocation()) {
                    Coordinates fix = delegate.currentMainlandFix();
                    request = request.withCurrentLocation(fix);
                    if (request == null) {
                        trace(fix == null ? "current-location-unavailable" : "current-location-mismatch");
                        restore();
                        return;
                    }
                }
                EnumSet<RoutePlan.Mode> allowed = EnumSet.copyOf(request.modes);
                allowed.retainAll(delegate.navigationModes());
                navigationModes = allowed;
                if (!current()) { restore(); return; }
                pending.add(this);
                String feature = NativeRouteRequest.waypointFeature(request.destinationWaypoint);
                if (feature != null && NativeRouteRequest.waypointTitle(request.destinationWaypoint) == null) {
                    int separator = feature.indexOf(':');
                    long high = Long.parseUnsignedLong(feature.substring(2, separator), 16);
                    long low = Long.parseUnsignedLong(feature.substring(separator + 3), 16);
                    if (PlaceAliasStore.hasAliasPrefix(high) && low != 0) {
                        Runnable release = delegate.localAliasName(high, low, name -> {
                            if (!current()) { restore(); return; }
                            requestPlans(name);
                        });
                        if (closed) { if (release != null) release.run(); }
                        else cancelLookup = release;
                        return;
                    }
                }
                requestPlans(null);
            } catch (RuntimeException | LinkageError unavailable) {
                restore();
            }
        }

        private void requestPlans(String aliasName) {
            try {
                if (NativeRouteRequest.waypointTitle(request.destinationWaypoint) == null) {
                    String name = aliasName == null ? NativeRouteRequest.waypointName(request.destinationWaypoint) : aliasName;
                    RouteWaypointNames names = waypointNames;
                    if (name != null && (names == null || !names.syntheticTitle(name, request.destinationWaypoint))) {
                        request = request.withDestinationName(name);
                    }
                }
                trace("provider-request-" + request.modes);
                Runnable release = ticket == null ? delegate.plan(request.modes, request.origin, request.destination,
                        navigationModes, this)
                        : delegate.reroute(ticket.provider(), ticket.mode(), request.origin, request.destination, this);
                if (closed) {
                    if (release != null) release.run();
                } else {
                    cancel = release;
                }
            } catch (RuntimeException | LinkageError unavailable) {
                restore();
            }
        }

        @Override public void onRoutes(List<RoutePlan> plans) {
            onRoutes(plans, Collections.emptyMap());
        }

        @Override public void onRoutes(List<RoutePlan> plans, Map<RoutePlan.Mode, Integer> issues) {
            if (!current() || plans == null) { restore(); return; }
            EnumSet<RoutePlan.Mode> available = EnumSet.noneOf(RoutePlan.Mode.class);
            for (RoutePlan plan : plans) {
                if (ticket != null && (plan.provider != ticket.provider() || plan.mode != ticket.mode())) {
                    trace("route-reroute-source-mismatch");
                    restore();
                    return;
                }
                available.add(plan.mode);
            }
            if (Log.isLoggable(TAG, Log.DEBUG)) {
                EnumMap<RoutePlan.Mode, Integer> counts = new EnumMap<>(RoutePlan.Mode.class);
                for (RoutePlan.Mode mode : request.modes) counts.put(mode, 0);
                for (RoutePlan plan : plans) counts.put(plan.mode, counts.getOrDefault(plan.mode, 0) + 1);
                trace("route-results selected=" + request.selectedMode() + " counts=" + counts);
            }
            // Preserve the empty transit tab supported by older services without per-mode outcomes.
            boolean emptyTransitTab = !request.tabModes.isEmpty() && request.selectedMode() == RoutePlan.Mode.TRANSIT
                    && !available.isEmpty();
            boolean emptySelected = ticket == null && (issues.containsKey(request.selectedMode()) || emptyTransitTab);
            if ((!emptySelected && !available.contains(request.selectedMode())) || !request.modes.containsAll(available)) {
                trace("route-results-unusable selected=" + request.selectedMode() + " available=" + available);
                restore();
                return;
            }
            try {
                String notice = issues.isEmpty() || ticket != null ? null : issueMessage(issues);
                worker.execute(() -> {
                    if (result.isDone()) return;
                    try {
                        byte[] bytes;
                        if (plans.isEmpty()) {
                            bytes = NativeRouteResponse.noRoutes(request);
                        } else if (ticket == null) {
                            bytes = NativeRouteResponse.build(plans, request.originWaypoint, request.origin,
                                    request.destinationWaypoint, request.destination, request.tabModes, request.selectedTab,
                                    navigationModes, guidedIds::add);
                        } else {
                            bytes = NativeRouteResponse.buildReroute(plans, request, (id, plan) -> {
                                issuedId = id;
                                guidedIds.add(id);
                                replacement = plan;
                            });
                        }
                        Object response = parse.invoke(null, defaultResponse, bytes);
                        main.post(() -> complete(response, notice));
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                        trace("projection-unavailable");
                        main.post(this::restore);
                    }
                });
            } catch (RuntimeException rejected) {
                restore();
            }
        }

        @Override public void onUnavailable() {
            trace("provider-unavailable");
            restore();
        }

        void complete(Object response, String notice) {
            if (!current()) { restore(); return; }
            try {
                if (ticket != null) ticket.issued(issuedId, replacement);
                if (Boolean.TRUE.equals(deliver.invoke(result, response))) {
                    if (epoch == generation && !guidedIds.isEmpty() && delegate.navigationSessionAllowed()) {
                        rememberIssued(guidedIds);
                    }
                    trace(ticket == null ? "provider-response-" + request.modes : "route-reroute-response");
                    if (notice != null && epoch == generation && previewEpoch == previewGeneration && delegate.enabled()) {
                        delegate.showRouteIssues(notice);
                    }
                }
                cancelProvider();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                restore();
            }
        }

        void cancelProvider() {
            if (closed) return;
            closed = true;
            pending.remove(this);
            if (cancelLookup != null) {
                cancelLookup.run();
                cancelLookup = null;
            }
            if (cancel != null) {
                Runnable release = cancel;
                cancel = null;
                release.run();
            }
        }

        void restore() {
            if (closed) return;
            cancelProvider();
            if (result.isDone()) return;
            try {
                worker.execute(() -> {
                    if (result.isDone()) return;
                    if (ticket != null) {
                        // An independent offline result may already have won the host job.
                        // Revoking provider navigation still allows the host to finish its own request.
                        if (ticket.hostFinished()) {
                            trace("route-reroute-job-finished");
                            result.cancel(false);
                            return;
                        }
                        trace("route-reroute-restore");
                    }
                    resuming.set(owner);
                    try {
                        // The same request, options and prepared headers stay within this host call.
                        // setFuture forwards concurrent cancellation to the resumed attempt.
                        Object original = start.invoke(owner, argument);
                        relay.invoke(result, original);
                    } catch (InvocationTargetException originalFailure) {
                        failFuture(originalFailure.getCause());
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                        failFuture(incompatible);
                    } finally {
                        resuming.remove();
                    }
                });
            } catch (RuntimeException rejected) {
                failFuture(rejected);
            }
        }

        void failFuture(Throwable cause) {
            try {
                fail.invoke(result, cause);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                result.cancel(false);
            }
        }
    }

    private static String issueMessage(Map<RoutePlan.Mode, Integer> issues) {
        StringJoiner list = new StringJoiner("、", "路线查询异常：", "");
        for (RoutePlan.Mode mode : new RoutePlan.Mode[]{RoutePlan.Mode.WALKING, RoutePlan.Mode.TRANSIT, RoutePlan.Mode.DRIVING}) {
            Integer code = issues.get(mode);
            if (code == null) continue;
            String name = switch (mode) {
                case WALKING -> "步行";
                case TRANSIT -> "公交";
                case DRIVING -> "驾车";
            };
            String reason = switch (code) {
                case SearchClient.NO_ROUTES -> "无可用路线";
                case SearchClient.QUERY_FAILED -> "查询失败";
                default -> Integer.toString(code);
            };
            list.add(name + "[" + reason + "]");
        }
        return list.toString();
    }

    private static void trace(String event) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, event);
    }
}
