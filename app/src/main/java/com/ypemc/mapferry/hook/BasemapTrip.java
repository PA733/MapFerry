package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.function.Predicate;

import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/**
 * Reads the visible dashboard on map requests and lifecycle changes.
 * A preview, an unrelated Google trip and a previously displayed route cannot
 * keep a different provider active. No additional navigation method is intercepted.
 */
final class BasemapTrip {
    private final Method top, progress, added, lifecycle, subscribe, unsubscribe;
    private final Field model, choice, liveTrips;
    private final Method itinerary, selected, following;
    private final Class<?> arrival, transit, observer;
    private final Object destroyed;
    private final Runnable refresh;
    private final GuidanceRaster raster;
    private final DashboardTrips trips;
    private String confirmed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable release = this::releaseIfUnused;
    private boolean guiding;
    private boolean releasing;
    private WeakReference<Object> attached = new WeakReference<>(null);
    private Object listener;
    private Provider provider;
    private RoutePlan.Mode mode;

    BasemapTrip(HostSymbols symbols, Runnable refresh) throws ReflectiveOperationException {
        top = symbols.method(symbols.type("oaf"), "S");
        Class<?> pane = symbols.type("ai");
        added = symbols.method(pane, "az");
        lifecycle = symbols.method(pane, "T");
        Class<?> registry = symbols.type("gmt"), callback = symbols.type("gna");
        subscribe = symbols.method(registry, "c", callback);
        unsubscribe = symbols.method(registry, "d", callback);
        observer = symbols.type("gmz");
        destroyed = symbols.enumValue("gmr", "ON_DESTROY");
        progress = symbols.method(symbols.type("aorb"), "aQ");
        model = symbols.field(symbols.type("bmdm"), "b");
        choice = symbols.field(symbols.type("yij"), "ac");
        Class<?> directions = symbols.type("wez");
        liveTrips = symbols.field(directions, "ay");
        itinerary = symbols.method(directions, "r");
        selected = symbols.method(symbols.type("xaa"), "x");
        following = symbols.method(symbols.type("xus"), "A", symbols.type("crhu"));
        arrival = symbols.type("aoeq");
        transit = symbols.type("ybr");
        trips = new DashboardTrips(symbols);
        raster = new GuidanceRaster(symbols);
        this.refresh = refresh;
    }

    void observe(Activity owner, Predicate<String> issued) {
        if (owner == null) return;
        try {
            Object pane = top.invoke(owner);
            boolean guidance = progress.getDeclaringClass().isInstance(pane);
            boolean arrivalPane = arrival.isInstance(pane) || transit.isInstance(pane);
            String id = null;
            if (!guidance && !arrivalPane) {
                id = trips.id(followingTrip(pane));
                if (NativeRouteResponse.navigationTripMode(id) != RoutePlan.Mode.TRANSIT) {
                    boolean wasFollowing = provider != null;
                    clear();
                    if (wasFollowing) refresh.run();
                    return;
                }
            }
            if (!(Boolean) added.invoke(pane)) {
                clear();
                return;
            }
            if (attached.get() != pane) watch(pane);
            guiding = guidance || arrivalPane;
            if (guidance) {
                Object current = progress.invoke(pane);
                Object route = current == null ? null : model.get(current);
                if (route == null) return;
                id = trips.id(choice.get(route));
            } else if (arrivalPane) {
                id = trips.dashboardTrip(pane);
                if (id == null) return;
            }
            // The settings observer retires the old transport. Permit a handoff
            // to the arrival pane only for the exact previously confirmed trip.
            if (id == null || (!id.equals(confirmed) && (issued == null || !issued.test(id)))) {
                revoke();
                return;
            }
            confirmed = id;
            provider = NativeRouteResponse.navigationTripProvider(id);
            mode = NativeRouteResponse.navigationTripMode(id);
            releasing = false;
            main.removeCallbacks(release);
            if (!guiding) raster.close();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            clear();
        }
    }

    // A transit preview and active Live Trips share the same pane. xus.A checks
    // its selected itinerary against the trip actually tracked by the live model.
    private Object followingTrip(Object pane) throws ReflectiveOperationException {
        if (!liveTrips.getDeclaringClass().isInstance(pane)) return null;
        Object group = itinerary.invoke(pane);
        Object trip = group == null ? null : selected.invoke(group);
        Object tracker = liveTrips.get(pane);
        return trip != null && tracker != null && (Boolean) following.invoke(tracker, trip) ? trip : null;
    }

    boolean visible() {
        return attached.get() != null;
    }

    RoutePlan.Mode mode() { return mode; }

    Provider provider() { return provider; }

    void showRaster(Activity owner, NativeResultPins pins) {
        if (guiding && provider != null && visible() && pins.usesRoadCoordinates(owner)) {
            raster.attach(owner, pins.layerController(owner));
        }
    }

    void revoke() {
        confirmed = null;
        releasing = false;
        main.removeCallbacks(release);
        raster.close();
        mode = null;
        provider = null;
    }

    // aorb is the current headless fragment: its View is null even when the
    // native guidance surface is visible. Follow the fragment's own lifecycle.
    private void watch(Object pane) throws ReflectiveOperationException {
        clear();
        attached = new WeakReference<>(pane);
        listener = Proxy.newProxyInstance(observer.getClassLoader(), new Class<?>[]{observer},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "equals": return proxy == args[0];
                        case "hashCode": return System.identityHashCode(proxy);
                        case "toString": return "Guidance map lifecycle";
                        default:
                            if (listener == proxy && args != null && args.length == 2
                                    && args[0] == attached.get() && args[1] == destroyed) {
                                clear();
                                refresh.run();
                            }
                            return null;
                    }
                });
        subscribe.invoke(lifecycle.invoke(pane), listener);
    }

    private void clear() {
        Object previous = attached.get();
        Object old = listener;
        listener = null;
        attached.clear();
        guiding = false;
        provider = null;
        mode = null;
        // The native map outlives aorb. aoeq can take over the same surface for
        // arrival without issuing another Paint request. Keep our one handle
        // through the transition while checking the new pane independently.
        if ((raster.attached() || confirmed != null) && !releasing) {
            releasing = true;
            main.postDelayed(release, 900);
        }
        if (previous != null && old != null) {
            try {
                unsubscribe.invoke(lifecycle.invoke(previous), old);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError disposed) {
                // A destroyed fragment no longer dispatches events.
            }
        }
    }

    private void releaseIfUnused() {
        releasing = false;
        if (!visible() || provider == null) revoke();
    }
}
