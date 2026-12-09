package cn.mapsbridge.hook;

import android.content.Context;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;

import dev.mapsbridge.core.Coordinates;

/** Supplies the selected place's title when the 26.49 arrival sheet receives coordinate-only place details. */
final class NativeArrivalPlace {
    private final Predicate<String> issued;
    private final Function<Object, String> waypointTitle;
    private final Class<?> dashboard, place;
    private final Field trip, tripIndex, tripKey, subscriberOwner, dashboardSnapshot, snapshotRoutes, snapshotKeys;
    private final Field latitude, longitude;
    private final Method tripId, tripAt, tripCount, waypoint, waypointPoint, waypointFeature, featureString;
    private final Method placePoint, placeFeature, primaryText, copyPlace, setPrimaryText, buildPlace;
    private record Arrival(String id, int index, String key, Coordinates point, String feature, String title) {}
    private record RestoreSchema(Method decode, Field presence, Field index) {}
    private record Choice(WeakReference<Object> snapshot, int index, String id) {}
    private final RestoreSchema storage;
    private final ArrayDeque<Choice> restoredChoices = new ArrayDeque<>();
    private volatile long generation;
    private volatile Arrival arrival;

    NativeArrivalPlace(HostSymbols s, Predicate<String> issued, Function<Object, String> waypointTitle)
            throws ReflectiveOperationException {
        this.issued = issued;
        this.waypointTitle = waypointTitle;
        Class<?> model = s.type("yij"), stop = s.type("yjm"), ll = s.type("bkas"), builder = s.type("ool");
        dashboard = s.type("aogs");
        place = s.type("ooi");
        trip = s.field(model, "ac");
        tripIndex = s.field(model, "d");
        tripKey = s.field(model, "aa");
        tripId = s.method(s.type("crhu"), "M");
        tripAt = s.method(s.type("yho"), "x", int.class);
        tripCount = s.method(s.type("yho"), "c");
        waypoint = s.method(model, "w");
        waypointPoint = s.method(stop, "m");
        waypointFeature = s.method(stop, "k");
        featureString = s.method(s.type("bkal"), "m");
        latitude = s.field(ll, "a");
        longitude = s.field(ll, "b");
        subscriberOwner = s.declaredField(s.type("arcb"), "a");
        subscriberOwner.setAccessible(true);
        dashboardSnapshot = s.field(dashboard, "l");
        snapshotRoutes = s.field(s.type("yhs"), "a");
        snapshotKeys = s.field(s.type("yhs"), "b");
        placePoint = s.method(place, "u");
        placeFeature = s.method(place, "t");
        primaryText = s.method(place, "bA");
        copyPlace = s.method(place, "m");
        setPrimaryText = s.method(builder, "P", String.class);
        buildPlace = s.method(builder, "a");
        RestoreSchema schema;
        try {
            Class<?> saved = s.type("yla");
            schema = new RestoreSchema(s.declaredMethod(s.type("yzq"), "F", saved, Context.class),
                    s.field(saved, "b"), s.field(saved, "h"));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unknownStorage) {
            schema = null;
        }
        storage = schema;
    }

    static NativeArrivalPlace install(HostHooks hooks, HostSymbols s, BooleanSupplier enabled,
            Predicate<String> issued, Function<Object, String> title) throws ReflectiveOperationException {
        NativeArrivalPlace adapter = new NativeArrivalPlace(s, issued, title);
        hooks.add(s.declaredMethod(s.type("anzh"), "b", s.type("yij")), "navigation-arrival-place", chain -> {
            adapter.arrival = null;
            if (enabled.getAsBoolean()) {
                try { adapter.remember(chain.getArg(0)); }
                catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { }
            }
            return chain.proceed();
        });
        hooks.add(s.declaredMethod(s.type("arcb"), "i", Object.class), "navigation-arrival-place-update", chain -> {
            Object replacement = chain.getArg(0);
            if (adapter.arrival != null && enabled.getAsBoolean() && adapter.place.isInstance(replacement)) {
                try {
                    Object owner = adapter.subscriberOwner.get(chain.getThisObject());
                    if (adapter.dashboard.isInstance(owner)) {
                        replacement = adapter.forSnapshot(adapter.dashboardSnapshot.get(owner), replacement);
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { }
            }
            return replacement == chain.getArg(0) ? chain.proceed() : chain.proceed(new Object[]{replacement});
        });
        if (adapter.storage != null) {
            try {
                hooks.add(adapter.storage.decode, "navigation-arrival-stored-choice", chain -> {
                    Object snapshot = chain.proceed();
                    if (enabled.getAsBoolean() && snapshot != null) {
                        try { adapter.restored(chain.getArg(0), snapshot); }
                        catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { }
                    }
                    return snapshot;
                });
            } catch (RuntimeException | LinkageError unavailable) {
                // Fresh arrival snapshots and single-candidate restorations use the two hooks above.
            }
        }
        return adapter;
    }

    synchronized void clear() {
        arrival = null;
        generation++;
        restoredChoices.clear();
    }

    void restored(Object input, Object snapshot) throws ReflectiveOperationException {
        long started = generation;
        // yzq.F discards the field-7 presence bit. Record only its own output object
        // while the selected slot can still be distinguished from an implicit zero.
        if (storage == null || input == null || snapshot == null || (storage.presence.getInt(input) & 0x40) == 0) return;
        int index = storage.index.getInt(input);
        Object routes = snapshotRoutes.get(snapshot);
        if (routes == null || index < 0) return;
        int count = (int) tripCount.invoke(routes);
        if (count <= 1 || index >= count) return;
        String id = (String) tripId.invoke(tripAt.invoke(routes, index));
        if (NativeRouteResponse.navigationTripProvider(id) == null || !issued.test(id)) return;
        synchronized (this) {
            if (started != generation) return;
            restoredChoices.removeIf(choice -> choice.snapshot.get() == null || choice.snapshot.get() == snapshot);
            if (restoredChoices.size() >= 32) restoredChoices.removeFirst();
            restoredChoices.addLast(new Choice(new WeakReference<>(snapshot), index, id));
        }
    }

    private synchronized boolean hasRestoredChoice(Object snapshot, Arrival selected) {
        for (Choice choice : restoredChoices) {
            if (choice.snapshot.get() == snapshot && choice.index == selected.index && choice.id.equals(selected.id)) {
                return true;
            }
        }
        return false;
    }

    void remember(Object model) throws ReflectiveOperationException {
        arrival = null;
        String id = (String) tripId.invoke(trip.get(model));
        if (NativeRouteResponse.navigationTripProvider(id) == null || !issued.test(id)) return;
        Object stop = waypoint.invoke(model), ll = waypointPoint.invoke(stop);
        String name = waypointTitle.apply(stop);
        String key = (String) tripKey.get(model);
        if (ll != null && name != null && key != null) arrival = new Arrival(id, tripIndex.getInt(model), key,
                coordinates(ll), feature(waypointFeature.invoke(stop)), name);
    }

    Object forSnapshot(Object snapshot, Object incoming) throws ReflectiveOperationException {
        Arrival selected = arrival;
        if (selected == null || snapshot == null || !place.isInstance(incoming)) return incoming;
        Object routes = snapshotRoutes.get(snapshot);
        if (routes == null || !(snapshotKeys.get(snapshot) instanceof Map<?, ?> keys)) return incoming;
        if (keys.isEmpty()) {
            boolean soleTrip = selected.index == 0 && Integer.valueOf(1).equals(tripCount.invoke(routes));
            if (!soleTrip && !hasRestoredChoice(snapshot, selected)) return incoming;
        } else if (!selected.key.equals(keys.get(selected.index))) {
            return incoming;
        }
        if (!selected.id.equals(tripId.invoke(tripAt.invoke(routes, selected.index)))) return incoming;
        if (!issued.test(selected.id)) return incoming;
        Object ll = placePoint.invoke(incoming);
        if (ll == null) return incoming;
        Coordinates placeCoordinates = coordinates(ll);
        if (selected.point.distanceMetersTo(placeCoordinates) > 5) return incoming;
        String actualFeature = feature(placeFeature.invoke(incoming));
        if (selected.feature != null && actualFeature != null && !selected.feature.equalsIgnoreCase(actualFeature)) {
            return incoming;
        }
        String label = (String) primaryText.invoke(incoming);
        if (!NativeRouteResponse.coordinateLabelFor(label, placeCoordinates)
                && !NativeRouteResponse.coordinateLabelFor(label, selected.point)) return incoming;
        // ooi.m() preserves the place's details. ool.P() sets cqyu.l on this copy
        // before the Compose sheet reads bA(). Other subscribers keep their own place.
        Object copy = copyPlace.invoke(incoming);
        setPrimaryText.invoke(copy, selected.title);
        Object replacement = buildPlace.invoke(copy);
        return selected == arrival ? replacement : incoming;
    }

    private Coordinates coordinates(Object point) throws IllegalAccessException {
        return Coordinates.wgs84(latitude.getDouble(point), longitude.getDouble(point));
    }

    private String feature(Object id) throws ReflectiveOperationException {
        String text = id == null ? null : (String) featureString.invoke(id);
        return NativeRouteRequest.validFeature(text) ? text : null;
    }
}
