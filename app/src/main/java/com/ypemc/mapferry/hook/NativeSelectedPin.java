package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.util.Log;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

/** Aligns the selected result's display anchor with the other provider pins on this map. */
final class NativeSelectedPin {
    private static final String TAG = "MapsBridgeQuery";
    private final NativeResultPins results;
    private final NativeMapCoordinates geometry;
    private final Method activate, selectedPlace, row, position;
    private final Field active, view, anchor, controller, renderer, map;
    private final Map<Object, Binding> sheets = new WeakHashMap<>();

    private static final class Binding {
        final WeakReference<Object> place;
        final Object wgs, displayed;
        final boolean assigned;

        Binding(Object place, Object wgs, Object displayed, boolean assigned) {
            this.place = new WeakReference<>(place);
            this.wgs = wgs;
            this.displayed = displayed;
            this.assigned = assigned;
        }

        boolean wrote(Object current) {
            return assigned && current == displayed;
        }
    }

    private NativeSelectedPin(HostSymbols symbols, NativeResultPins results, NativeMapCoordinates geometry)
            throws ReflectiveOperationException {
        this.results = results;
        this.geometry = geometry;
        Class<?> sheet = symbols.type("asnx");
        Class<?> place = symbols.type("ooi");
        activate = symbols.method(sheet, "bE", boolean.class);
        selectedPlace = symbols.method(sheet, "h");
        row = symbols.method(place, "ay");
        position = symbols.method(place, "u");
        active = symbols.field(symbols.type("nzg"), "aO");
        view = symbols.field(symbols.type("ai"), "Q");
        anchor = symbols.declaredField(sheet, "dq");
        anchor.setAccessible(true);
        controller = symbols.field(sheet, "bx");
        renderer = symbols.field(symbols.type("asnd"), "c");
        map = symbols.declaredField(symbols.type("asnf"), "h");
        map.setAccessible(true);
        if (activate.getReturnType() != void.class || selectedPlace.getReturnType() != place
                || position.getReturnType() != anchor.getType() || active.getType() != boolean.class
                || view.getType() != View.class || map.getType() != symbols.type("bkhv")) {
            throw new NoSuchMethodException("Unsupported selected placemark");
        }
    }

    static NativeSelectedPin install(HostHooks hooks, HostSymbols symbols, NativeResultPins results,
                                     NativeMapCoordinates geometry) throws ReflectiveOperationException {
        NativeSelectedPin pin = new NativeSelectedPin(symbols, results, geometry);
        // TODO: 国内导航底图替换并统一图钉坐标后，移除这个显示层 hook 及其选中针坐标补偿。
        hooks.add(pin.activate, "place-selected-pin", chain -> {
            try {
                pin.prepare(chain.getThisObject(), null);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                // Maps can activate a sheet while its map view is being detached.
            }
            return chain.proceed();
        });
        return pin;
    }

    private synchronized boolean prepare(Object sheet, Activity redrawOwner) throws ReflectiveOperationException {
        if (!active.getBoolean(sheet)) return false;
        Binding prior = sheets.get(sheet);
        if (redrawOwner != null) {
            View sheetView = (View) view.get(sheet);
            if (prior == null || sheetView == null || !sheetView.isShown() || !sheetView.isAttachedToWindow()
                    || sheetView.getRootView() != redrawOwner.getWindow().peekDecorView()) return false;
        }
        Object controls = controller.get(sheet);
        Object display = controls == null ? null : renderer.get(controls);
        Object engine = display == null ? null : map.get(display);
        if (redrawOwner != null && !geometry.belongsTo(engine, redrawOwner)) return false;
        Object place = selectedPlace.invoke(sheet);
        Object current = anchor.get(sheet);
        boolean owned = place != null && results.ownsRow(row.invoke(place));
        if (prior != null && (prior.place.get() != place || !owned)) {
            // Maps normally clears dq on replacement. Release only an anchor we wrote on this sheet.
            if (prior.wrote(current)) {
                anchor.set(sheet, null);
                current = null;
            }
            sheets.remove(sheet);
            prior = null;
            if (redrawOwner != null) return false;
        }
        if (!owned) return false;
        Object wgs = position.invoke(place);
        boolean assigned = prior != null && prior.wrote(current);
        if (wgs == null || (current != null && current != wgs && !assigned)) {
            if (assigned) anchor.set(sheet, null);
            sheets.remove(sheet);
            return false;
        }
        boolean road = engine != null && geometry.usesRoadCoordinates(engine);
        if (prior != null && current == prior.displayed && prior.wgs == wgs) {
            boolean projected = current != wgs;
            if (projected == road) return false;
        }
        Object target = geometry.forMarker(wgs, road);
        // With an empty WGS cache the original method fills dq itself.
        boolean changed = current != target && (current != null || target != wgs);
        if (changed) {
            anchor.set(sheet, target);
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "provider-selected-pin road=" + road);
        }
        sheets.put(sheet, new Binding(place, wgs, target, changed || assigned));
        return changed;
    }

    void mapModeChanged(Activity owner) {
        ArrayList<Object> candidates;
        synchronized (this) {
            candidates = new ArrayList<>(sheets.keySet());
        }
        for (Object sheet : candidates) {
            try {
                if (prepare(sheet, owner)) activate.invoke(sheet, false);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                // Detached sheets have no visible placemark to refresh.
            }
        }
    }
}
