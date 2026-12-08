package cn.mapsbridge.hook;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;

import dev.mapsbridge.core.Coordinates;
import io.github.libxposed.api.XposedModule;

/** Selects the display coordinates of verified mainland provider results on Maps 26.49. */
final class NativeMapCoordinates {
    private static final String TAG = "MapsBridgeQuery";
    private final Map<Activity, Boolean> roadMaps = new WeakHashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Consumer<Activity> redraw;
    private final Method resume, pause, changed, activeLayers, current, mapView;
    private final Field holder, activity, source, controller, latitude, longitude;
    private final Constructor<?> point;
    private final Object satellite, terrain, unknown;

    private NativeMapCoordinates(ClassLoader loader, Consumer<Activity> redraw)
            throws ReflectiveOperationException {
        this.redraw = redraw;
        Class<?> layers = loader.loadClass("ajnt");
        Class<?> updates = loader.loadClass("ajns");
        resume = layers.getMethod("mV");
        pause = layers.getMethod("c");
        changed = updates.getMethod("a", Set.class, Set.class, boolean.class);
        controller = updates.getDeclaredField("a");
        controller.setAccessible(true);
        source = layers.getField("f");
        activeLayers = loader.loadClass("ajny").getMethod("b");
        current = loader.loadClass("bntn").getMethod("c");
        holder = layers.getDeclaredField("z");
        holder.setAccessible(true);
        activity = loader.loadClass("ouj").getField("a");
        Class<?> layerKind = loader.loadClass("ajnv");
        satellite = layerKind.getField("d").get(null);
        terrain = layerKind.getField("e").get(null);
        unknown = layerKind.getField("k").get(null);
        mapView = loader.loadClass("bkhv").getMethod("b");
        Class<?> coordinates = loader.loadClass("bkas");
        latitude = coordinates.getField("a");
        longitude = coordinates.getField("b");
        point = coordinates.getConstructor(double.class, double.class);
    }

    static NativeMapCoordinates install(XposedModule module, ClassLoader loader, Consumer<Activity> redraw)
            throws ReflectiveOperationException {
        NativeMapCoordinates geometry = new NativeMapCoordinates(loader, redraw);
        module.hook(geometry.resume).setId("place-map-coordinates-resume").intercept(chain -> {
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
        module.hook(geometry.changed).setId("place-map-coordinates-change").intercept(chain -> {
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
        module.hook(geometry.pause).setId("place-map-coordinates-pause").intercept(chain -> {
            try {
                synchronized (geometry.roadMaps) {
                    geometry.roadMaps.remove(geometry.owner(chain.getThisObject()));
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
            if (!resumed && !roadMaps.containsKey(owner)) return;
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
