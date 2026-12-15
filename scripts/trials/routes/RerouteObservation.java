package com.ypemc.mapferry.hook;

import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.Consumer;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Only the public drive experiment observes post-delivery trip adoption and step progression. */
final class RerouteObservation implements NativeRouteTransport.Reroutes {
    private static final String TAG = "MapsBridgeNavTrial";
    private final RerouteOwner sessions;
    private final ObservationFields observed;
    private final Field trip, lat, lon;
    private final Method current, tripId, geographic;
    private volatile WeakReference<Object> controller = new WeakReference<>(null);
    private volatile WeakReference<Object> sending = new WeakReference<>(null);
    private volatile Ticket latest;

    private RerouteObservation(HostSymbols s, RerouteOwner sessions) throws ReflectiveOperationException {
        this.sessions = sessions;
        Class<?> controller = s.type("bmkr"), model = s.type("yij");
        observed = new ObservationFields(s, controller, model);
        current = s.declaredMethod(controller, "e");
        current.setAccessible(true);
        trip = field(s, model, "ac");
        tripId = s.method(s.type("crhu"), "M");
        geographic = s.method(s.type("bkaz"), "v");
        lat = s.field(s.type("bkas"), "a");
        lon = s.field(s.type("bkas"), "b");
    }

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

    static RerouteObservation install(HostHooks hooks, HostSymbols symbols, RerouteOwner sessions)
            throws ReflectiveOperationException {
        RerouteObservation owner = new RerouteObservation(symbols, sessions);
        Class<?> fix = symbols.type("ajua");
        // Only this diagnostic build needs to observe later model adoption by the driver.
        hooks.add(symbols.declaredMethod(symbols.type("bmkr"), "G", fix, symbols.type("aipo"), boolean.class,
                boolean.class, boolean.class, int.class), "trial-reroute-controller", chain -> {
            owner.controller = new WeakReference<>(chain.getThisObject());
            return chain.proceed();
        });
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

    @Override public Consumer<Object> sending(Object network, Object callback, Object payload)
            throws ReflectiveOperationException {
        Consumer<Object> publication = sessions.sending(network, callback, payload);
        if (publication != null) {
            sending = new WeakReference<>(payload);
            trace("public-reroute-online-envelope");
        }
        return publication;
    }

    @Override public Ticket take(Object payload) {
        RerouteOwner.Ticket route = sessions.take(payload);
        if (route == null) return null;
        Ticket ticket = new Ticket(route);
        latest = ticket;
        return ticket;
    }

    @Override public void clear() {
        sessions.clear();
        sending.clear();
        latest = null;
    }

    void observeDispatch(String stage, Object payload) {
        if (payload != null && sending.get() == payload) trace("public-reroute-dispatch stage=" + stage);
    }

    private void forget(Ticket ticket) {
        if (latest == ticket) latest = null;
    }

    final class Ticket implements NativeRouteTransport.RerouteTicket {
        final RerouteOwner.Ticket original;
        final WeakReference<Object> model, guiders;
        private volatile String issued;
        private volatile RoutePlan issuedPlan;
        private volatile boolean retired;
        private WeakReference<Object> lastObserved = new WeakReference<>(null);
        private volatile WeakReference<Object> adopted = new WeakReference<>(null);
        private int lastStep = -1;

        Ticket(RerouteOwner.Ticket original) {
            this.original = original;
            model = original.model;
            Object nav = controller.get(), manager = null;
            try {
                if (nav != null) manager = observed.manager.get(nav);
            } catch (IllegalAccessException unavailable) { }
            guiders = new WeakReference<>(manager);
        }

        @Override public RoutePlan.Mode mode() { return original.mode(); }
        @Override public String tripId() { return original.tripId(); }
        @Override public Provider provider() { return original.provider(); }
        @Override public Coordinates origin() { return original.origin(); }
        @Override public Coordinates destination() { return original.destination(); }
        @Override public Object activeDestinationWaypoint() { return original.activeDestinationWaypoint(); }
        @Override public boolean hostFinished() { return original.hostFinished(); }
        @Override public boolean isCurrent() { return !retired && original.isCurrent(); }

        @Override public void issued(String id, RoutePlan plan) {
            if (NativeRouteResponse.navigationTripProvider(id) == provider()
                    && NativeRouteResponse.navigationTripMode(id) == mode() && plan.provider == provider() && plan.mode == mode()) {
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

    private static Field field(HostSymbols s, Class<?> c, String name) throws ReflectiveOperationException {
        Field f = s.declaredField(c, name);
        f.setAccessible(true);
        return f;
    }

    private static void trace(String event) { if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, event); }
}
