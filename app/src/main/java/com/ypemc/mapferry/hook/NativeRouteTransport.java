package com.ypemc.mapferry.hook;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import com.ypemc.mapferry.ipc.PlaceAliasStore;
import com.ypemc.mapferry.ipc.SearchClient;
import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Coordinates.Crs;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Produces typed responses at the host's online GetDirections boundary. */
final class NativeRouteTransport {
    interface Delegate {
        boolean enabled();
        default boolean usesRoadCoordinates() { return false; }
        default void showRouteIssues(String message) {}
        default Set<RoutePlan.Mode> navigationModes() { return Collections.emptySet(); }
        default boolean navigationSessionAllowed() { return !navigationModes().isEmpty(); }
        default Runnable localAliasName(long high, long low, Consumer<String> reply) {
            reply.accept(null);
            return () -> {};
        }
        Coordinates currentMainlandFix();
        default Coordinates cachedMainlandFix() { return null; }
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
        default Consumer<Object> sending(Object network, Object callback, Object payload)
                throws ReflectiveOperationException { return null; }
        default void clear() {}
    }

    interface RerouteTicket {
        String tripId();
        Provider provider();
        RoutePlan.Mode mode();
        Coordinates origin();
        Coordinates destination();
        default Object activeDestinationWaypoint() { return null; }
        boolean isCurrent();
        default boolean hostFinished() { return false; }
        default void issued(String tripId, RoutePlan plan) {}
    }

    private static final String TAG = "MapsBridgeRoute";
    private final Delegate delegate;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Attempt> pending = new HashSet<>(); // Main looper only.
    private volatile int generation;
    private volatile int previewGeneration;
    private final List<Reroutes> reroutes = new CopyOnWriteArrayList<>();
    private final RouteWaypointNames waypointNames;
    // An active trip keeps its coordinate system across layer changes and background reroutes.
    private final Map<String, Crs> issuedTrips = new LinkedHashMap<>();
    private final RouteCoordinates coordinates = new RouteCoordinates(); // Main looper only.
    private Runnable enableNavigation;

    private final RouteEnvelope envelope;
    private final Method serialize, parse;
    private final Object defaultResponse;

    private NativeRouteTransport(HostSymbols symbols, Delegate delegate, RouteWaypointNames waypoints)
            throws ReflectiveOperationException {
        waypointNames = waypoints;
        this.delegate = delegate;
        envelope = new RouteEnvelope(symbols);
        Class<?> proto = symbols.type("cnrh");
        serialize = symbols.method(proto, "toByteArray");
        parse = symbols.method(proto, "parseFrom", proto, byte[].class);
        defaultResponse = symbols.field(symbols.type("cqzm"), "a").get(null);
    }

    static NativeRouteTransport install(HostHooks hooks, HostSymbols symbols, Delegate delegate,
                                        RouteWaypointNames waypoints) throws ReflectiveOperationException {
        NativeRouteTransport result = new NativeRouteTransport(symbols, delegate, waypoints);
        result.envelope.install(hooks, result);
        return result;
    }

    Object intercept(Object network, Object packet, Object payload, RouteWaypointNames.Selection preview) {
        int epoch = generation;
        int previewEpoch = previewGeneration;
        boolean enabled = delegate.enabled();
        if (!enabled && reroutes.isEmpty()) return null;
        try {
            RerouteTicket ticket = preview == null ? takeReroute(payload) : null;
            if (ticket == null ? preview == null || !enabled : !delegate.navigationModes().contains(ticket.mode())) {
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
            try {
                String existing = NativeRouteRequest.waypointTitle(request.destinationWaypoint);
                if (waypointNames.syntheticTitle(existing, request.destinationWaypoint)) {
                    request = request.withoutDestinationTitle();
                    existing = null;
                }
                if (existing == null) {
                    String feature = NativeRouteRequest.waypointFeature(request.destinationWaypoint);
                    String name = ticket == null ? waypointNames.selectedTitle(preview.destination(), request.destination, feature)
                            : waypointNames.activeTitle(ticket.activeDestinationWaypoint(), feature);
                    if (name != null) request = request.withDestinationName(name);
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                // The original request still carries any name Maps serialized.
            }
            RouteEnvelope.Call call = envelope.new Call(network, packet, payload);
            Attempt job = new Attempt(call, epoch, previewEpoch, request, ticket);
            call.result.whenComplete((ignored, error) -> {
                if (call.result.isCancelled()) main.post(job::cancelProvider);
            });
            return main.post(job::begin) ? call.handle : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            trace("transport-pass");
            return null;
        }
    }

    boolean observesDirections() {
        return delegate.enabled() || !reroutes.isEmpty() && delegate.navigationSessionAllowed();
    }

    RouteWaypointNames.Selection preview(Object network, Object callback, Object payload)
            throws ReflectiveOperationException {
        int epoch = generation, page = previewGeneration;
        if (!delegate.enabled()) return null;
        return waypointNames.observe(network, callback, payload, () ->
                epoch == generation && page == previewGeneration && delegate.enabled()
                        ? delegate.cachedMainlandFix() : null);
    }

    Consumer<Object> sending(Object network, Object callback, Object payload) throws ReflectiveOperationException {
        if (!delegate.navigationSessionAllowed()) return null;
        for (Reroutes source : reroutes) {
            Consumer<Object> publication = source.sending(network, callback, payload);
            if (publication != null) return publication;
        }
        return null;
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

    synchronized boolean isIssuedNavigation(String tripId) {
        if (!issuedTrips.containsKey(tripId)) return false;
        RoutePlan.Mode mode = NativeRouteResponse.navigationTripMode(tripId);
        return mode != null && delegate.navigationModes().contains(mode);
    }

    String activeDestinationTitle(Object waypoint) {
        try {
            return waypointNames.activeTitle(waypoint, null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    void onFirstPlan(Runnable enable) { enableNavigation = enable; }

    private synchronized void rememberIssued(List<String> ids, Crs crs) {
        for (String id : ids) issuedTrips.put(id, crs);
        while (issuedTrips.size() > 128) issuedTrips.remove(issuedTrips.keySet().iterator().next());
    }

    void clear() {
        synchronized (this) {
            generation++;
            issuedTrips.clear();
            coordinates.clear();
        }
        for (Reroutes source : reroutes) source.clear();
        for (Attempt job : pending.toArray(new Attempt[0])) job.restore();
    }

    void clearPreviews() {
        previewGeneration++;
        for (Attempt job : pending.toArray(new Attempt[0])) {
            if (job.ticket == null) job.restore();
        }
    }

    private final class Attempt implements SearchClient.RouteListener {
        final RouteEnvelope.Call call;
        final Executor worker;
        final Future<?> result;
        final int epoch;
        final int previewEpoch;
        final RerouteTicket ticket;
        NativeRouteRequest request;
        Runnable cancel;
        Runnable cancelLookup;
        String issuedId;
        final List<String> deliveredIds = new ArrayList<>();
        Set<RoutePlan.Mode> navigationModes = Collections.emptySet();
        Crs crs = Crs.WGS84;
        RoutePlan replacement;
        boolean closed;

        Attempt(RouteEnvelope.Call call, int epoch, int previewEpoch, NativeRouteRequest request, RerouteTicket ticket) {
            this.call = call;
            this.worker = call.worker;
            this.result = call.result;
            this.epoch = epoch;
            this.previewEpoch = previewEpoch;
            this.request = request;
            this.ticket = ticket;
        }

        boolean current() {
            if (closed || result.isDone() || epoch != generation || !envelope.allowed(call.network, call.packet)) return false;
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
                Coordinates fix = null;
                if (request.needsCurrentLocation()) {
                    fix = delegate.currentMainlandFix();
                    request = request.withCurrentLocation(fix);
                    if (request == null) {
                        trace(fix == null ? "current-location-unavailable" : "current-location-mismatch");
                        restore();
                        return;
                    }
                }
                if (ticket == null) {
                    request = coordinates.preview(request);
                } else {
                    crs = issuedTrips.getOrDefault(ticket.tripId(), Crs.WGS84);
                    request = RouteCoordinates.reroute(request, crs);
                }
                if (request == null) { restore(); return; }
                if (ticket == null && enableNavigation != null) {
                    Runnable enable = enableNavigation;
                    enableNavigation = null;
                    enable.run();
                }
                EnumSet<RoutePlan.Mode> allowed = EnumSet.copyOf(request.modes);
                allowed.retainAll(delegate.navigationModes());
                navigationModes = allowed;
                if (ticket == null) {
                    // Maps uses the same geometry for route drawing and navigation matching.
                    // A live guider must follow the coordinates actually supplied by Location.
                    boolean liveGuide = fix != null && !NativeRouteRequest.fixedWaypoint(request.originWaypoint)
                            && !navigationModes.isEmpty();
                    if (liveGuide) crs = fix.crs;
                    else if (delegate.usesRoadCoordinates()) crs = Crs.GCJ02;
                }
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
                    if (name != null && !waypointNames.syntheticTitle(name, request.destinationWaypoint)) {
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
                String notice = issues.isEmpty() || ticket != null ? null : previewNotice(issues, plans);
                worker.execute(() -> {
                    if (result.isDone()) return;
                    try {
                        byte[] bytes;
                        if (plans.isEmpty()) {
                            bytes = NativeRouteResponse.noRoutes(request, crs);
                        } else if (ticket == null) {
                            bytes = NativeRouteResponse.buildPreview(plans, request, navigationModes, deliveredIds::add, crs);
                        } else {
                            bytes = NativeRouteResponse.buildReroute(plans, request, (id, plan) -> {
                                issuedId = id;
                                deliveredIds.add(id);
                                replacement = plan;
                            }, crs);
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

        private String previewNotice(Map<RoutePlan.Mode, Integer> issues, List<RoutePlan> plans) {
            if (plans.isEmpty() || plans.get(0).provider != Provider.OSM
                    || !issues.containsKey(RoutePlan.Mode.TRANSIT)) return issueMessage(issues);
            // Maps normally asks for all three tabs. An unsupported mode is
            // expected on this source and isn't an error in a valid car/foot result.
            EnumMap<RoutePlan.Mode, Integer> other = new EnumMap<>(RoutePlan.Mode.class);
            other.putAll(issues);
            other.remove(RoutePlan.Mode.TRANSIT);
            if (!other.isEmpty()) return issueMessage(other);
            return request.selectedMode() == RoutePlan.Mode.TRANSIT ? "OpenStreetMap 暂不提供公交路线。" : null;
        }

        @Override public void onUnavailable() {
            trace("provider-unavailable");
            restore();
        }

        void complete(Object response, String notice) {
            if (!current()) { restore(); return; }
            try {
                if (ticket != null) ticket.issued(issuedId, replacement);
                if (call.success(response)) {
                    if (epoch == generation && !deliveredIds.isEmpty()) {
                        rememberIssued(deliveredIds, crs);
                    }
                    if (ticket == null && epoch == generation && previewEpoch == previewGeneration) {
                        coordinates.delivered(request, crs);
                    }
                    trace(ticket == null ? "provider-response-" + request.modes : "route-reroute-response");
                    if (notice != null && epoch == generation && previewEpoch == previewGeneration && delegate.enabled()) {
                        delegate.showRouteIssues(notice);
                    }
                }
                cancelProvider();
            } catch (RuntimeException | LinkageError unavailable) {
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
                    call.resume();
                });
            } catch (RuntimeException rejected) {
                call.fail(rejected);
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
