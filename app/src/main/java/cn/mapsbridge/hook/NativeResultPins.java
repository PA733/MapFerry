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

import io.github.libxposed.api.XposedModule;

/** Maps 26.49's local search-marker renderer, for provider rows without Google feature IDs. */
final class NativeResultPins {
    private static final String TAG = "MapsBridgeQuery";
    private final List<List<WeakReference<Object>>> delivered = new ArrayList<>();
    private final Map<Object, Boolean> roadModeByLayer = Collections.synchronizedMap(new WeakHashMap<>());
    private NativeMapCoordinates geometry;
    private NativePinSelection selection;

    private final Field responseRows, pointProto, model, controller, layerRows, drawnRows, handles, map;
    private final Method modelProto, position, addresses, reset, update, limit;
    private final Field maxPins;
    private final MarkerFactory factory;

    private NativeResultPins(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> layer = loader.loadClass("alwk");
        Class<?> renderer = loader.loadClass("awnc");
        Class<?> place = loader.loadClass("ooi");
        responseRows = loader.loadClass("crbs").getField("d");
        pointProto = loader.loadClass("cqyu").getField("g");
        model = loader.loadClass("awnm").getField("a");
        modelProto = place.getMethod("ay");
        position = place.getMethod("u");
        addresses = place.getMethod("bF");
        layerRows = layer.getField("a");
        controller = layer.getField("b");
        maxPins = layer.getField("c");
        limit = loader.loadClass("cqwn").getMethod("a");
        drawnRows = renderer.getField("f");
        handles = renderer.getField("e");
        map = renderer.getField("a");
        reset = layer.getMethod("Y");
        update = layer.getMethod("Z", List.class);
        factory = new MarkerFactory(loader);
    }

    static NativeResultPins install(XposedModule module, ClassLoader loader, NativePinSelection.Opener open)
            throws ReflectiveOperationException {
        NativeResultPins pins = new NativeResultPins(loader);
        module.hook(pins.reset).setId("place-result-pins-clear").intercept(chain -> {
            Object result = chain.proceed();
            if (pins.roadModeByLayer.remove(chain.getThisObject()) != null && Log.isLoggable(TAG, Log.DEBUG)) {
                Log.d(TAG, "provider-pins-cleared");
            }
            return result;
        });
        module.hook(pins.update).setId("place-result-pins").intercept(chain -> {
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
            pins.geometry = NativeMapCoordinates.install(module, loader, pins::mapModeChanged);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            Log.w(TAG, "Map type unavailable for provider pin alignment");
        }
        try {
            NativePlaceCard.install(module, loader, pins);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            Log.w(TAG, "Provider place card labels unavailable");
        }
        try {
            pins.selection = NativePinSelection.install(module, loader, open);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            Log.w(TAG, "Provider pin selection unavailable");
        }
        return pins;
    }

    boolean usesRoadCoordinates(Activity owner) {
        return geometry != null && geometry.usesRoadCoordinates(owner);
    }

    private void mapModeChanged(Activity owner) {
        if (geometry == null) return;
        List<Object> layers;
        synchronized (roadModeByLayer) {
            layers = new ArrayList<>(roadModeByLayer.keySet());
        }
        for (Object layer : layers) {
            synchronized (layer) {
                try {
                    Boolean prior = roadModeByLayer.get(layer);
                    if (prior == null) continue;
                    Object engine = map.get(controller.get(layer));
                    if (!geometry.belongsTo(engine, owner) || prior == geometry.usesRoadCoordinates(engine)) {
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
                    if (pickable && selection.bind(mapEngine, marker, wgs,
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

        MarkerFactory(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> named = loader.loadClass("cikv");
            Class<?> style = loader.loadClass("bkhy");
            Method namedStyle = loader.loadClass("blor").getMethod("d", named);
            layoutStyle = namedStyle.invoke(null, named.getField("gf").get(null));
            iconStyle = namedStyle.invoke(null, named.getField("gg").get(null));
            titleStyle = namedStyle.invoke(null, named.getField("gd").get(null));
            Class<?> opts = loader.loadClass("bkjt");
            options = opts.getField("a").get(null);
            canvas = loader.loadClass("bkhv").getMethod("ah");
            newMarker = loader.loadClass("catu").getMethod("x", style, opts);
            Class<?> marker = loader.loadClass("blrh");
            icon = marker.getMethod("b", style);
            title = marker.getMethod("f", List.class, style);
            finish = marker.getMethod("e");
            styleBuilder = marker.getField("b");
            rowTitle = loader.loadClass("awnc").getMethod("b", loader.loadClass("awnm"));
            titleLines = loader.loadClass("catm").getMethod("d", String.class, int.class, int.class, int.class);
            Class<?> message = loader.loadClass("cnrh");
            Class<?> builder = loader.loadClass("cnqz");
            Class<?> extended = loader.loadClass("cnrb");
            describe = loader.loadClass("akvv").getMethod("dH", String.class, String.class, extended);
            iconGroupDefault = loader.loadClass("cikf").getField("a").get(null);
            createBuilder = message.getMethod("createBuilder");
            build = builder.getMethod("build");
            mergeBytes = builder.getMethod("mergeFrom", byte[].class, int.class, int.class);
            copyOnWrite = builder.getMethod("copyOnWrite");
            addStyle = extended.getMethod("ah", extended);
            builderValue = builder.getField("instance");
            Class<?> feature = loader.loadClass("cikj");
            iconGroup = feature.getField("e");
            titleGroup = feature.getField("f");
            flags = feature.getField("b");
            pickDetails = feature.getField("x");
            // wbe.d uses the empty ciju extension on the pick descriptor for a
            // registered local marker. The renderer supplies the handle on a hit.
            Object hit = createBuilder.invoke(loader.loadClass("cilh").getField("a").get(null));
            Method setExtension = extended.getMethod("u", loader.loadClass("cnqr"), Object.class);
            setExtension.invoke(hit, loader.loadClass("cilk").getField("w").get(null),
                    loader.loadClass("ciju").getField("a").get(null));
            localPick = build.invoke(hit);
            Class<?> projected = loader.loadClass("bkaz");
            project = projected.getMethod("E", loader.loadClass("bkas"));
            mapPoint = loader.loadClass("a").getMethod("v", projected);
            serialize = message.getMethod("toByteArray");
            show = loader.loadClass("bpkl").getMethod("k");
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
