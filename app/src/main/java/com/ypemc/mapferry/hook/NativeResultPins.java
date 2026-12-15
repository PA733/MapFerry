package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/** Keep WGS84 in search, details and route models. Project only the result layer on the road map. */
final class NativeResultPins {
    private static final String TAG = "MapsBridgeQuery";
    private record Batch(List<WeakReference<Object>> points) {}
    private record Projection(WeakReference<Object> displayed, Object original) {}
    private final List<Batch> delivered = new ArrayList<>();
    private final List<Projection> projections = new ArrayList<>();
    private final HostSymbols symbols;
    private HostHooks groups;
    private boolean resultsBound, selectionBound;
    private final Map<Object, Boolean> roadModeByLayer = Collections.synchronizedMap(new WeakHashMap<>());
    private final Set<Object> waitingLayers = Collections.synchronizedSet(
            Collections.newSetFromMap(new WeakHashMap<>()));
    private NativeMapCoordinates geometry;
    private Consumer<Activity> modeObserver;
    private NativeSelectedPin selectedPin;

    private final Field responseRows, pointProto, model, controller, layerRows, handles, map;
    private final Method modelProto, position, reset, update;
    private final Method copy, relocate, build;
    private final Constructor<?> layerRow;

    private NativeResultPins(HostSymbols symbols) throws ReflectiveOperationException {
        this.symbols = symbols;
        Class<?> layer = symbols.type("alwk");
        Class<?> renderer = symbols.type("awnc");
        Class<?> place = symbols.type("ooi");
        responseRows = symbols.field(symbols.type("crbs"), "d");
        pointProto = symbols.field(symbols.type("cqyu"), "g");
        model = symbols.field(symbols.type("awnm"), "a");
        modelProto = symbols.method(place, "ay");
        position = symbols.method(place, "u");
        layerRows = symbols.field(layer, "a");
        controller = symbols.field(layer, "b");
        handles = symbols.field(renderer, "e");
        map = symbols.field(renderer, "a");
        reset = symbols.method(layer, "Y");
        update = symbols.method(layer, "Z", List.class);
        Class<?> builder = symbols.type("ool");
        copy = symbols.method(place, "m");
        relocate = symbols.method(builder, "s", symbols.type("bkas"));
        build = symbols.method(builder, "a");
        layerRow = symbols.constructor(symbols.type("awnm"), place);
    }

    static NativeResultPins install(HostHooks hooks, HostSymbols symbols)
            throws ReflectiveOperationException {
        NativeResultPins pins = new NativeResultPins(symbols);
        pins.groups = hooks;
        pins.geometry = new NativeMapCoordinates(symbols, pins::mapModeChanged);
        return pins;
    }

    private void bindResultLayer(HostHooks hooks) {
        hooks.add(update, "place-result-pins", chain -> {
            Object layer = chain.getThisObject();
            List<?> rows = (List<?>) chain.getArg(0);
            List<?> projected = null;
            try {
                projected = prepare(layer, rows);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                Log.w(TAG, "Provider pin projection unavailable");
            }
            if (projected == null) return chain.proceed();
            Object result = projected == rows ? chain.proceed() : chain.proceed(new Object[]{projected});
            if (Log.isLoggable(TAG, Log.DEBUG)) {
                try {
                    int count = ((List<?>) handles.get(controller.get(layer))).size();
                    Log.d(TAG, "provider-pins-native count=" + count + " road=" + (projected != rows));
                } catch (IllegalAccessException | RuntimeException unavailable) {
                    // A detached layer has no observable marker count.
                }
            }
            return result;
        });
    }

    private void enableSelection() {
        if (groups == null || selectionBound) return;
        selectionBound = true;
        groups.optional("Selected place pin", hooks ->
                selectedPin = NativeSelectedPin.install(hooks, symbols, this, geometry));
    }

    void pause(Activity owner) {
        if (geometry != null) geometry.pause(owner);
    }

    void resume(Activity owner) {
        if (geometry != null) geometry.resume(owner);
    }

    boolean awaitingMapMode(Activity owner) {
        return geometry != null && geometry.awaitingMapMode(owner);
    }

    boolean usesRoadCoordinates(Activity owner) {
        return geometry != null && geometry.usesRoadCoordinates(owner);
    }

    void onMapMode(Consumer<Activity> observer) {
        modeObserver = observer;
    }

    void rememberMapType(Activity owner) {
        if (geometry != null) geometry.rememberType(owner);
    }

    Object layerController(Activity owner) {
        return geometry == null ? null : geometry.layerController(owner);
    }

    private void mapModeChanged(Activity owner) {
        if (geometry == null) return;
        if (selectedPin != null) selectedPin.mapModeChanged(owner);
        List<Object> layers;
        synchronized (roadModeByLayer) {
            layers = new ArrayList<>(roadModeByLayer.keySet());
        }
        synchronized (waitingLayers) {
            layers.addAll(waitingLayers);
        }
        for (Object layer : layers) {
            synchronized (layer) {
                try {
                    Boolean prior = roadModeByLayer.get(layer);
                    Object engine = map.get(controller.get(layer));
                    if (!geometry.belongsTo(engine, owner)) continue;
                    if (!waitingLayers.remove(layer) && (prior == null || prior == geometry.usesRoadCoordinates(engine))) {
                        continue;
                    }
                    // Y() empties the actual list on Back. Never retain a former batch
                    // on a layer or recreate markers from a stale copy of that list.
                    List<?> live = (List<?>) layerRows.get(layer);
                    List<?> rows = new ArrayList<>(originals(live));
                    if (rows.isEmpty() || batchFor(rows) == null) {
                        roadModeByLayer.remove(layer);
                        continue;
                    }
                    reset.invoke(layer); // Z() would consider unchanged feature IDs equal.
                    update.invoke(layer, rows);
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    Log.w(TAG, "Could not refresh provider pins for this map type");
                }
            }
        }
        if (modeObserver != null) modeObserver.accept(owner);
    }

    void remember(Object response) {
        if (groups != null && !resultsBound) {
            resultsBound = true;
            groups.optional("Search result layer", this::bindResultLayer);
        }
        enableSelection();
        try {
            rememberRows((List<?>) responseRows.get(response));
        } catch (IllegalAccessException unavailable) {
            Log.w(TAG, "Could not register provider pins");
        }
    }

    void rememberSuggestionPoint(Object point) {
        enableSelection();
        synchronized (this) {
            removeExpiredBatches();
            delivered.add(new Batch(Collections.singletonList(new WeakReference<>(point))));
        }
    }

    void rememberRow(Object row) {
        enableSelection();
        try {
            rememberRows(Collections.singletonList(row));
        } catch (IllegalAccessException unavailable) {
            Log.w(TAG, "Could not register selected provider pin");
        }
    }

    private synchronized void rememberRows(List<?> rows) throws IllegalAccessException {
        removeExpiredBatches();
        List<WeakReference<Object>> points = new ArrayList<>();
        for (Object row : rows) points.add(new WeakReference<>(pointProto.get(row)));
        if (!points.isEmpty()) delivered.add(new Batch(points));
    }

    private void removeExpiredBatches() {
        delivered.removeIf(batch -> batch.points.stream().allMatch(ref -> ref.get() == null));
    }

    synchronized boolean ownsRow(Object row) throws IllegalAccessException {
        return ownerOf(row) != null;
    }

    private Batch ownerOf(Object row) throws IllegalAccessException {
        if (row == null || delivered.isEmpty()) return null;
        Object point = pointProto.get(row);
        if (point == null) return null;
        for (Batch batch : delivered) {
            for (WeakReference<Object> ref : batch.points) if (ref.get() == point) return batch;
        }
        return null;
    }

    // A layer can show a subset of one delivered response. Equal coordinates from
    // another search or a Google result do not grant ownership.
    private synchronized Batch batchFor(List<?> rows) throws ReflectiveOperationException {
        if (delivered.isEmpty()) return null;
        Batch batch = null;
        for (Object row : rows) {
            if (row == null) return null;
            Batch current = ownerOf(modelProto.invoke(model.get(row)));
            if (current == null || batch != null && batch != current) return null;
            batch = current;
        }
        return batch;
    }

    // Maps may submit its current display list again while the sheet is moving.
    // Normalize only rows we created. Never reproject an already shifted point.
    private synchronized List<?> originals(List<?> live) {
        projections.removeIf(item -> item.displayed.get() == null);
        if (projections.isEmpty()) return live;
        List<Object> rows = null;
        for (int i = 0; i < live.size(); i++) {
            Object row = live.get(i);
            if (row == null) continue;
            for (Projection item : projections) {
                if (item.displayed.get() == row) {
                    if (rows == null) rows = new ArrayList<>(live);
                    rows.set(i, item.original);
                    break;
                }
            }
        }
        return rows == null ? live : rows;
    }

    private synchronized List<Object> project(List<?> rows) throws ReflectiveOperationException {
        List<Object> display = new ArrayList<>(rows.size());
        for (Object row : rows) {
            Object previous = null;
            for (Projection item : projections) {
                if (item.original == row && (previous = item.displayed.get()) != null) break;
            }
            if (previous != null) {
                display.add(previous);
                continue;
            }
            Object place = model.get(row);
            Object builder = copy.invoke(place);
            relocate.invoke(builder, geometry.forMarker(position.invoke(place), true));
            Object displayed = layerRow.newInstance(build.invoke(builder));
            projections.add(new Projection(new WeakReference<>(displayed), row));
            display.add(displayed);
        }
        return display;
    }

    private List<?> prepare(Object layer, List<?> rows) throws ReflectiveOperationException {
        rows = originals(rows);
        Batch batch = batchFor(rows);
        synchronized (layer) {
            if (batch == null) {
                waitingLayers.remove(layer);
                if (roadModeByLayer.remove(layer) != null) {
                    // A Google coordinate can compare equal to a previous provider pin.
                    // Retire the old batch without clearing the incoming list itself.
                    List<?> previous = (List<?>) layerRows.get(layer);
                    if (previous != rows && !previous.isEmpty()) reset.invoke(layer);
                }
                return null;
            }
            Object renderer = controller.get(layer);
            Object engine = map.get(renderer);
            if (geometry != null && geometry.awaitingMapMode(engine)) {
                waitingLayers.add(layer);
                return null;
            }
            boolean road = geometry != null && geometry.usesRoadCoordinates(engine);
            // The service reserves distinct native IDs even for coordinate cards.
            // Maps owns marker selection, accessibility and teardown on every page.
            List<?> display = road ? project(rows) : rows;
            roadModeByLayer.put(layer, road);
            return display;
        }
    }
}
