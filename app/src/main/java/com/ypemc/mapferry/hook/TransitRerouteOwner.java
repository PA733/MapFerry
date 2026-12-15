package com.ypemc.mapferry.hook;

import android.util.Log;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.function.Consumer;
import java.util.function.Predicate;
import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Associates the Live Trips off-route callback with the selected transit trip and its exact online request. */
final class TransitRerouteOwner implements NativeRouteTransport.Reroutes {
    private final Predicate<String> issued;
    private final Method updates;
    private final Field observerOwner, subscribers, subscriberLock;
    private final Class<?> callbackType;
    private final Field trackerService, trackerTrips, running, callbackKind, callbackService, callbackModel,
            callbackFix, serviceNetwork, serviceTask, trip, lat, lng;
    private final Method selected, identifier, waypointCount, lastWaypoint, waypointPoint, fixPoint;
    private volatile Ticket latest;

    TransitRerouteOwner(HostSymbols s, Predicate<String> issued) throws ReflectiveOperationException {
        this.issued = issued;
        callbackType = s.type("yam");
        updates = s.method(s.type("yao"), "d");
        observerOwner = HostSymbols.finalField(s.type("yar"), s.type("yat"));
        Class<?> registry = s.type("bntp").getSuperclass();
        subscribers = HostSymbols.finalField(registry, Map.class);
        subscriberLock = HostSymbols.finalField(registry, ReadWriteLock.class);
        trackerService = field(s, "yat", "d");
        trackerTrips = field(s, "yat", "m");
        running = field(s, "yat", "R");
        callbackKind = field(s, "yam", "$cid");
        callbackService = field(s, "yam", "d");
        callbackModel = field(s, "yam", "c");
        callbackFix = field(s, "yam", "a");
        serviceNetwork = field(s, "yao", "i");
        serviceTask = field(s, "yao", "s");
        trip = field(s, "yij", "ac");
        lat = field(s, "bkas", "a");
        lng = field(s, "bkas", "b");
        selected = s.method(s.type("yiq"), "f");
        identifier = s.method(s.type("crhu"), "M");
        waypointCount = s.method(s.type("yij"), "n");
        lastWaypoint = s.method(s.type("yij"), "w");
        waypointPoint = s.method(s.type("yjm"), "m");
        fixPoint = s.method(s.type("ajua"), "p");
    }

    private static Field field(HostSymbols s, String type, String name) throws ReflectiveOperationException {
        Field f = s.declaredField(s.type(type), name);
        f.setAccessible(true);
        return f;
    }

    // A running Live Trips session subscribes to the service's own route channel.
    // Resolve that exact observer at dispatch. No retained controller from an
    // earlier Start, and no blocking on a subscriber update under the service lock.
    private Object tracker(Object service, Object model) throws ReflectiveOperationException {
        Object channel = updates.invoke(service);
        Lock read = ((ReadWriteLock) subscriberLock.get(channel)).readLock();
        if (!read.tryLock()) return null;
        try {
            Object result = null;
            for (Object observer : ((Map<?, ?>) subscribers.get(channel)).keySet()) {
                if (!observerOwner.getDeclaringClass().isInstance(observer)) continue;
                Object live = observerOwner.get(observer);
                if (live == null || trackerService.get(live) != service || !selected(live, model)) continue;
                if (result != null) return null;
                result = live;
            }
            return result;
        } finally {
            read.unlock();
        }
    }

    @Override public Consumer<Object> sending(Object network, Object callback, Object payload) {
        Ticket ticket = bind(network, callback, payload);
        if (ticket == null) return null;
        return handle -> {
            ticket.handle = new WeakReference<>(handle);
            ticket.sending = false;
        };
    }

    private synchronized Ticket bind(Object network, Object callback, Object payload) {
        if (payload == null) return null;
        try {
            // yam #0 is a trip update. Only yao.j constructs #1, for a route from the new position.
            if (!callbackType.isInstance(callback) || callbackKind.getInt(callback) != 1) return null;
            Object service = callbackService.get(callback), model = callbackModel.get(callback);
            if (service == null || !Thread.holdsLock(service) || serviceNetwork.get(service) != network
                    || serviceTask.get(service) != null || model == null) return null;
            String id = (String) identifier.invoke(trip.get(model));
            if (NativeRouteResponse.navigationTripMode(id) != RoutePlan.Mode.TRANSIT || !issued.test(id)
                    || (int) waypointCount.invoke(model) != 2) return null;
            Object owner = tracker(service, model);
            if (owner == null) return null;
            Object end = lastWaypoint.invoke(model);
            Coordinates start = coordinates(fixPoint.invoke(callbackFix.get(callback)));
            Coordinates goal = coordinates(waypointPoint.invoke(end));
            Ticket ticket = new Ticket(owner, service, model, end, payload, id, start, goal);
            latest = ticket;
            if (Log.isLoggable("MapsBridgeRoute", Log.DEBUG)) Log.d("MapsBridgeRoute", "transit-reroute-envelope");
            return ticket;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError changed) {
            return null;
        }
    }

    private boolean selected(Object owner, Object model) throws ReflectiveOperationException {
        Object trips = trackerTrips.get(owner);
        return running.getBoolean(owner) && model != null && trips != null && selected.invoke(trips) == model;
    }

    private Coordinates coordinates(Object point) throws IllegalAccessException {
        return Coordinates.wgs84(lat.getDouble(point), lng.getDouble(point));
    }

    @Override public synchronized NativeRouteTransport.RerouteTicket take(Object payload) {
        Ticket ticket = latest;
        if (ticket == null || ticket.claimed || ticket.packet.get() != payload || !ticket.isCurrent()) return null;
        ticket.claimed = true;
        return ticket;
    }

    @Override public synchronized void clear() { latest = null; }

    final class Ticket implements NativeRouteTransport.RerouteTicket {
        private final WeakReference<Object> owner, service, model, end, packet;
        private final String id;
        private final Coordinates origin, destination;
        private boolean claimed;
        private volatile boolean sending = true;
        private volatile WeakReference<Object> handle = new WeakReference<>(null);

        Ticket(Object owner, Object service, Object model, Object end, Object packet, String id,
               Coordinates origin, Coordinates destination) {
            this.owner = new WeakReference<>(owner);
            this.service = new WeakReference<>(service);
            this.model = new WeakReference<>(model);
            this.end = new WeakReference<>(end);
            this.packet = new WeakReference<>(packet);
            this.id = id;
            this.origin = origin;
            this.destination = destination;
        }

        @Override public RoutePlan.Mode mode() { return RoutePlan.Mode.TRANSIT; }
        @Override public String tripId() { return id; }
        @Override public Provider provider() { return NativeRouteResponse.navigationTripProvider(id); }
        @Override public Coordinates origin() { return origin; }
        @Override public Coordinates destination() { return destination; }
        @Override public Object activeDestinationWaypoint() { return end.get(); }
        @Override public boolean isCurrent() {
            if (latest != this || !issued.test(id)) return false;
            try {
                return !finished();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError changed) {
                return false;
            }
        }

        @Override public boolean hostFinished() {
            try {
                return finished();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError changed) {
                return false; // Let Maps try its original operation if job state cannot be read.
            }
        }

        private boolean finished() throws ReflectiveOperationException {
            Object session = owner.get(), job = service.get();
            if (session == null || job == null || trackerService.get(session) != job || !selected(session, model.get())) {
                return true;
            }
            if (sending) return false;
            Object live = serviceTask.get(job), expected = handle.get();
            return expected == null || live != expected;
        }

    }
}
