package com.ypemc.mapferry.hook;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

/** Reads a selected trip ID without inferring an unconfirmed index. Callers also verify its issuance. */
final class DashboardTrips {
    final Field roadRoutes, transitRoutes;
    private final Field response, selection, restoredIndex, packet, stored, storedResponse, presence, choice;
    private final Method count, tripAt, tripId;

    DashboardTrips(HostSymbols s) throws ReflectiveOperationException {
        roadRoutes = s.field(s.type("aoeq"), "ak");
        transitRoutes = s.field(s.type("ybr"), "e");
        Class<?> snapshot = s.type("yhs"), routes = s.type("yho"), saved = s.type("yla");
        response = s.field(snapshot, "a");
        selection = s.field(snapshot, "b");
        restoredIndex = s.field(snapshot, "k");
        count = s.method(routes, "c");
        tripAt = s.method(routes, "x", int.class);
        tripId = s.method(s.type("crhu"), "M");
        packet = s.field(routes, "a");
        stored = s.declaredField(s.type("cbah"), "f");
        stored.setAccessible(true);
        storedResponse = s.field(saved, "d");
        presence = s.field(saved, "b");
        choice = s.field(saved, "h");
    }

    String dashboardTrip(Object pane) throws ReflectiveOperationException {
        if (roadRoutes.getDeclaringClass().isInstance(pane)) return selected(roadRoutes.get(pane));
        if (transitRoutes.getDeclaringClass().isInstance(pane)) return selected(transitRoutes.get(pane));
        return null;
    }

    String selected(Object snapshot) throws ReflectiveOperationException {
        if (snapshot == null) return null;
        Object routes = response.get(snapshot);
        if (routes == null || !(selection.get(snapshot) instanceof Map<?, ?> keys)) return null;
        int size = (int) count.invoke(routes);
        int index;
        if (keys.size() == 1 && keys.keySet().iterator().next() instanceof Integer chosen) {
            index = chosen;
        } else if (keys.isEmpty() && size == 1) {
            index = 0;
        } else if (keys.isEmpty()) {
            // yzq.F drops the presence bit. A default zero is not evidence of
            // selection. Check the actual saved response and its explicit index.
            Object saved = stored.get(null);
            if (saved == null || storedResponse.get(saved) != packet.get(routes) || (presence.getInt(saved) & 0x40) == 0)
                return null;
            index = choice.getInt(saved);
            if (index != restoredIndex.getInt(snapshot)) return null;
        } else return null;
        if (index < 0 || index >= size) return null;
        return id(tripAt.invoke(routes, index));
    }

    String id(Object trip) throws ReflectiveOperationException {
        if (trip == null) return null;
        String id = (String) tripId.invoke(trip);
        return NativeRouteResponse.navigationTripProvider(id) != null ? id : null;
    }
}
