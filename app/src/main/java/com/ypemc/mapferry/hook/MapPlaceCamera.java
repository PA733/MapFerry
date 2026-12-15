package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import com.ypemc.mapferry.core.RoadViewport;

/** Read the active road projection, not the initial camera or the user's location. Main looper only. */
final class MapPlaceCamera {
    private final Field context, lazyMap, instance, target, latitude, longitude, zoom;
    private final Method view, projection, position, camera;

    MapPlaceCamera(HostSymbols s) throws ReflectiveOperationException {
        if (!s.isReferenceBuild()) throw new ClassNotFoundException();
        context = s.field(s.type("ajnt"), "o");
        lazyMap = s.field(s.type("axxf"), "c");
        instance = s.declaredField(s.type("crna"), "c");
        instance.setAccessible(true);
        Class<?> map = s.type("bkxp"), point = s.type("bkas"), pose = s.type("bkoc");
        view = s.method(map, "b");
        projection = s.method(map, "f");
        position = s.method(s.type("bkig"), "d");
        camera = s.method(pose, "b", s.type("bkii"));
        target = s.field(pose, "l");
        zoom = s.field(pose, "q");
        latitude = s.field(point, "a");
        longitude = s.field(point, "b");
    }

    RoadViewport read(Activity owner, Object controller) {
        if (owner == null || controller == null || owner.isDestroyed() || owner.isFinishing()) return null;
        try {
            Object lazy = lazyMap.get(context.get(controller));
            if (!instance.getDeclaringClass().isInstance(lazy)) return null;
            Object map = instance.get(lazy);
            if (!view.getDeclaringClass().isInstance(map)) return null;
            View surface = (View) view.invoke(map);
            if (surface == null || surface.getRootView() != owner.getWindow().peekDecorView()) return null;
            Object pose = camera.invoke(null, position.invoke(projection.invoke(map)));
            Object point = target.get(pose);
            return RoadViewport.at(latitude.getDouble(point), longitude.getDouble(point), zoom.getFloat(pose));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unsupported) {
            return null;
        }
    }
}
