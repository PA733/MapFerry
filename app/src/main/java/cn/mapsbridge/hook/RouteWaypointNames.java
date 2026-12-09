package cn.mapsbridge.hook;

import android.content.res.Resources;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Retains omitted display titles for the exact waypoint objects Maps put in a route request. */
final class RouteWaypointNames {
    private static final int POINT_ON_MAP = 0x7f14091c; // DA_POINT_ON_MAP in Maps 26.49.
    private final Supplier<String> pointOnMap;
    private final Method title, label, feature, featureText;
    private final Field body, waypoints;
    private record Binding(WeakReference<Object> encoded, String title) {}
    private final List<Binding> bindings = new ArrayList<>();

    RouteWaypointNames(HostSymbols symbols, Resources resources) throws ReflectiveOperationException {
        this(symbols, () -> resources.getString(POINT_ON_MAP));
    }

    private RouteWaypointNames(HostSymbols symbols, Supplier<String> pointOnMap) throws ReflectiveOperationException {
        this.pointOnMap = pointOnMap;
        Class<?> waypoint = symbols.type("yjm");
        title = symbols.method(waypoint, "C");
        label = symbols.method(waypoint, "B");
        feature = symbols.method(waypoint, "k");
        featureText = symbols.method(symbols.type("bkal"), "m");
        body = symbols.field(symbols.type("cqzl"), "c");
        waypoints = symbols.field(symbols.type("cqzd"), "e");
    }

    static RouteWaypointNames install(HostHooks hooks, HostSymbols symbols, Resources resources, BooleanSupplier enabled)
            throws ReflectiveOperationException {
        return install(hooks, symbols, () -> resources.getString(POINT_ON_MAP), enabled);
    }

    static RouteWaypointNames install(HostHooks hooks, HostSymbols symbols, Supplier<String> pointOnMap,
                                      BooleanSupplier enabled) throws ReflectiveOperationException {
        RouteWaypointNames names = new RouteWaypointNames(symbols, pointOnMap);
        Method writer = symbols.method(symbols.type("bgxn"), "av", symbols.type("yjm"), boolean.class);
        hooks.add(writer, "route-waypoint-name", chain -> {
            Object encoded = chain.proceed();
            if (encoded != null && enabled.getAsBoolean()) {
                try {
                    String title = names.waypointTitle(chain.getArg(0));
                    if (title != null) names.remember(encoded, title);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                    // The original waypoint is still usable without the optional title.
                }
            }
            return encoded;
        });
        return names;
    }

    private synchronized void remember(Object encoded, String title) {
        bindings.removeIf(binding -> binding.encoded.get() == null);
        if (bindings.size() >= 128) bindings.remove(0);
        bindings.add(new Binding(new WeakReference<>(encoded), title));
    }

    synchronized void clear() {
        bindings.clear();
    }

    synchronized String selectedTitle(Object packet) throws IllegalAccessException {
        Object directions = body.get(packet);
        if (directions == null) return null;
        List<?> points = (List<?>) waypoints.get(directions);
        if (points.size() != 2) return null;
        Object end = points.get(1);
        for (int i = bindings.size() - 1; i >= 0; i--) {
            Binding binding = bindings.get(i);
            if (binding.encoded.get() == end) return binding.title;
        }
        return null;
    }

    /** The active model can keep the original title even if the new request only contains coordinates. */
    String activeTitle(Object active, String requestFeature) throws ReflectiveOperationException {
        if (active == null) return null;
        if (requestFeature != null) {
            Object id = feature.invoke(active);
            if (id == null || !requestFeature.equalsIgnoreCase((String) featureText.invoke(id))) return null;
        }
        return waypointTitle(active);
    }

    private String waypointTitle(Object waypoint) throws ReflectiveOperationException {
        String name = NativeRouteRequest.displayName((String) title.invoke(waypoint));
        String fallback = NativeRouteRequest.displayName((String) label.invoke(waypoint));
        if (name == null) name = fallback;
        if (name == null || !name.equals(pointOnMap.get())) return name;
        if (fallback != null && !fallback.equals(name)) return fallback;
        Object id = feature.invoke(waypoint);
        return id != null && NativeRouteRequest.validFeature((String) featureText.invoke(id)) ? name : null;
    }

    boolean syntheticTitle(String text, byte[] encoded) {
        return text != null && text.equals(pointOnMap.get()) && NativeRouteRequest.waypointFeature(encoded) == null;
    }
}
