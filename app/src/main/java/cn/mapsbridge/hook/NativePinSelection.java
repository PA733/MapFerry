package cn.mapsbridge.hook;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedModule;

/** Associates the renderer's local marker handles with the provider results that created them. */
final class NativePinSelection {
    interface Opener {
        boolean open(double latitude, double longitude, String name);
    }

    private static final String TAG = "MapsBridgeQuery";
    private final Map<Object, Binding> bindings = new WeakHashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Opener opener;
    private final Class<?> listener, link;
    private final Method mapInput, mapView, get, present, unwrap, register, unregister, receive, forward;
    private final Field source, gestures, attached, owner, dispatcher, inputGestures, currentDispatcher;
    private final Field normal, feature, kind, point, tracking;
    private final Field latitude, longitude;

    private static final class Binding {
        final WeakReference<Object> dispatcher;
        volatile boolean active = true;

        Binding(Object dispatcher) {
            this.dispatcher = new WeakReference<>(dispatcher);
        }
    }

    static NativePinSelection install(XposedModule module, ClassLoader loader, Opener opener)
            throws ReflectiveOperationException {
        NativePinSelection selection = new NativePinSelection(loader, opener);
        Class<?> renderer = loader.loadClass("awnc");
        Field handles = renderer.getField("e");
        module.hook(renderer.getMethod("c")).setId("provider-pin-listener-cleanup").intercept(chain -> {
            try {
                selection.release((List<?>) handles.get(chain.getThisObject()));
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                Log.w(TAG, "Could not detach provider pin listener");
            }
            return chain.proceed();
        });
        return selection;
    }

    private NativePinSelection(ClassLoader loader, Opener opener) throws ReflectiveOperationException {
        this.opener = opener;
        Class<?> map = loader.loadClass("bkhv");
        mapInput = map.getMethod("h");
        mapView = map.getMethod("b");
        source = loader.loadClass("blqy").getDeclaredField("d");
        source.setAccessible(true);
        get = loader.loadClass("crko").getMethod("a");
        gestures = loader.loadClass("bktt").getField("e");
        attached = loader.loadClass("bkts").getField("a");
        Class<?> optional = loader.loadClass("bwsl");
        present = optional.getMethod("i");
        unwrap = optional.getMethod("d");
        link = loader.loadClass("blqx");
        owner = link.getField("a");
        dispatcher = link.getField("b");
        inputGestures = loader.loadClass("blrd").getDeclaredField("c");
        inputGestures.setAccessible(true);
        currentDispatcher = loader.loadClass("blrf").getField("e");
        listener = loader.loadClass("aimn");
        Class<?> event = loader.loadClass("aimm");
        receive = listener.getMethod("a", event);
        Class<?> input = loader.loadClass("aiml");
        Class<?> marker = loader.loadClass("bpkl");
        register = input.getMethod("h", marker, listener);
        unregister = input.getMethod("g", marker);
        normal = input.getField("b");
        Class<?> coordinate = loader.loadClass("bkas");
        latitude = coordinate.getField("a");
        longitude = coordinate.getField("b");
        feature = event.getField("a");
        kind = event.getField("d");
        point = event.getField("b");
        tracking = event.getField("c");
        forward = loader.loadClass("aimo").getMethod("e", feature.getType(), int.class, coordinate, tracking.getType());
    }

    boolean bind(Object map, Object marker, Object wgs, String name) {
        try {
            if (name == null || name.isEmpty()) return false;
            Object taps = dispatcherOn(map);
            if (taps == null) return false;

            Binding binding = new Binding(taps);
            WeakReference<View> view = new WeakReference<>((View) mapView.invoke(map));
            double lat = latitude.getDouble(wgs);
            double lon = longitude.getDouble(wgs);
            Object callback = Proxy.newProxyInstance(listener.getClassLoader(), new Class<?>[]{listener},
                    (proxy, method, args) -> {
                        if (method.equals(receive)) {
                            if (!binding.active) return null;
                            Object event = args[0];
                            if (kind.getInt(event) == 1) {
                                Runnable open = () -> {
                                    View target = view.get();
                                    if (binding.active && target != null && target.isShown()
                                            && target.getWindowToken() != null) {
                                        boolean opened = opener.open(lat, lon, name);
                                        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "provider-pin-tap opened=" + opened);
                                    }
                                };
                                if (Looper.myLooper() == Looper.getMainLooper()) open.run();
                                else main.post(open);
                            } else {
                                // Preserve the map's normal long-press action on this location.
                                Object live = binding.dispatcher.get();
                                try {
                                    if (live != null) forward.invoke(normal.get(live), feature.get(event),
                                            kind.getInt(event), point.get(event), tracking.get(event));
                                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                                    Log.w(TAG, "Could not forward map gesture");
                                }
                            }
                            return null;
                        }
                        switch (method.getName()) {
                            case "equals": return proxy == args[0];
                            case "hashCode": return System.identityHashCode(proxy);
                            case "toString": return "Provider pin listener";
                            default: throw new UnsupportedOperationException(method.getName());
                        }
                    });
            synchronized (bindings) {
                register.invoke(taps, marker, callback);
                bindings.put(marker, binding);
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            Log.w(TAG, "Provider pin listener unavailable");
            return false;
        }
    }

    boolean availableOn(Object map) {
        try {
            return dispatcherOn(map) != null;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        }
    }

    private Object dispatcherOn(Object map) throws ReflectiveOperationException {
        Object input = mapInput.invoke(map);
        Object taps;
        if (inputGestures.getDeclaringClass().isInstance(input)) {
            taps = currentDispatcher.get(inputGestures.get(input));
        } else if (source.getDeclaringClass().isInstance(input)) {
            Object optional = attached.get(gestures.get(get.invoke(source.get(input))));
            if (!(boolean) present.invoke(optional)) return null;
            Object handler = unwrap.invoke(optional);
            if (!link.isInstance(handler) || owner.get(handler) != input) return null;
            taps = dispatcher.get(handler);
        } else {
            return null;
        }
        return register.getDeclaringClass().isInstance(taps) ? taps : null;
    }

    private void release(List<?> handles) {
        synchronized (bindings) {
            for (Object marker : handles) {
                Binding binding = bindings.remove(marker);
                if (binding == null) continue;
                binding.active = false;
                Object taps = binding.dispatcher.get();
                if (taps == null) continue;
                try {
                    unregister.invoke(taps, marker);
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    Log.w(TAG, "Could not remove provider pin listener");
                }
            }
        }
    }
}
