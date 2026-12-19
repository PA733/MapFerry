package com.ypemc.mapferry.hook;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.Future;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Verify a road reroute at the shared directions dispatch using the live RPC job and callback. */
final class RerouteOwner implements NativeRouteTransport.Reroutes {
    private final Predicate<String> issued;
    private final BiPredicate<Coordinates, Coordinates> area;
    private final Method waypointCount, lastWaypoint, point, projected, geographic, tripId;
    private final Field trip, navigable, lat, lon;
    private final Field taskModel, taskReason, taskLocation, taskFuture, taskTransport, taskBody, taskHandle, started;
    private final Field receiver, callbackKind, callbackTask;
    private final Object reroute;
    private volatile Ticket latest;
    private final int onlineArm;

    RerouteOwner(HostSymbols s, Predicate<String> issued, BiPredicate<Coordinates, Coordinates> area)
            throws ReflectiveOperationException {
        this.issued = issued;
        this.area = area;
        if (s.routes == null || s.routes.onlineRerouteArm() < 0) {
            throw new NoSuchFieldException("Unverified online reroute callback");
        }
        onlineArm = s.routes.onlineRerouteArm();
        Class<?> model = s.type("yij"), task = s.type("bmmc");
        taskBody = field(s, task, "r");
        taskHandle = field(s, task, "k");
        started = field(s, task, "B");
        waypointCount = s.method(model, "n");
        lastWaypoint = s.method(model, "w");
        point = s.method(s.type("yjm"), "m");
        projected = s.method(s.type("ajua"), "q");
        geographic = s.method(s.type("bkaz"), "v");
        lat = s.field(s.type("bkas"), "a");
        lon = s.field(s.type("bkas"), "b");
        trip = field(s, model, "ac");
        tripId = s.method(s.type("crhu"), "M");
        navigable = field(s, model, "Q");
        reroute = s.enumValue("bmlz", "REROUTE");
        taskModel = field(s, task, "q");
        taskReason = field(s, task, "t");
        taskLocation = field(s, task, "G");
        taskFuture = field(s, task, "K");
        taskTransport = field(s, task, "O");
        receiver = field(s, s.type("bmlx"), "e");
        callbackKind = field(s, s.type("aylz"), "$cid");
        callbackTask = field(s, s.type("aylz"), "a");
        if (!Future.class.isAssignableFrom(taskFuture.getType()) || started.getType() != boolean.class
                || taskModel.getType() != model || taskBody.getType() != s.type("cqzl") || taskHandle.getType() != s.type("azyb")
                || taskLocation.getType() != s.type("ajua") || taskTransport.getType() != s.type("caud")) {
            throw new NoSuchFieldException("Road navigation request");
        }
    }

    @Override public Consumer<Object> sending(Object network, Object subscriber, Object payload)
            throws ReflectiveOperationException {
        // bmmc.q -> bjky.a -> xsk.a preserves the job inside the online callback.
        // Other arms (including local results) must not authorize a provider request.
        if (!receiver.getDeclaringClass().isInstance(subscriber) || payload == null) return null;
        Object callback = receiver.get(subscriber);
        if (!callbackKind.getDeclaringClass().isInstance(callback) || callbackKind.getInt(callback) != onlineArm) return null;
        Object job = callbackTask.get(callback);
        // In 26.49 only the active navigation reroute path creates a REROUTE
        // job. Its synchronized send publishes this exact request, then stores
        // the returned handle under the same lock. Never infer by endpoint.
        if (!taskModel.getDeclaringClass().isInstance(job) || !Thread.holdsLock(job)
                || !started.getBoolean(job) || taskTransport.get(job) != network
                || taskBody.get(job) != payload || taskHandle.get(job) != null
                || taskReason.get(job) != reroute) return null;
        Object model = taskModel.get(job), fix = taskLocation.get(job);
        if (model == null || fix == null
                || !navigable.getBoolean(model) || !Integer.valueOf(2).equals(waypointCount.invoke(model))) return null;
        String id = (String) tripId.invoke(trip.get(model));
        RoutePlan.Mode mode = NativeRouteResponse.navigationTripMode(id);
        if (mode == null || mode == RoutePlan.Mode.TRANSIT || !issued.test(id)) return null;
        Future<?> outcome = (Future<?>) taskFuture.get(job);
        if (outcome == null || outcome.isDone()) return null;
        Object end = lastWaypoint.invoke(model);
        Coordinates destination = coordinates(point.invoke(end));
        Coordinates origin = coordinates(geographic.invoke(projected.invoke(fix)));
        if (!area.test(origin, destination)) return null;
        Ticket ticket = new Ticket(job, model, outcome, payload, end, id, origin, destination);
        latest = ticket;
        return handle -> {
            ticket.handle = new WeakReference<>(handle);
            ticket.sending = false;
            if (handle == null) synchronized (this) { if (latest == ticket) latest = null; }
        };
    }

    @Override public Ticket take(Object payload) {
        Ticket t = latest;
        if (t == null || payload == null || t.outgoing.get() != payload || !t.isCurrent()) return null;
        synchronized (this) {
            if (t != latest || t.claimed) return null;
            t.claimed = true;
            return t;
        }
    }

    @Override public synchronized void clear() {
        latest = null;
    }

    final class Ticket implements NativeRouteTransport.RerouteTicket {
        final WeakReference<Object> job, model, outgoing, selectedEnd;
        private volatile WeakReference<Object> handle = new WeakReference<>(null);
        private volatile boolean sending = true;
        private final WeakReference<Future<?>> outcome;
        private final String id;
        private final Coordinates origin, destination;
        private boolean claimed;

        Ticket(Object task, Object model, Future<?> outcome, Object payload, Object end,
               String id, Coordinates origin, Coordinates destination) {
            this.job = new WeakReference<>(task);
            this.model = new WeakReference<>(model);
            this.outgoing = new WeakReference<>(payload);
            this.selectedEnd = new WeakReference<>(end);
            this.outcome = new WeakReference<>(outcome);
            this.id = id;
            this.origin = origin;
            this.destination = destination;
        }

        @Override public RoutePlan.Mode mode() { return NativeRouteResponse.navigationTripMode(id); }
        @Override public String tripId() { return id; }
        @Override public Provider provider() { return NativeRouteResponse.navigationTripProvider(id); }
        @Override public Coordinates origin() { return origin; }
        @Override public Coordinates destination() { return destination; }
        @Override public Object activeDestinationWaypoint() { return selectedEnd.get(); }

        @Override public boolean hostFinished() {
            Future<?> future = outcome.get();
            return future != null && future.isDone();
        }

        private boolean attached() throws IllegalAccessException {
            Future<?> future = outcome.get();
            Object task = job.get();
            if (future == null || future.isDone() || task == null || !issued.test(id)
                    || taskFuture.get(task) != future || taskModel.get(task) != model.get()
                    || taskBody.get(task) != outgoing.get()) return false;
            if (sending) return true; // synchronous continuation inside caud.aq
            synchronized (task) {
                Object expected = handle.get();
                return expected != null && taskHandle.get(task) == expected && !future.isDone();
            }
        }

        @Override public boolean isCurrent() {
            if (latest != this) return false;
            try { return attached() && latest == this; }
            catch (ReflectiveOperationException | RuntimeException | LinkageError changed) { return false; }
        }
    }

    private Coordinates coordinates(Object p) throws IllegalAccessException {
        return Coordinates.wgs84(lat.getDouble(p), lon.getDouble(p));
    }

    private static Field field(HostSymbols s, Class<?> c, String name) throws ReflectiveOperationException {
        Field f = s.declaredField(c, name);
        f.setAccessible(true);
        return f;
    }
}
