package cn.mapsbridge.hook;

import android.util.Log;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.Predicate;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;

/** Associates the Live Trips off-route callback with the selected transit trip and its exact online request. */
final class TransitRerouteOwner implements NativeRouteTransport.Reroutes {
    private final Predicate<String> issued;
    private final ThreadLocal<Object> tracker = new ThreadLocal<>();
    private final Class<?> wrapperType, callbackType;
    private final Field trackerService, trackerTrips, callbackField, callbackKind, callbackService, callbackModel,
            callbackFix, packetCallback, packetBody, serviceNetwork, serviceTask, trip, lat, lng;
    private final Method selected, identifier, waypointCount, lastWaypoint, waypointPoint, fixPoint;
    private volatile Ticket latest;

    TransitRerouteOwner(HostSymbols s, Predicate<String> issued) throws ReflectiveOperationException {
        this.issued = issued;
        wrapperType = s.type("xsj");
        callbackType = s.type("yam");
        trackerService = field(s, "yat", "d");
        trackerTrips = field(s, "yat", "m");
        callbackField = field(s, "xsj", "a");
        callbackKind = field(s, "yam", "$cid");
        callbackService = field(s, "yam", "d");
        callbackModel = field(s, "yam", "c");
        callbackFix = field(s, "yam", "a");
        packetCallback = field(s, "xsi", "c");
        packetBody = field(s, "xsi", "a");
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

    static TransitRerouteOwner install(HostHooks hooks, HostSymbols s, Predicate<String> issued)
            throws ReflectiveOperationException {
        TransitRerouteOwner owner = new TransitRerouteOwner(s, issued);
        hooks.add(s.declaredMethod(s.type("yat"), "x", s.type("apda"), s.type("chdp"), s.type("ajua")),
                "live-transit-events", chain -> {
            Object previous = owner.tracker.get();
            owner.tracker.set(chain.getThisObject());
            try {
                return chain.proceed();
            } finally {
                if (previous == null) owner.tracker.remove();
                else owner.tracker.set(previous);
            }
        });
        hooks.add(s.declaredMethod(s.type("caud"), "aq", s.type("xsi")), "live-transit-reroute", chain -> {
            Ticket ticket = owner.bind(owner.tracker.get(), chain.getThisObject(), chain.getArg(0));
            if (ticket == null) return chain.proceed();
            try {
                Object handle = chain.proceed();
                ticket.handle = new WeakReference<>(handle);
                return handle;
            } finally {
                ticket.sending = false;
            }
        });
        return owner;
    }

    synchronized Ticket bind(Object owner, Object network, Object packet) {
        if (owner == null) return null;
        try {
            Object wrapper = packetCallback.get(packet);
            if (!wrapperType.isInstance(wrapper)) return null;
            Object callback = callbackField.get(wrapper);
            // yam #0 is a trip update. Only yao.j constructs #1, for a route from the new position.
            if (!callbackType.isInstance(callback) || callbackKind.getInt(callback) != 1) return null;
            Object service = callbackService.get(callback), model = callbackModel.get(callback);
            if (trackerService.get(owner) != service || serviceNetwork.get(service) != network
                    || serviceTask.get(service) != null || !selected(owner, model)) return null;
            String id = (String) identifier.invoke(trip.get(model));
            if (NativeRouteResponse.navigationTripMode(id) != RoutePlan.Mode.TRANSIT || !issued.test(id)
                    || (int) waypointCount.invoke(model) != 2) return null;
            Object end = lastWaypoint.invoke(model);
            Coordinates start = coordinates(fixPoint.invoke(callbackFix.get(callback)));
            Coordinates goal = coordinates(waypointPoint.invoke(end));
            Ticket ticket = new Ticket(owner, service, model, end, packetBody.get(packet), id, start, goal);
            latest = ticket;
            if (Log.isLoggable("MapsBridgeRoute", Log.DEBUG)) Log.d("MapsBridgeRoute", "transit-reroute-envelope");
            return ticket;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError changed) {
            return null;
        }
    }

    private boolean selected(Object owner, Object model) throws ReflectiveOperationException {
        Object trips = trackerTrips.get(owner);
        return model != null && trips != null && selected.invoke(trips) == model;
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
            // caud.aq returns its handle just before yao.j stores it. Synchronous
            // dispatch inside the *same* tracker event may briefly see a null owner slot.
            return expected == null || (live != expected && !(live == null && tracker.get() == session));
        }

        @Override public void issued(String tripId, RoutePlan plan) { }
    }
}
