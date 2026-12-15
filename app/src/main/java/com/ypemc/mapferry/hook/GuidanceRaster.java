package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.util.Log;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * The turn-by-turn map removes ADDITIVE_STATIC_LABELS while retaining the road
 * base. Its renderer displays RasterOps on the former. Request that same native
 * plane for the life of a verified dashboard. Do not touch the traffic, guider
 * or road graph layers, or remove a layer belonging to Maps.
 */
final class GuidanceRaster implements AutoCloseable {
    private final Field context, lazyMap, mapInstance;
    private final Method view, layers, add, remove;
    private final Object layer, options;
    private Object handle;
    private WeakReference<Object> surfaceOwner = new WeakReference<>(null);

    GuidanceRaster(HostSymbols s) throws ReflectiveOperationException {
        if (!s.isReferenceBuild()) throw new ClassNotFoundException();
        context = s.field(s.type("ajnt"), "o");
        lazyMap = s.field(s.type("axxf"), "c");
        mapInstance = s.declaredField(s.type("crna"), "c");
        mapInstance.setAccessible(true);
        Class<?> map = s.type("bkxp");
        view = s.method(map, "b");
        layers = s.method(map, "i");
        Class<?> type = s.type("civq"), pipe = s.type("cign");
        add = s.method(s.type("bkkh"), "a", type, pipe);
        remove = s.method(s.type("bkkg"), "a");
        Constructor<?> create = type.getDeclaredConstructor();
        create.setAccessible(true);
        layer = create.newInstance();
        s.field(type, "b").setInt(layer, 1);
        s.field(type, "c").setInt(layer, PaintTile.ADDITIVE_LABELS);
        options = s.field(pipe, "a").get(null);
    }

    boolean attached() { return handle != null; }

    void attach(Activity owner, Object controller) {
        if (controller == null) return;
        try {
            // Read only an already-created map belonging to the visible activity.
            Object lazy = lazyMap.get(context.get(controller));
            if (!mapInstance.getDeclaringClass().isInstance(lazy)) return;
            Object map = mapInstance.get(lazy);
            if (!view.getDeclaringClass().isInstance(map)) return;
            if (handle != null && surfaceOwner.get() == map) return;
            View surface = (View) view.invoke(map);
            if (surface == null || surface.getRootView() != owner.getWindow().peekDecorView()) return;
            close();
            handle = add.invoke(layers.invoke(map), layer, options);
            if (handle != null) {
                surfaceOwner = new WeakReference<>(map);
                trace("guidance-layer-on");
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            trace("guidance-layer-unavailable");
        }
    }

    @Override public void close() {
        Object previous = handle;
        handle = null;
        surfaceOwner.clear();
        if (previous == null) return;
        try {
            remove.invoke(previous);
            trace("guidance-layer-off");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError disposed) {
            // The owner can already be gone when Maps detaches the dashboard.
        }
    }

    private static void trace(String event) {
        if (Log.isLoggable("MapsBridgeTile", Log.DEBUG)) Log.d("MapsBridgeTile", event);
    }
}
