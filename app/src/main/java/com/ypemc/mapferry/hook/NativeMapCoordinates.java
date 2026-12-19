package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

import com.ypemc.mapferry.core.Coordinates;

/** Selects the display coordinates of verified mainland provider results. */
final class NativeMapCoordinates {
    private static final String TAG = "MapsBridgeQuery";
    private final Map<Activity, Boolean> roadMaps = new WeakHashMap<>();
    private volatile WeakReference<Activity> alreadyResumed = new WeakReference<>(null);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Consumer<Activity> redraw;
    private final Method activeLayers, current, subscribe, unsubscribe, mapView;
    private final HostSymbols symbols;
    private final Field registry, controllers, source, latitude, longitude;
    private final Class<?> observer;
    private final Map<Activity, Subscription> subscriptions = new WeakHashMap<>();
    private record Subscription(Object state, Object listener, WeakReference<Object> controller) {}
    private record MapType(int task, Object layer, long expires) {}
    private MapType restore;
    private final Constructor<?> point;
    private final Object satellite, terrain, unknown;

    NativeMapCoordinates(HostSymbols symbols, Consumer<Activity> redraw)
            throws ReflectiveOperationException {
        this.redraw = redraw;
        this.symbols = symbols;
        Class<?> layers = symbols.type("ajnt");
        Class<?> directory = symbols.type("ajjd");
        registry = HostSymbols.mutableField(symbols.type("myb"), directory);
        controllers = HostSymbols.finalField(directory, ConcurrentMap.class);
        source = symbols.field(layers, "f");
        activeLayers = symbols.method(symbols.type("ajny"), "b");
        Class<?> state = symbols.type("bntn");
        current = symbols.method(state, "c");
        observer = symbols.type("bntu");
        subscribe = symbols.method(state, "d", observer, Executor.class);
        unsubscribe = symbols.method(state, "h", observer);
        if (!observer.isInterface() || activeLayers.getReturnType() != state) throw new NoSuchMethodException("Map layer state");
        Class<?> layerKind = symbols.type("ajnv");
        satellite = symbols.field(layerKind, "d").get(null);
        terrain = symbols.field(layerKind, "e").get(null);
        unknown = symbols.field(layerKind, "k").get(null);
        mapView = symbols.method(symbols.type("bkhv"), "b");
        Class<?> coordinates = symbols.type("bkas");
        latitude = symbols.field(coordinates, "a");
        longitude = symbols.field(coordinates, "b");
        point = symbols.constructor(coordinates, double.class, double.class);
    }

    // The activity already publishes instantiated controllers. Read this map only:
    // asking its factory to create the layers controller would change Maps' startup.
    void resume(Activity owner) {
        alreadyResumed = new WeakReference<>(owner);
        attach(alreadyResumed, 0);
    }

    private void attach(WeakReference<Activity> resumed, int attempt) {
        Activity owner = resumed.get();
        if (owner == null || resumed != alreadyResumed) return;
        try {
            Object directory = registry.get(owner);
            if (directory != null) {
                Object layers = null;
                for (Object item : ((Map<?, ?>) controllers.get(directory)).values()) {
                    if (!source.getDeclaringClass().isInstance(item)) continue;
                    if (layers != null && layers != item) return;
                    layers = item;
                }
                if (layers != null) {
                    Object state = activeLayers.invoke(source.get(layers));
                    if (state != null) {
                        observe(owner, state, layers);
                        return;
                    }
                }
            }
            // onActivityResumed can run inside the host's super.onResume(). Bound
            // retries to the same foreground activity and a single startup interval.
            if (attempt < 5) main.postDelayed(() -> attach(resumed, attempt + 1), 50L << attempt);
            else Log.w(TAG, "Map layer controller unavailable");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            Log.w(TAG, "Map layer state unavailable");
        }
    }

    // Subscribe to the existing observable set instead of intercepting each controller
    // change and pause. The layer owner and callbacks run on the main looper.
    private void observe(Activity owner, Object state, Object layers) throws ReflectiveOperationException {
        if (owner == null || state == null) return;
        Subscription previous = subscriptions.get(owner);
        if (previous != null && previous.state == state) {
            read(owner, state);
            return;
        }
        pause(owner);
        WeakReference<Activity> ref = new WeakReference<>(owner);
        Object listener = Proxy.newProxyInstance(observer.getClassLoader(), new Class<?>[]{observer},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "equals": return proxy == args[0];
                        case "hashCode": return System.identityHashCode(proxy);
                        case "toString": return "Place map layer observer";
                        default:
                            Activity live = ref.get();
                            Subscription active = subscriptions.get(live);
                            if (live != null && active != null && active.listener == proxy) {
                                try { read(live, active.state); }
                                catch (ReflectiveOperationException | RuntimeException unavailable) {
                                    Log.w(TAG, "Could not read the active map layers");
                                }
                            }
                            return null;
                    }
                });
        read(owner, state);
        subscribe.invoke(state, listener, (Executor) main::post);
        Subscription attached = new Subscription(state, listener, new WeakReference<>(layers));
        subscriptions.put(owner, attached);
        MapType saved = restore;
        restore = null;
        if (saved != null && saved.task == owner.getTaskId()) {
            main.postDelayed(() -> restoreType(owner, attached, saved), 480);
        }
    }

    // Only the verified GeoXP integration calls this immediately before a map
    // refresh. A fresh MapsActivity can drop the user's satellite selection.
    void rememberType(Activity owner) {
        restore = null;
        Subscription active = subscriptions.get(owner);
        if (active == null) return;
        try {
            Set<?> layers = (Set<?>) current.invoke(active.state);
            if (layers.contains(unknown)) return;
            Object layer = layers.contains(satellite) ? satellite : layers.contains(terrain) ? terrain : null;
            restore = new MapType(owner.getTaskId(), layer, SystemClock.uptimeMillis() + 5000);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            // Maps can still restore its own view state.
        }
    }

    Object layerController(Activity owner) {
        Subscription active = subscriptions.get(owner);
        return active == null ? null : active.controller.get();
    }

    private void restoreType(Activity owner, Subscription active, MapType saved) {
        if (subscriptions.get(owner) != active || SystemClock.uptimeMillis() > saved.expires) return;
        try {
            Object controller = active.controller.get();
            if (controller == null) return;
            Set<?> layers = (Set<?>) current.invoke(active.state);
            if (layers.contains(unknown)) return;
            Object actual = layers.contains(satellite) ? satellite : layers.contains(terrain) ? terrain : null;
            if (actual == saved.layer || actual != null && saved.layer != null) return;
            // 26.48 predates the service bindings and shares the reference name.
            // The other overload with this shape also changes user preferences.
            Class<?> layersType = source.getDeclaringClass(), kind = satellite.getClass();
            Method applyLayer = symbols.hasMappedMethod(layersType, "e", kind, boolean.class)
                    ? symbols.method(layersType, "e", kind, boolean.class)
                    : layersType.getMethod("e", kind, boolean.class);
            if (applyLayer.getReturnType() != void.class) return;
            applyLayer.invoke(controller, saved.layer == null ? actual : saved.layer, saved.layer != null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            Log.w(TAG, "Map type restoration unavailable");
        }
    }

    void pause(Activity owner) {
        Subscription old = subscriptions.remove(owner);
        if (old != null) {
            try { unsubscribe.invoke(old.state, old.listener); }
            catch (ReflectiveOperationException | RuntimeException unavailable) {
                // The detached listener holds only a weak activity reference.
            }
        }
        synchronized (roadMaps) {
            roadMaps.remove(owner);
            if (alreadyResumed.get() == owner) alreadyResumed.clear();
        }
    }

    private void read(Activity owner, Object state) throws ReflectiveOperationException {
        Set<?> layers = (Set<?>) current.invoke(state);
        boolean road = !layers.contains(satellite) && !layers.contains(terrain) && !layers.contains(unknown);
        synchronized (roadMaps) {
            if (alreadyResumed.get() == owner) alreadyResumed.clear();
            if (Boolean.valueOf(road).equals(roadMaps.put(owner, road))) return;
        }
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "provider-map-road=" + road);
        main.post(() -> {
            synchronized (roadMaps) {
                if (!Boolean.valueOf(road).equals(roadMaps.get(owner))) return;
            }
            if (!owner.isDestroyed() && !owner.isFinishing()) redraw.accept(owner);
        });
    }

    boolean awaitingMapMode(Activity owner) {
        return owner != null && owner == alreadyResumed.get();
    }

    boolean awaitingMapMode(Object map) {
        Activity owner = alreadyResumed.get();
        return owner != null && belongsTo(map, owner);
    }

    boolean usesRoadCoordinates(Activity owner) {
        synchronized (roadMaps) {
            return Boolean.TRUE.equals(roadMaps.get(owner));
        }
    }

    boolean usesRoadCoordinates(Object map) {
        synchronized (roadMaps) {
            for (Map.Entry<Activity, Boolean> entry : roadMaps.entrySet()) {
                if (entry.getValue() && belongsTo(map, entry.getKey())) return true;
            }
        }
        return false;
    }

    boolean belongsTo(Object map, Activity owner) {
        try {
            View view = (View) mapView.invoke(map);
            return view != null && view.getRootView() == owner.getWindow().peekDecorView();
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        }
    }

    // Input rows have already passed the provider's mainland administrative-code filter.
    static Coordinates displayPoint(boolean road, double latitude, double longitude) {
        Coordinates wgs = Coordinates.wgs84(latitude, longitude);
        return road ? wgs.toGcj02() : wgs;
    }

    Object forMarker(Object wgs, boolean road) {
        if (!road || wgs == null) return wgs;
        try {
            Coordinates gcj = displayPoint(true, latitude.getDouble(wgs), longitude.getDouble(wgs));
            return point.newInstance(gcj.latitude, gcj.longitude);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return wgs;
        }
    }
}
