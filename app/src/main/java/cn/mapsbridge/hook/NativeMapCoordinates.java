package cn.mapsbridge.hook;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;

import dev.mapsbridge.core.Coordinates;

/** Selects the display coordinates of verified mainland provider results on Maps 26.49. */
final class NativeMapCoordinates {
    private static final String TAG = "MapsBridgeQuery";
    private final Map<Activity, Boolean> roadMaps = new WeakHashMap<>();
    private volatile WeakReference<Activity> alreadyResumed = new WeakReference<>(null);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Consumer<Activity> redraw;
    private final Method resume, pause, changed, activeLayers, current, mapView;
    private final Field holder, activity, source, controller, latitude, longitude;
    private final Constructor<?> point;
    private final Object satellite, terrain, unknown;

    private NativeMapCoordinates(HostSymbols symbols, Consumer<Activity> redraw)
            throws ReflectiveOperationException {
        this.redraw = redraw;
        Class<?> layers = symbols.type("ajnt");
        Class<?> updates = symbols.type("ajns");
        resume = symbols.method(layers, "mV");
        pause = symbols.method(layers, "c");
        changed = symbols.method(updates, "a", Set.class, Set.class, boolean.class);
        controller = symbols.declaredField(updates, "a");
        controller.setAccessible(true);
        source = symbols.field(layers, "f");
        activeLayers = symbols.method(symbols.type("ajny"), "b");
        current = symbols.method(symbols.type("bntn"), "c");
        holder = symbols.declaredField(layers, "z");
        holder.setAccessible(true);
        activity = symbols.field(symbols.type("ouj"), "a");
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

    static NativeMapCoordinates install(HostHooks hooks, HostSymbols symbols, Consumer<Activity> redraw)
            throws ReflectiveOperationException {
        NativeMapCoordinates geometry = new NativeMapCoordinates(symbols, redraw);
        hooks.add(geometry.resume, "place-map-coordinates-resume", chain -> {
            Object result = chain.proceed();
            try {
                Object layers = chain.getThisObject();
                Object state = geometry.activeLayers.invoke(geometry.source.get(layers));
                geometry.record(geometry.owner(layers), (Set<?>) geometry.current.invoke(state), true);
            } catch (ReflectiveOperationException | RuntimeException incompatible) {
                // An unrecognized map instance keeps geographic coordinates.
            }
            return result;
        });
        hooks.add(geometry.changed, "place-map-coordinates-change", chain -> {
            Object result = chain.proceed();
            try {
                // ajns receives both the changed layers and the complete new active set.
                geometry.record(geometry.owner(geometry.controller.get(chain.getThisObject())),
                        (Set<?>) chain.getArg(1), false);
            } catch (ReflectiveOperationException | RuntimeException incompatible) {
                // This is an observer. A failed lookup must not interrupt a layer change.
            }
            return result;
        });
        hooks.add(geometry.pause, "place-map-coordinates-pause", chain -> {
            try {
                synchronized (geometry.roadMaps) {
                    Activity owner = geometry.owner(chain.getThisObject());
                    geometry.roadMaps.remove(owner);
                    if (geometry.alreadyResumed.get() == owner) geometry.alreadyResumed.clear();
                }
            } catch (ReflectiveOperationException | RuntimeException incompatible) {
                // A released activity is also weakly held by the map.
            }
            return chain.proceed();
        });
        return geometry;
    }

    private Activity owner(Object layers) throws IllegalAccessException {
        return (Activity) activity.get(holder.get(layers));
    }

    private void record(Activity owner, Set<?> layers, boolean resumed) {
        boolean road = !layers.contains(satellite) && !layers.contains(terrain) && !layers.contains(unknown);
        synchronized (roadMaps) {
            if (!resumed && !roadMaps.containsKey(owner) && alreadyResumed.get() != owner) return;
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

    void attachedAfterResume(Activity owner) {
        synchronized (roadMaps) {
            if (!roadMaps.containsKey(owner)) alreadyResumed = new WeakReference<>(owner);
        }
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
