package com.ypemc.mapferry.hook;

import android.util.Log;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import com.ypemc.mapferry.ipc.PlaceAliasStore;
import com.ypemc.mapferry.core.Coordinates;
import io.github.libxposed.api.XposedModule;

/** Matches the host writer's input to the serialized destination on an allowed public drive. */
final class NamedRequestObservation {
    private static volatile NamedRequestObservation installed;
    private final Field body, points, latitude, longitude;
    private final Method position, title, label;
    private final List<Binding> bindings = new ArrayList<>();
    private record Binding(WeakReference<Object> encoded, WeakReference<Object> input, String expected, String categories) {}
    record Capture(String expected, String categories) {}

    private NamedRequestObservation(HostSymbols symbols) throws ReflectiveOperationException {
        Class<?> waypoint = symbols.type("yjm"), geographic = symbols.type("bkas");
        position = symbols.method(waypoint, "m");
        title = symbols.method(waypoint, "C");
        label = symbols.method(waypoint, "B");
        latitude = symbols.field(geographic, "a");
        longitude = symbols.field(geographic, "b");
        body = symbols.field(symbols.type("cqzl"), "c");
        points = symbols.field(symbols.type("cqzd"), "e");
    }

    static void install(XposedModule owner, HostSymbols symbols) {
        HostHooks hooks = new HostHooks(owner);
        try {
            NamedRequestObservation probe = new NamedRequestObservation(symbols);
            Method writer = symbols.method(symbols.type("bgxn"), "av", symbols.type("yjm"), boolean.class);
            hooks.add(writer, "named-public-waypoint-writer", chain -> {
                Object encoded = chain.proceed();
                if (enabled() && encoded != null) {
                    try { probe.remember(encoded, chain.getArg(0)); }
                    catch (Exception | LinkageError ignored) { }
                }
                return encoded;
            });
            hooks.activate();
            installed = probe;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            hooks.discard();
            Log.w("MapsBridgeArrival", "named-request-writer-unavailable");
        }
    }

    private static boolean enabled() { return Log.isLoggable("MapsBridgeArrival", Log.DEBUG); }

    private synchronized void remember(Object encoded, Object input) throws Exception {
        Object coords = position.invoke(input);
        String expected = coords == null ? null
                : NamedObservation.goal(Coordinates.wgs84(latitude.getDouble(coords), longitude.getDouble(coords)));
        // A selected place can have no position until its packet is resolved. Defer
        // reading its labels unless the exact object becomes a public test destination.
        String categories = expected == null ? null : writerFields(encoded, input, expected);
        bindings.removeIf(binding -> binding.encoded.get() == null || binding.encoded.get() == encoded);
        if (bindings.size() >= 64) bindings.remove(0);
        bindings.add(new Binding(new WeakReference<>(encoded), new WeakReference<>(input), expected, categories));
    }

    private String writerFields(Object encoded, Object input, String expected) throws Exception {
        return labels(input, expected)
                + " writer1=" + NamedObservation.kind(NamedObservation.waypoint(encoded, 1), expected)
                + " writer4=" + NamedObservation.kind(NamedObservation.waypoint(encoded, 4), expected);
    }

    private String labels(Object waypoint, String expected) throws Exception {
        return "C=" + NamedObservation.kind(title.invoke(waypoint), expected)
                + " B=" + NamedObservation.kind(label.invoke(waypoint), expected);
    }

    private synchronized String selected(Object payload, String expected) throws Exception {
        Object directions = body.get(payload);
        if (directions == null) return "unbound";
        List<?> route = (List<?>) points.get(directions);
        if (route.size() == 2) {
            Object destination = route.get(1);
            for (Binding binding : bindings) {
                if (binding.encoded.get() != destination) continue;
                if (expected.equals(binding.expected)) return binding.categories;
                Object input = binding.input.get();
                return input == null ? "released" : writerFields(destination, input, expected);
            }
        }
        return "unbound";
    }

    static Capture capture(Object payload, NativeRouteRequest request, NativeRouteTransport.RerouteTicket ticket) {
        if (!enabled() || request.destination == null) return null;
        try {
            String expected = NamedObservation.goal(request.destination);
            if (expected == null) return null;
            NamedRequestObservation probe = installed;
            String selected = probe == null ? "unavailable" : probe.selected(payload, expected);
            Object active = ticket == null ? null : ticket.activeDestinationWaypoint();
            String activeKind = active == null || probe == null ? "unavailable" : probe.labels(active, expected);
            return new Capture(expected, "selected=" + selected + " active=" + activeKind
                    + " raw=" + wire(request, expected));
        } catch (Exception | LinkageError unavailable) { return null; }
    }

    static String wire(NativeRouteRequest request, String expected) {
        try {
            String feature = NativeRouteRequest.waypointFeature(request.destinationWaypoint);
            String identity = "absent";
            if (feature != null) {
                long high = Long.parseUnsignedLong(feature.substring(2, feature.indexOf(':')), 16);
                identity = PlaceAliasStore.hasAliasPrefix(high) ? "alias" : "other";
            }
            return NamedObservation.kind(NativeRouteRequest.waypointText(request.destinationWaypoint, 1), expected)
                    + "/" + NamedObservation.kind(NativeRouteRequest.waypointText(request.destinationWaypoint, 4), expected)
                    + "/" + identity;
        } catch (Exception | LinkageError ignored) { return "unavailable"; }
    }

    static void publish(Capture sample, String restored, NativeRouteRequest request,
                        NativeRouteTransport.RerouteTicket ticket, String aliasName) {
        if (sample == null || !enabled()) return;
        try {
            if (ticket == null ? !NamedObservation.start(request.origin, request.destination)
                    : !NamedObservation.reroute(request.origin, request.destination)) return;
            NamedObservation.emit("public-name-request stage=" + (ticket == null ? "initial" : "reroute")
                    + " " + sample.categories + " restored=" + restored
                    + " localAlias=" + NamedObservation.kind(aliasName, sample.expected)
                    + " final=" + wire(request, sample.expected));
        } catch (Exception | LinkageError ignored) { }
    }
}
