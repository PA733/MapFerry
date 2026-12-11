package cn.mapsbridge.hook;

import android.app.Activity;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Maps 26.49's local search-marker renderer, for provider rows without Google feature IDs. */
final class NativeResultPins {
    private static final String TAG = "MapsBridgeQuery";
    private final List<List<WeakReference<Object>>> delivered = new ArrayList<>();
    private final Map<Object, Boolean> roadModeByLayer = Collections.synchronizedMap(new WeakHashMap<>());
    private final Set<Object> waitingLayers = Collections.synchronizedSet(
            Collections.newSetFromMap(new WeakHashMap<>()));
    private NativeMapCoordinates geometry;
    private NativePinSelection selection;
    private NativeSelectedPin selectedPin;

    private final Field responseRows, pointProto, model, controller, layerRows, drawnRows, handles, map;
    private final Method modelProto, position, addresses, reset, update, limit;
    private final Field maxPins;
    private final MarkerFactory factory;

    private NativeResultPins(HostSymbols symbols) throws ReflectiveOperationException {
        Class<?> layer = symbols.type("alwk");
        Class<?> renderer = symbols.type("awnc");
        Class<?> place = symbols.type("ooi");
        responseRows = symbols.field(symbols.type("crbs"), "d");
        pointProto = symbols.field(symbols.type("cqyu"), "g");
        model = symbols.field(symbols.type("awnm"), "a");
        modelProto = symbols.method(place, "ay");
        position = symbols.method(place, "u");
        addresses = symbols.method(place, "bF");
        layerRows = symbols.field(layer, "a");
        controller = symbols.field(layer, "b");
        maxPins = symbols.field(layer, "c");
        limit = symbols.method(symbols.type("cqwn"), "a");
        drawnRows = symbols.field(renderer, "f");
        handles = symbols.field(renderer, "e");
        map = symbols.field(renderer, "a");
        reset = symbols.method(layer, "Y");
        update = symbols.method(layer, "Z", List.class);
        factory = new MarkerFactory(symbols);
    }

    static NativeResultPins install(HostHooks hooks, HostSymbols symbols, NativePinSelection.Opener open)
            throws ReflectiveOperationException {
        NativeResultPins pins = new NativeResultPins(symbols);
        hooks.add(pins.reset, "place-result-pins-clear", chain -> {
            Object result = chain.proceed();
            pins.waitingLayers.remove(chain.getThisObject());
            if (pins.roadModeByLayer.remove(chain.getThisObject()) != null && Log.isLoggable(TAG, Log.DEBUG)) {
                Log.d(TAG, "provider-pins-cleared");
            }
            return result;
        });
        hooks.add(pins.update, "place-result-pins", chain -> {
            Object layer = chain.getThisObject();
            List<?> rows = (List<?>) chain.getArg(0);
            try {
                if (pins.renderProviderBatch(layer, rows)) return null;
                // A subsequent Google batch can compare equal to the previous layer by
                // native ID. Discard provider handles before Maps compares native rows.
                if (pins.roadModeByLayer.containsKey(layer)) {
                    pins.reset.invoke(layer);
                    pins.roadModeByLayer.remove(layer);
                }
            } catch (ReflectiveOperationException | RuntimeException failure) {
                Throwable cause = failure.getCause() != null ? failure.getCause() : failure;
                Log.w(TAG, "Provider pin rendering unavailable: " + cause.getClass().getSimpleName());
            }
            return chain.proceed();
        });
        try {
            pins.geometry = NativeMapCoordinates.install(hooks, symbols, pins::mapModeChanged);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            if (!symbols.isReferenceBuild()) throw unavailable;
            Log.w(TAG, "Map type unavailable for provider pin alignment");
        }
        if (pins.geometry != null) {
            try {
                pins.selectedPin = NativeSelectedPin.install(hooks, symbols, pins, pins.geometry);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                Log.w(TAG, "Selected place pin alignment unavailable");
            }
        }
        try {
            NativePlaceCard.install(hooks, symbols, pins);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            if (!symbols.isReferenceBuild()) throw unavailable;
            Log.w(TAG, "Provider place card labels unavailable");
        }
        try {
            pins.selection = NativePinSelection.install(hooks, symbols, open);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            if (!symbols.isReferenceBuild()) throw unavailable;
            Log.w(TAG, "Provider pin selection unavailable");
        }
        return pins;
    }

    void attachedAfterResume(Activity owner) {
        if (geometry != null) geometry.attachedAfterResume(owner);
    }

    boolean awaitingMapMode(Activity owner) {
        return geometry != null && geometry.awaitingMapMode(owner);
    }

    boolean usesRoadCoordinates(Activity owner) {
        return geometry != null && geometry.usesRoadCoordinates(owner);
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
                    // Y() clears the host list in place before it builds the replacement.
                    List<?> rows = new ArrayList<>((List<?>) layerRows.get(layer));
                    renderProviderBatch(layer, rows);
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    Log.w(TAG, "Could not refresh provider pins for this map type");
                }
            }
        }
    }

    synchronized void remember(Object response) {
        try {
            delivered.removeIf(batch -> batch.stream().allMatch(ref -> ref.get() == null));
            List<WeakReference<Object>> batch = new ArrayList<>();
            for (Object row : (List<?>) responseRows.get(response)) {
                batch.add(new WeakReference<>(pointProto.get(row)));
            }
            if (!batch.isEmpty()) delivered.add(batch);
        } catch (IllegalAccessException unavailable) {
            Log.w(TAG, "Could not register provider pins");
        }
    }

    synchronized boolean ownsRow(Object row) throws IllegalAccessException {
        if (row == null || delivered.isEmpty()) return false;
        Object point = pointProto.get(row);
        if (point == null) return false;
        for (List<WeakReference<Object>> batch : delivered) {
            for (WeakReference<Object> ref : batch) {
                if (ref.get() == point) return true;
            }
        }
        return false;
    }

    /** The detail decoder makes a fresh row (and point) even when the search pin is unchanged. */
    synchronized void rememberRow(Object row) {
        try {
            delivered.removeIf(batch -> batch.stream().allMatch(ref -> ref.get() == null));
            delivered.add(Collections.singletonList(new WeakReference<>(pointProto.get(row))));
        } catch (IllegalAccessException unavailable) {
            Log.w(TAG, "Could not register selected provider pin");
        }
    }

    // ool may rebuild the outer cqyu while normalizing the identity, but retains its
    // immutable cefu instance. Matching by reference avoids claiming an identical Google POI.
    private synchronized boolean owns(Set<Object> points) {
        for (List<WeakReference<Object>> batch : delivered) {
            Set<Object> unmatched = Collections.newSetFromMap(new IdentityHashMap<>());
            unmatched.addAll(points);
            for (WeakReference<Object> ref : batch) unmatched.remove(ref.get());
            if (unmatched.isEmpty()) return true;
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private boolean renderProviderBatch(Object layer, List<?> rows) throws ReflectiveOperationException {
        if (rows.isEmpty()) return false;
        synchronized (this) {
            if (delivered.isEmpty()) return false;
        }
        Set<Object> identities = Collections.newSetFromMap(new IdentityHashMap<>());
        // Protobuf value equality groups stores at exactly the same physical point.
        Map<Object, Object> unique = new LinkedHashMap<>();
        for (Object row : rows) {
            if (row == null) return false;
            Object point = pointProto.get(modelProto.invoke(model.get(row)));
            if (point == null) return false;
            identities.add(point);
            unique.putIfAbsent(point, row);
        }
        if (!owns(identities)) return false;

        synchronized (layer) {
            Object renderer = controller.get(layer);
            List<Object> all = (List<Object>) layerRows.get(layer);
            List<Object> drawn = (List<Object>) drawnRows.get(renderer);
            List<Object> markers = (List<Object>) handles.get(renderer);
            Object mapEngine = map.get(renderer);
            if (geometry != null && geometry.awaitingMapMode(mapEngine)) {
                waitingLayers.add(layer);
                return false;
            }
            boolean road = geometry != null && geometry.usesRoadCoordinates(mapEngine);
            // The host sometimes rewraps the same ooi in a new awnm on sheet changes.
            if (Boolean.valueOf(road).equals(roadModeByLayer.get(layer))
                    && all.size() == rows.size() && !drawn.isEmpty()) {
                boolean same = true;
                for (int i = 0; i < rows.size(); i++) {
                    if (model.get(all.get(i)) != model.get(rows.get(i))) {
                        same = false;
                        break;
                    }
                }
                if (same) return true;
            }
            int count = Math.min(unique.size(), (int) limit.invoke(maxPins.get(layer)));
            reset.invoke(layer);
            try {
                all.addAll(rows);
                int clickable = 0;
                boolean pickable = selection != null && selection.availableOn(mapEngine);
                for (Object row : unique.values()) {
                    if (markers.size() >= count) break;
                    Object place = model.get(row);
                    Object wgs = position.invoke(place);
                    if (wgs == null) continue;
                    Object coordinate = road ? geometry.forMarker(wgs, true) : wgs;
                    List<?> address = (List<?>) addresses.invoke(place);
                    Object marker = factory.build(mapEngine, coordinate, row,
                            address.isEmpty() ? "" : (String) address.get(0), pickable);
                    // Transfer ownership before showing. Y() calls awnc.c() to detach and
                    // destroy every handle when results change or the sheet is dismissed.
                    drawn.add(row);
                    markers.add(marker);
                    factory.show.invoke(marker);
                    if (pickable && selection.bind(mapEngine, marker, place, wgs,
                            (String) factory.rowTitle.invoke(null, row))) clickable++;
                }
                roadModeByLayer.put(layer, road);
                if (Log.isLoggable(TAG, Log.DEBUG)) {
                    Log.d(TAG, "provider-pins-shown count=" + markers.size() + " road=" + road
                            + " clickable=" + clickable);
                }
                return true;
            } catch (ReflectiveOperationException | RuntimeException failure) {
                reset.invoke(layer);
                throw failure;
            }
        }
    }

    /** Builds the pin, title and projected anchor with the same styles as alwk.aK(). */
    private static final class MarkerFactory {
        private final Object layoutStyle, iconStyle, titleStyle, options, iconGroupDefault;
        private final Method canvas, newMarker, icon, title, titleLines, rowTitle, describe;
        private final Method createBuilder, addStyle, copyOnWrite, build, mergeBytes, finish, show;
        private final Method project, mapPoint, serialize;
        private final Field styleBuilder, builderValue, iconGroup, titleGroup, flags;
        private final Field pickDetails;
        private final Object localPick;

        MarkerFactory(HostSymbols symbols) throws ReflectiveOperationException {
            Class<?> named = symbols.type("cikv");
            Class<?> style = symbols.type("bkhy");
            Method namedStyle = symbols.method(symbols.type("blor"), "d", named);
            layoutStyle = namedStyle.invoke(null, symbols.field(named, "gf").get(null));
            iconStyle = namedStyle.invoke(null, symbols.field(named, "gg").get(null));
            titleStyle = namedStyle.invoke(null, symbols.field(named, "gd").get(null));
            Class<?> opts = symbols.type("bkjt");
            options = symbols.field(opts, "a").get(null);
            canvas = symbols.method(symbols.type("bkhv"), "ah");
            newMarker = symbols.method(symbols.type("catu"), "x", style, opts);
            Class<?> marker = symbols.type("blrh");
            icon = symbols.method(marker, "b", style);
            title = symbols.method(marker, "f", List.class, style);
            finish = symbols.method(marker, "e");
            styleBuilder = symbols.field(marker, "b");
            rowTitle = symbols.method(symbols.type("awnc"), "b", symbols.type("awnm"));
            titleLines = symbols.method(symbols.type("catm"), "d", String.class, int.class, int.class, int.class);
            Class<?> message = symbols.type("cnrh");
            Class<?> builder = symbols.type("cnqz");
            Class<?> extended = symbols.type("cnrb");
            describe = symbols.method(symbols.type("akvv"), "dH", String.class, String.class, extended);
            iconGroupDefault = symbols.field(symbols.type("cikf"), "a").get(null);
            createBuilder = symbols.method(message, "createBuilder");
            build = symbols.method(builder, "build");
            mergeBytes = symbols.method(builder, "mergeFrom", byte[].class, int.class, int.class);
            copyOnWrite = symbols.method(builder, "copyOnWrite");
            addStyle = symbols.method(extended, "ah", extended);
            builderValue = symbols.field(builder, "instance");
            Class<?> feature = symbols.type("cikj");
            iconGroup = symbols.field(feature, "e");
            titleGroup = symbols.field(feature, "f");
            flags = symbols.field(feature, "b");
            pickDetails = symbols.field(feature, "x");
            // wbe.d uses the empty ciju extension on the pick descriptor for a
            // registered local marker. The renderer supplies the handle on a hit.
            Object hit = createBuilder.invoke(symbols.field(symbols.type("cilh"), "a").get(null));
            Method setExtension = symbols.method(extended, "u", symbols.type("cnqr"), Object.class);
            setExtension.invoke(hit, symbols.field(symbols.type("cilk"), "w").get(null),
                    symbols.field(symbols.type("ciju"), "a").get(null));
            localPick = build.invoke(hit);
            Class<?> projected = symbols.type("bkaz");
            project = symbols.method(projected, "E", symbols.type("bkas"));
            mapPoint = symbols.method(symbols.type("a"), "v", projected);
            serialize = symbols.method(message, "toByteArray");
            show = symbols.method(symbols.type("bpkl"), "k");
        }

        Object build(Object map, Object coordinate, Object row, String address, boolean pickable)
                throws ReflectiveOperationException {
            Object marker = newMarker.invoke(canvas.invoke(map), layoutStyle, options);
            Object featureBuilder = styleBuilder.get(marker);
            Object iconBuilder = createBuilder.invoke(iconGroupDefault);
            addStyle.invoke(iconBuilder, icon.invoke(marker, iconStyle));
            String name = (String) rowTitle.invoke(null, row);
            Object lines = titleLines.invoke(null, name, 20, 2, 20);
            Object titleBuilder = title.invoke(marker, lines, titleStyle);
            // The label group has the native search renderer's two-line layout mode.
            byte[] labelMode = {32, 2}; // cikf.f, tag 4
            mergeBytes.invoke(titleBuilder, labelMode, 0, labelMode.length);
            copyOnWrite.invoke(featureBuilder);
            Object feature = builderValue.get(featureBuilder);
            iconGroup.set(feature, build.invoke(iconBuilder));
            titleGroup.set(feature, build.invoke(titleBuilder));
            flags.setInt(feature, flags.getInt(feature) | 3);
            if (pickable) {
                pickDetails.set(feature, localPick);
                flags.setInt(feature, flags.getInt(feature) | 0x10000);
            }

            Object anchor = mapPoint.invoke(null, project.invoke(null, coordinate));
            byte[] bytes = (byte[]) serialize.invoke(anchor);
            NativePlaceResponse.Wire point = new NativePlaceResponse.Wire();
            point.write(bytes, 0, bytes.length);
            NativePlaceResponse.Wire geometry = new NativePlaceResponse.Wire();
            geometry.message(1, point); // cigs.c
            NativePlaceResponse.Wire attributes = new NativePlaceResponse.Wire();
            attributes.message(3, geometry); // cikj.h
            attributes.integer(14, 17); // cikj.k: native search-result draw category
            bytes = attributes.toByteArray();
            mergeBytes.invoke(featureBuilder, bytes, 0, bytes.length);
            describe.invoke(null, name, address, featureBuilder); // Spoken label, independent of POI identity.
            return finish.invoke(marker);
        }
    }
}
