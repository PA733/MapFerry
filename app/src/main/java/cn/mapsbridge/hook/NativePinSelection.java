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

/** Associates the renderer's local marker handles with the provider results that created them. */
final class NativePinSelection {
    interface Opener {
        boolean open(View view, Object model, double latitude, double longitude, String name);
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

    static NativePinSelection install(HostHooks hooks, HostSymbols symbols, Opener opener)
            throws ReflectiveOperationException {
        NativePinSelection selection = new NativePinSelection(symbols, opener);
        Class<?> renderer = symbols.type("awnc");
        Field handles = symbols.field(renderer, "e");
        hooks.add(symbols.method(renderer, "c"), "provider-pin-listener-cleanup", chain -> {
            try {
                selection.release((List<?>) handles.get(chain.getThisObject()));
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                Log.w(TAG, "Could not detach provider pin listener");
            }
            return chain.proceed();
        });
        return selection;
    }

    private NativePinSelection(HostSymbols symbols, Opener opener) throws ReflectiveOperationException {
        this.opener = opener;
        Class<?> map = symbols.type("bkhv");
        mapInput = symbols.method(map, "h");
        mapView = symbols.method(map, "b");
        source = symbols.declaredField(symbols.type("blqy"), "d");
        source.setAccessible(true);
        get = symbols.method(symbols.type("crko"), "a");
        gestures = symbols.field(symbols.type("bktt"), "e");
        attached = symbols.field(symbols.type("bkts"), "a");
        Class<?> optional = symbols.type("bwsl");
        present = symbols.method(optional, "i");
        unwrap = symbols.method(optional, "d");
        link = symbols.type("blqx");
        owner = symbols.field(link, "a");
        dispatcher = symbols.field(link, "b");
        inputGestures = symbols.declaredField(symbols.type("blrd"), "c");
        inputGestures.setAccessible(true);
        currentDispatcher = symbols.field(symbols.type("blrf"), "e");
        listener = symbols.type("aimn");
        Class<?> event = symbols.type("aimm");
        receive = symbols.method(listener, "a", event);
        Class<?> input = symbols.type("aiml");
        Class<?> marker = symbols.type("bpkl");
        register = symbols.method(input, "h", marker, listener);
        unregister = symbols.method(input, "g", marker);
        normal = symbols.field(input, "b");
        Class<?> coordinate = symbols.type("bkas");
        latitude = symbols.field(coordinate, "a");
        longitude = symbols.field(coordinate, "b");
        feature = symbols.field(event, "a");
        kind = symbols.field(event, "d");
        point = symbols.field(event, "b");
        tracking = symbols.field(event, "c");
        forward = symbols.method(symbols.type("aimo"), "e", feature.getType(), int.class, coordinate, tracking.getType());
    }

    boolean bind(Object map, Object marker, Object model, Object wgs, String name) {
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
                                        boolean opened = opener.open(target, model, lat, lon, name);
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
