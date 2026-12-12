package cn.mapsbridge.hook;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

import dev.mapsbridge.core.Coordinates;

/** Keep a selected endpoint name on its own GetPlaceDetails response, before publication. */
final class ArrivalDetails {
    private final Predicate<String> issued;
    private final Function<Object, String> title;
    private final Class<?> callbackType;
    private final Field sink, subscriptions, roadKey, roadRoutes, source, element;
    private final Field transitListener, transitKey, transitRoutes;
    private final Field response, selection, restoredIndex, packet, stored, storedResponse, presence, choice;
    private final Method count, tripAt, tripId, destination, position, feature, featureText;
    private final Field lat, lng;
    private final Method success, point, identity, primary, copy, rename, build;
    private record Match(Object binding, Object snapshot, String trip, Coordinates location, String feature, String name) {}

    ArrivalDetails(HostSymbols s, Predicate<String> issued, Function<Object, String> title)
            throws ReflectiveOperationException {
        this.issued = issued;
        this.title = title;
        callbackType = s.type("asto");
        sink = s.field(s.type("bvzz"), "b");
        sink.setAccessible(true);
        subscriptions = HostSymbols.mutableField(s.type("ayej"), List.class);
        roadKey = s.field(s.type("aoeq"), "am");
        roadRoutes = s.field(s.type("aoeq"), "ak");
        source = s.field(s.type("cfts"), "r");
        element = s.field(s.type("cjbm"), "h");
        transitListener = HostSymbols.finalField(s.type("aavp"), Object.class);
        transitKey = s.field(s.type("ybr"), "ai");
        transitRoutes = s.field(s.type("ybr"), "e");
        Class<?> snapshot = s.type("yhs"), routes = s.type("yho"), saved = s.type("yla");
        response = s.field(snapshot, "a");
        selection = s.field(snapshot, "b");
        restoredIndex = s.field(snapshot, "k");
        destination = s.method(snapshot, "d");
        count = s.method(routes, "c");
        tripAt = s.method(routes, "x", int.class);
        tripId = s.method(s.type("crhu"), "M");
        packet = s.field(routes, "a");
        stored = s.declaredField(s.type("cbah"), "f");
        stored.setAccessible(true);
        storedResponse = s.field(saved, "d");
        presence = s.field(saved, "b");
        choice = s.field(saved, "h");
        Class<?> stop = s.type("yjm"), ll = s.type("bkas"), place = s.type("ooi"), builder = s.type("ool");
        position = s.method(stop, "m");
        feature = s.method(stop, "k");
        featureText = s.method(s.type("bkal"), "m");
        lat = s.field(ll, "a");
        lng = s.field(ll, "b");
        success = s.method(callbackType, "a", place);
        point = s.method(place, "u");
        identity = s.method(place, "t");
        primary = s.method(place, "bA");
        copy = s.method(place, "m");
        rename = s.method(builder, "P", String.class);
        build = s.method(builder, "a");
    }

    // asyb.h creates a fresh bvzz for this one handle, with a native decoder and
    // an asto result listener. Keep both the host manager and its cancellation key.
    void attach(Object transport, Object request, Object binding) {
        try {
            Object snapshot = snapshot(request, binding);
            String trip = selected(snapshot);
            if (trip == null) return;
            Object stop = destination.invoke(snapshot);
            if (stop == null) return;
            Object ll = position.invoke(stop);
            String name = title.apply(stop);
            if (ll == null || name == null) return;
            Match match = new Match(binding, snapshot, trip, coordinates(ll), id(feature.invoke(stop)), name);
            Object listener = sink.get(transport);
            if (!callbackType.isInstance(listener)) return;
            Object result = Proxy.newProxyInstance(callbackType.getClassLoader(), new Class<?>[]{callbackType},
                    (proxy, method, args) -> {
                        if (method.equals(success) && args[0] != null) {
                            try {
                                args[0] = corrected(match, request, args[0]);
                            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                                // Preserve the decoded response if its ownership can no longer be proven.
                            }
                        }
                        try {
                            return method.invoke(listener, args);
                        } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                    });
            sink.set(transport, result);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // An ordinary place request keeps its original listener.
        }
    }

    private Object snapshot(Object request, Object binding) throws ReflectiveOperationException {
        if (binding == null) return null;
        Object origin = source.get(request);
        // aoeq.j sets byhx.Ef on the destination lookup. Transit uses an
        // untagged request on its own binding. Reject ambiguous subscriptions.
        boolean road = origin != null && element.getInt(origin) == 0xecd4;
        if (!road && origin != null) return null;
        Object result = null;
        synchronized (binding) {
            List<?> listeners = (List<?>) subscriptions.get(binding);
            if (listeners == null) return null;
            for (Object listener : listeners) {
                Object current;
                if (road && roadKey.getDeclaringClass().isInstance(listener) && roadKey.get(listener) == binding) {
                    current = roadRoutes.get(listener);
                } else if (!road && transitListener.getDeclaringClass().isInstance(listener)) {
                    Object owner = transitListener.get(listener);
                    if (!transitKey.getDeclaringClass().isInstance(owner) || transitKey.get(owner) != binding) continue;
                    current = transitRoutes.get(owner);
                } else continue;
                if (result != null || current == null) return null;
                result = current;
            }
        }
        return result;
    }

    private String selected(Object snapshot) throws ReflectiveOperationException {
        if (snapshot == null) return null;
        Object routes = response.get(snapshot);
        if (routes == null || !(selection.get(snapshot) instanceof Map<?, ?> keys)) return null;
        int size = (int) count.invoke(routes);
        int index;
        if (keys.size() == 1 && keys.keySet().iterator().next() instanceof Integer chosen) {
            index = chosen;
        } else if (keys.isEmpty() && size == 1) {
            index = 0;
        } else if (keys.isEmpty()) {
            // yzq.F drops the presence bit. A default zero is not evidence of
            // selection. Check the actual saved response and its explicit index.
            Object saved = stored.get(null);
            if (saved == null || storedResponse.get(saved) != packet.get(routes) || (presence.getInt(saved) & 0x40) == 0)
                return null;
            index = choice.getInt(saved);
            if (index != restoredIndex.getInt(snapshot)) return null;
        } else return null;
        if (index < 0 || index >= size) return null;
        String id = (String) tripId.invoke(tripAt.invoke(routes, index));
        return NativeRouteResponse.navigationTripProvider(id) != null && issued.test(id) ? id : null;
    }

    private Object corrected(Match match, Object request, Object incoming) throws ReflectiveOperationException {
        Object ll = point.invoke(incoming);
        if (ll == null) return incoming;
        Coordinates actual = coordinates(ll);
        if (match.location.distanceMetersTo(actual) > 5) return incoming;
        String feature = id(identity.invoke(incoming));
        if (match.feature != null && feature != null && !match.feature.equalsIgnoreCase(feature)) return incoming;
        String label = (String) primary.invoke(incoming);
        if (!NativeRouteResponse.coordinateLabelFor(label, actual)
                && !NativeRouteResponse.coordinateLabelFor(label, match.location)) return incoming;
        if (snapshot(request, match.binding) != match.snapshot || !match.trip.equals(selected(match.snapshot))) return incoming;
        Object mutable = copy.invoke(incoming);
        rename.invoke(mutable, match.name);
        return build.invoke(mutable);
    }

    private Coordinates coordinates(Object value) throws IllegalAccessException {
        return Coordinates.wgs84(lat.getDouble(value), lng.getDouble(value));
    }

    private String id(Object value) throws ReflectiveOperationException {
        String text = value == null ? null : (String) featureText.invoke(value);
        return NativeRouteRequest.validFeature(text) ? text : null;
    }
}
