package cn.mapsbridge.hook;

import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.Future;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.concurrent.atomic.AtomicReference;

import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;

/** Associates one 26.49 native REROUTE job with its online attempt for a current provider-guided drive. */
final class RerouteOwner implements NativeRouteTransport.Reroutes {
    private static final String TAG = "MapsBridgeNavTrial";

    private final BooleanSupplier authorized;
    private final BiPredicate<Coordinates, Coordinates> area;
    private final boolean observing;
    private final Method current, waypointCount, lastWaypoint, point, projected, geographic, tripId;
    private final Field planner, trip, navigable, lat, lon;
    private final Field taskRequest, taskModel, taskReason, taskLocation, taskFuture, taskTransport, outgoingRequest;
    private final ObservationFields observed;
    private final Object reroute;
    private final ThreadLocal<Object> rerouting = new ThreadLocal<>();
    private final ThreadLocal<Ticket> online = new ThreadLocal<>();
    private volatile Ticket latest;
    private record Dispatch(WeakReference<Object> payload, WeakReference<Ticket> ticket) {}
    private volatile Dispatch observation;
    private long generation;

    private RerouteOwner(HostSymbols symbols, BooleanSupplier authorized, BiPredicate<Coordinates, Coordinates> area,
                         boolean observing) throws ReflectiveOperationException {
        this.authorized = authorized;
        this.area = area;
        this.observing = observing;
        Class<?> controller = symbols.type("bmkr"), model = symbols.type("yij"), task = symbols.type("bmmc");
        current = symbols.declaredMethod(controller, "e");
        current.setAccessible(true);
        planner = field(symbols, controller, "n");
        waypointCount = symbols.method(model, "n");
        lastWaypoint = symbols.method(model, "w");
        point = symbols.method(symbols.type("yjm"), "m");
        projected = symbols.method(symbols.type("ajua"), "q");
        geographic = symbols.method(symbols.type("bkaz"), "v");
        lat = symbols.field(symbols.type("bkas"), "a");
        lon = symbols.field(symbols.type("bkas"), "b");
        trip = field(symbols, model, "ac");
        tripId = symbols.method(symbols.type("crhu"), "M");
        navigable = field(symbols, model, "Q");
        reroute = symbols.enumValue("bmlz", "REROUTE");
        taskRequest = field(symbols, task, "r");
        taskModel = field(symbols, task, "q");
        taskReason = field(symbols, task, "t");
        taskLocation = field(symbols, task, "G");
        taskFuture = field(symbols, task, "K");
        taskTransport = field(symbols, task, "O");
        outgoingRequest = field(symbols, symbols.type("xsi"), "a");
        observed = observing ? new ObservationFields(symbols, controller, model) : null;
    }

    /** Regular navigation does not depend on the private host fields used to verify a drive. */
    private static final class ObservationFields {
        final Field manager, geometry, driverModel, driverState, activeStep, stepNumber;
        final Method vertexCount, vertex;

        ObservationFields(HostSymbols symbols, Class<?> controller, Class<?> model)
                throws ReflectiveOperationException {
            manager = field(symbols, controller, "D");
            geometry = field(symbols, model, "k");
            vertexCount = symbols.method(symbols.type("bkbe"), "g");
            vertex = symbols.method(symbols.type("bkbe"), "n", int.class);
            driverModel = field(symbols, symbols.type("bmdh"), "d");
            driverState = field(symbols, symbols.type("bmdh"), "a");
            activeStep = field(symbols, symbols.type("bmdm"), "d");
            stepNumber = field(symbols, symbols.type("yja"), "h");
        }
    }

    static RerouteOwner install(HostHooks hooks, HostSymbols symbols, BooleanSupplier authorized,
                                BiPredicate<Coordinates, Coordinates> area, boolean observing)
            throws ReflectiveOperationException {
        RerouteOwner owner = new RerouteOwner(symbols, authorized, area, observing);
        Class<?> controller = symbols.type("bmkr"), fix = symbols.type("ajua"), packet = symbols.type("xsi");
        Class<?> timer = symbols.type("com.google.android.apps.gmm.util.clearcut.metrics.Metrics$TimerMetric");
        hooks.add(symbols.declaredMethod(controller, "G", fix, symbols.type("aipo"), boolean.class,
                boolean.class, boolean.class, int.class), "trial-reroute-context", chain -> {
            if (!owner.authorized.getAsBoolean()) return chain.proceed();
            if (owner.observing) owner.observeRequest(chain.getThisObject());
            Object previous = owner.rerouting.get();
            owner.rerouting.set(chain.getThisObject());
            try {
                return chain.proceed();
            } finally {
                restore(owner.rerouting, previous);
            }
        });
        hooks.add(symbols.declaredMethod(symbols.type("bmmn"), "b", symbols.type("cqzl"), symbols.type("bmlz"),
                fix, timer, timer, symbols.type("yij")), "trial-reroute-job", chain -> {
            Object controllerInstance = owner.rerouting.get();
            if (controllerInstance != null && chain.getArg(1) == owner.reroute) {
                // A second reroute supersedes the first even if it cannot be converted.
                long generation = owner.supersede();
                try {
                    Ticket started = owner.begin(controllerInstance, chain.getThisObject(),
                            chain.getArg(0), chain.getArg(2), chain.getArg(5));
                    owner.publish(generation, started);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                    owner.trace("public-reroute-context-unavailable");
                }
            }
            return chain.proceed();
        });
        hooks.add(symbols.declaredMethod(symbols.type("bmmc"), "q"), "trial-reroute-online", chain -> {
            Ticket previous = owner.online.get();
            Ticket matched = owner.matchOnlineTask(chain.getThisObject());
            owner.online.set(matched);
            try {
                return chain.proceed();
            } finally {
                restore(owner.online, previous);
            }
        });
        hooks.add(symbols.declaredMethod(symbols.type("caud"), "aq", packet), "trial-reroute-envelope", chain -> {
            Ticket ticket = owner.online.get();
            if (ticket != null && ticket.isCurrent()) {
                try {
                    if (chain.getThisObject() == owner.taskTransport.get(ticket.task.get())) {
                        Object payload = owner.outgoingRequest.get(chain.getArg(0));
                        ticket.outgoing.set(new WeakReference<>(payload));
                        if (owner.observing) owner.observation = new Dispatch(new WeakReference<>(payload), new WeakReference<>(ticket));
                        owner.trace("public-reroute-online-envelope");
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                    ticket.outgoing.set(null);
                }
            }
            return chain.proceed();
        });
        if (!observing) return owner;
        hooks.add(symbols.declaredMethod(symbols.type("bmkf"), "c"), "trial-reroute-actual-route", chain -> {
            Object result = chain.proceed();
            Ticket ticket = owner.latest;
            if (ticket != null && chain.getThisObject() == ticket.guiders.get() && result != ticket.model.get()) {
                ticket.replaced(result);
            }
            return result;
        });
        hooks.add(symbols.method(symbols.type("bmdh"), "h", fix, boolean.class), "trial-reroute-step", chain -> {
            Object result = chain.proceed();
            Ticket ticket = owner.latest;
            if (ticket != null && ticket.adopted.get() != null && Log.isLoggable(TAG, Log.DEBUG)) {
                ticket.sampleStep(chain.getThisObject());
            }
            return result;
        });
        return owner;
    }

    private synchronized long supersede() {
        latest = null;
        return ++generation;
    }

    @Override public void clear() {
        supersede();
    }

    private synchronized void publish(long started, Ticket ticket) {
        if (generation == started) latest = ticket;
    }

    private synchronized void forget(Ticket ticket) {
        if (latest == ticket) latest = null;
    }

    private void observeRequest(Object controller) {
        if (!Log.isLoggable(TAG, Log.DEBUG)) return;
        try {
            Object active = current.invoke(controller);
            if (active != null && ownsGuidedTrip((String) tripId.invoke(trip.get(active)))) {
                trace("public-reroute-event");
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // When attribution is unavailable this observation is intentionally silent.
        }
    }

    private static boolean ownsGuidedTrip(String id) {
        return NativeRouteResponse.navigationTripProvider(id) != null;
    }

    private Ticket begin(Object controller, Object actualPlanner, Object query, Object fix, Object model)
            throws ReflectiveOperationException {
        if (!authorized.getAsBoolean() || model == null || fix == null || query == null
                || actualPlanner != planner.get(controller) || current.invoke(controller) != model
                || !navigable.getBoolean(model) || !Integer.valueOf(2).equals(waypointCount.invoke(model))) return null;
        String id = (String) tripId.invoke(trip.get(model));
        if (!ownsGuidedTrip(id) || NativeRouteResponse.navigationTripMode(id) == RoutePlan.Mode.TRANSIT) return null;
        Object selectedEnd = lastWaypoint.invoke(model);
        Coordinates goal = coordinates(point.invoke(selectedEnd));
        Coordinates start = coordinates(geographic.invoke(projected.invoke(fix)));
        if (!area.test(start, goal)) return null;
        trace("public-reroute-owned-job");
        return new Ticket(controller, model, observing ? observed.manager.get(controller) : null, query, fix, start, goal,
                NativeRouteResponse.navigationTripProvider(id), NativeRouteResponse.navigationTripMode(id), selectedEnd);
    }

    private Ticket matchOnlineTask(Object task) {
        Ticket t = latest;
        if (t == null) return null;
        try {
            if (t.raw.get() != taskRequest.get(task) || t.model.get() != taskModel.get(task)
                    || t.fix.get() != taskLocation.get(task) || taskReason.get(task) != reroute) return null;
            t.task = new WeakReference<>(task);
            return t.isCurrent() ? t : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    @Override public Ticket take(Object payload) {
        Ticket t = latest;
        if (t == null || payload == null) return null;
        WeakReference<Object> ref = t.outgoing.get();
        return ref != null && ref.get() == payload && t.outgoing.compareAndSet(ref, null) && t.isCurrent() ? t : null;
    }

    /** Read-only diagnostic. A sibling request outside this job never opens a diagnostic window. */
    void observeDispatch(String stage, Object payload) {
        if (!Log.isLoggable(TAG, Log.DEBUG) || payload == null) return;
        Dispatch seen = observation;
        boolean same = seen != null && seen.payload.get() == payload;
        Ticket nested = online.get();
        if (!same && nested == null) return;
        Ticket ticket = same ? seen.ticket.get() : nested;
        trace("public-reroute-dispatch stage=" + stage + " exact=" + same + " sameThread=" + (nested != null)
                + " current=" + (ticket != null && ticket.isCurrent()) + " finished=" + (ticket != null && ticket.hostFinished()));
    }

    final class Ticket implements NativeRouteTransport.RerouteTicket {
        final Coordinates origin, destination;
        final Provider provider;
        final RoutePlan.Mode mode;
        final WeakReference<Object> selectedEnd;
        final WeakReference<Object> controller, model, guiders, raw, fix;
        final AtomicReference<WeakReference<Object>> outgoing = new AtomicReference<>();
        volatile WeakReference<Object> task = new WeakReference<>(null);
        private volatile String issued;
        private volatile RoutePlan issuedPlan;
        private volatile boolean retired;
        private WeakReference<Object> lastObserved = new WeakReference<>(null);
        private volatile WeakReference<Object> adopted = new WeakReference<>(null);
        private int lastStep = -1;

        Ticket(Object controller, Object model, Object guiders, Object raw, Object fix,
               Coordinates origin, Coordinates destination, Provider provider, RoutePlan.Mode mode, Object selectedEnd) {
            this.controller = new WeakReference<>(controller);
            this.model = new WeakReference<>(model);
            this.guiders = new WeakReference<>(guiders);
            this.raw = new WeakReference<>(raw);
            this.fix = new WeakReference<>(fix);
            this.origin = origin;
            this.destination = destination;
            this.provider = provider;
            this.mode = mode;
            this.selectedEnd = new WeakReference<>(selectedEnd);
        }

        @Override public RoutePlan.Mode mode() { return mode; }
        @Override public Provider provider() { return provider; }
        @Override public Coordinates origin() { return origin; }
        @Override public Coordinates destination() { return destination; }
        @Override public Object activeDestinationWaypoint() { return selectedEnd.get(); }

        @Override public boolean hostFinished() {
            Object job = task.get();
            if (job == null) return false;
            try {
                Future<?> outcome = (Future<?>) taskFuture.get(job);
                return outcome != null && outcome.isDone();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                return false;
            }
        }

        @Override public boolean isCurrent() {
            if (this != latest || retired || !authorized.getAsBoolean()) return false;
            try {
                Object old = model.get(), owner = controller.get(), job = task.get();
                if (old == null || owner == null || job == null) return false;
                Future<?> outcome = (Future<?>) taskFuture.get(job);
                return outcome != null && !outcome.isDone() && current.invoke(owner) == old && !retired && latest == this;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                return false;
            }
        }

        @Override public void issued(String id, RoutePlan plan) {
            if (observing && NativeRouteResponse.navigationTripProvider(id) == provider
                    && NativeRouteResponse.navigationTripMode(id) == mode && plan.provider == provider && plan.mode == mode) {
                issuedPlan = plan;
                issued = id;
                trace("public-reroute-provider-candidate");
            }
        }

        synchronized void replaced(Object active) {
            if (retired && active == lastObserved.get()) return;
            retired = true;
            lastObserved = new WeakReference<>(active);
            adopted = new WeakReference<>(null);
            if (active == null || !Log.isLoggable(TAG, Log.DEBUG)) {
                forget(this);
                return;
            }
            try {
                String candidate = issued;
                boolean same = candidate != null && candidate.equals(tripId.invoke(trip.get(active)));
                boolean shapeMatched = issuedPlan != null && matchesShape(issuedPlan, active);
                if (same && shapeMatched) adopted = new WeakReference<>(active);
                trace("public-reroute-current candidateMatched=" + same + " shapeMatched=" + shapeMatched);
                if (!same && hostFinished()) forget(this);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                trace("public-reroute-current-unavailable");
            }
        }

        void sampleStep(Object driver) {
            try {
                Object active = observed.driverModel.get(driver), nav = controller.get();
                if (active == null || active != adopted.get() || nav == null || current.invoke(nav) != active) return;
                Object step = observed.activeStep.get(observed.driverState.get(driver));
                if (step != null) {
                    int number = observed.stepNumber.getInt(step);
                    synchronized (this) {
                        if (adopted.get() == active && number != lastStep) {
                            lastStep = number;
                            trace("public-reroute-step index=" + number);
                        }
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                trace("public-reroute-step-unavailable");
            }
        }
    }

    private boolean matchesShape(RoutePlan expected, Object active) throws ReflectiveOperationException {
        Object shape = observed.geometry.get(active);
        int size = (Integer) observed.vertexCount.invoke(shape), index = 0;
        long lastLat = Long.MIN_VALUE, lastLon = Long.MIN_VALUE;
        for (RoutePlan.Step step : expected.steps) {
            for (Coordinates provider : step.geometry) {
                Coordinates p = provider.toWgs84();
                long a = Math.round(p.latitude * 1e7), b = Math.round(p.longitude * 1e7);
                if (lastLat == a && lastLon == b) continue;
                if (index == size) return false;
                Object actual = geographic.invoke(observed.vertex.invoke(shape, index++));
                if (Math.abs(lat.getDouble(actual) - p.latitude) > 1e-6
                        || Math.abs(lon.getDouble(actual) - p.longitude) > 1e-6) return false;
                lastLat = a;
                lastLon = b;
            }
        }
        return index == size;
    }

    private Coordinates coordinates(Object p) throws IllegalAccessException {
        return Coordinates.wgs84(lat.getDouble(p), lon.getDouble(p));
    }
    private static Field field(HostSymbols s, Class<?> c, String name) throws ReflectiveOperationException {
        Field f = s.declaredField(c, name);
        f.setAccessible(true);
        return f;
    }
    private static <T> void restore(ThreadLocal<T> local, T old) {
        if (old == null) local.remove(); else local.set(old);
    }
    private void trace(String event) { if (observing && Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, event); }
}
