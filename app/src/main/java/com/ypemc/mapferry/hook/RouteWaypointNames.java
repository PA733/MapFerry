package com.ypemc.mapferry.hook;

import android.content.res.Resources;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.ypemc.mapferry.core.Coordinates;

/** Bind online requests to selected waypoints and control reuse of speculative responses. */
final class RouteWaypointNames {
    private static final int POINT_ON_MAP = 0x7f14091c; // DA_POINT_ON_MAP in Maps 26.49.
    private final Supplier<String> pointOnMap;
    private final Method title, label, feature, featureText, position, current;
    private final Field owner, online, service, request, selection, waypoints, latitude, longitude;
    private final Method serialize;
    private final Field detail;
    private final Object mixed, summary;
    record Selection(Object destination, Consumer<Object> afterSend) {}

    RouteWaypointNames(HostSymbols symbols, Resources resources) throws ReflectiveOperationException {
        this(symbols, () -> resources.getString(POINT_ON_MAP));
    }

    RouteWaypointNames(HostSymbols symbols, Supplier<String> pointOnMap) throws ReflectiveOperationException {
        this.pointOnMap = pointOnMap;
        Class<?> waypoint = symbols.type("yjm");
        title = symbols.method(waypoint, "C");
        label = symbols.method(waypoint, "B");
        feature = symbols.method(waypoint, "k");
        featureText = symbols.method(symbols.type("bkal"), "m");
        position = symbols.method(waypoint, "m");
        latitude = symbols.field(symbols.type("bkas"), "a");
        longitude = symbols.field(symbols.type("bkas"), "b");
        Class<?> fetcher = symbols.type("wdt"), snapshot = symbols.type("wdw");
        owner = HostSymbols.finalField(symbols.type("wds"), Object.class);
        online = symbols.declaredField(fetcher, "D");
        service = HostSymbols.finalField(fetcher, symbols.type("caud"));
        current = symbols.method(fetcher, "b");
        request = HostSymbols.finalField(snapshot, symbols.type("cqzl"));
        selection = HostSymbols.finalField(snapshot, symbols.type("ykg"));
        waypoints = symbols.field(symbols.type("ykg"), "j");
        serialize = symbols.method(symbols.type("cnrh"), "toByteArray");
        detail = HostSymbols.finalField(symbols.type("ykg"), symbols.type("cjqq"));
        mixed = symbols.enumValue("cjqq", "MIXED");
        summary = symbols.enumValue("cjqq", "SUMMARY");
        online.setAccessible(true);
        if (current.getReturnType() != snapshot || !List.class.isAssignableFrom(waypoints.getType())) {
            throw new NoSuchFieldException("Directions request state");
        }
    }

    Selection observe(Object network, Object subscriber, Object packet, Supplier<Coordinates> cachedFix)
            throws ReflectiveOperationException {
        if (packet == null || !owner.getDeclaringClass().isInstance(subscriber)) return null;
        Object fetcher = owner.get(subscriber);
        // wdt.o publishes the packet in its current state before sending via wdt.D.
        // Other callbacks share the same synthetic class, including the offline arm.
        if (!online.getDeclaringClass().isInstance(fetcher) || !Thread.holdsLock(fetcher)
                || online.get(fetcher) != subscriber || service.get(fetcher) != network) return null;
        Object state = current.invoke(fetcher);
        if (state == null || request.get(state) != packet) return null;
        Object model = selection.get(state);
        if (model == null) return null;
        List<?> points = (List<?>) waypoints.get(model);
        if (points == null || points.size() != 2 || !position.getDeclaringClass().isInstance(points.get(1))) return null;
        if (detail.get(model) == mixed) {
            NativeRouteRequest prefetch = NativeRouteRequest.placePrefetch((byte[]) serialize.invoke(packet));
            if (prefetch != null) {
                Object ll = position.invoke(points.get(1));
                if (ll == null) return null;
                Coordinates selected = Coordinates.wgs84(latitude.getDouble(ll), longitude.getDouble(ll));
                if (!prefetch.matchesPrefetch(cachedFix.get(), selected)) return null;
                return new Selection(points.get(1), handle -> {
                    if (handle == null || !Thread.holdsLock(fetcher)) return;
                    try {
                        // aveb.d reads wdw.d() from the fetcher's request, independently
                        // of each returned trip's detail level. Keep the original token,
                        // payload and response. Change just this fetch's reuse level.
                        Object latest = current.invoke(fetcher);
                        if (latest != null && request.get(latest) == packet && selection.get(latest) == model
                                && detail.get(model) == mixed && prefetch.matchesPrefetch(cachedFix.get(), selected)) {
                            detail.set(model, summary);
                            if (Log.isLoggable("MapsBridgeRoute", Log.DEBUG) && detail.get(model) == summary) {
                                Log.d("MapsBridgeRoute", "place-prefetch-summary");
                            }
                        }
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError changed) {
                        // Preserve Maps' normal cache decision if the state changed.
                    }
                });
            }
        }
        return new Selection(points.get(1), null);
    }

    String selectedTitle(Object selected, Coordinates goal, String requestFeature) throws ReflectiveOperationException {
        if (selected == null || goal == null) return null;
        Object ll = position.invoke(selected);
        if (ll == null) {
            if (requestFeature == null) return null;
        } else {
            Coordinates point = Coordinates.wgs84(latitude.getDouble(ll), longitude.getDouble(ll));
            if (goal.distanceMetersTo(point) > 5) return null;
        }
        return activeTitle(selected, requestFeature);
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
