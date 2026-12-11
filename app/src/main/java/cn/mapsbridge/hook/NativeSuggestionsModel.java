package cn.mapsbridge.hook;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;

import cn.mapsbridge.ipc.SearchClient;

/** Projects provider suggestions into the 26.49.00 typed-suggest renderer. */
final class NativeSuggestionsModel {
    final int placePin;

    static final class Page {
        final Object response;
        final IdentityHashMap<Object, SearchClient.Result> places;
        final boolean routeEndpoint;

        Page(Object response, IdentityHashMap<Object, SearchClient.Result> places, boolean routeEndpoint) {
            this.response = response;
            this.places = places;
            this.routeEndpoint = routeEndpoint;
        }
    }

    private final Object emptyRow;
    private final Method parseRow;
    private final Method immutableCopy;
    private final Constructor<?> update;

    NativeSuggestionsModel(HostSymbols symbols) throws ReflectiveOperationException {
        Class<?> row = symbols.type("ayqj");
        Class<?> message = symbols.type("cnrh");
        Class<?> list = symbols.type("com.google.common.collect.ImmutableList");
        Object icon = symbols.enumValue("cooh", "PLACE_PIN");
        placePin = (int) symbols.method(symbols.type("cooh"), "getNumber").invoke(icon);
        if (placePin <= 0) throw new ReflectiveOperationException("Unsupported Maps suggestion icon");
        emptyRow = symbols.field(row, "a").get(null);
        parseRow = symbols.method(message, "parseFrom", message, byte[].class);
        immutableCopy = symbols.method(list, "copyOf", Collection.class);
        update = symbols.constructor(symbols.type("ayod"), symbols.type("aypz"), String.class,
                list, symbols.type("aypx"), boolean.class, symbols.type("clbv"));
    }

    static boolean isRouteEndpoint(Enum<?> source) {
        return "START_LOCATION".equals(source.name()) || "END_LOCATION".equals(source.name());
    }

    Page build(Object source, String query, List<SearchClient.Result> suggestions)
            throws ReflectiveOperationException {
        List<Object> rows = new ArrayList<>(suggestions.size());
        IdentityHashMap<Object, SearchClient.Result> places = new IdentityHashMap<>();
        boolean routeEndpoint = isRouteEndpoint((Enum<?>) source);
        for (SearchClient.Result item : suggestions) {
            if (item.name == null || item.name.trim().isEmpty()) continue;
            Object nativeRow = row(item, routeEndpoint, null);
            rows.add(nativeRow);
            places.put(nativeRow, item);
        }
        // Like Maps' own local updates, this is a completed page with no remote logging tokens.
        Object response = update.newInstance(source, query, immutableCopy.invoke(null, rows), null, false, null);
        return new Page(response, places, routeEndpoint);
    }

    Object row(SearchClient.Result item, boolean routeEndpoint, String featureId)
            throws ReflectiveOperationException {
        NativePlaceResponse.Wire text = new NativePlaceResponse.Wire();
        text.text(1, item.name); // crgd.d: query text, also used by the native fill-in arrow
        text.text(2, item.name); // crgd.e: primary display text
        if (item.address != null && !item.address.isEmpty()) text.text(15, item.address);
        text.integer(19, placePin);
        NativePlaceResponse.Wire suggestion = new NativePlaceResponse.Wire();
        suggestion.message(1, text);
        if (routeEndpoint) suggestion.message(7, waypoint(item));
        if (featureId != null) {
            // aymr.au takes crbw.h as a native place-details template on an explicit tap.
            NativePlaceResponse.Wire point = new NativePlaceResponse.Wire();
            point.number(2, item.longitude);
            point.number(3, item.latitude);
            NativePlaceResponse.Wire detail = new NativePlaceResponse.Wire();
            detail.text(1, featureId);
            detail.text(2, item.name);
            detail.message(10, point);
            suggestion.message(6, detail);
        }
        NativePlaceResponse.Wire row = new NativePlaceResponse.Wire();
        row.message(1, suggestion);
        return parseRow.invoke(null, emptyRow, row.toByteArray());
    }

    // The native route picker reads the WGS84 waypoint and owns the index being edited.
    private static NativePlaceResponse.Wire waypoint(SearchClient.Result item) {
        NativePlaceResponse.Wire point = new NativePlaceResponse.Wire();
        point.number(3, item.latitude);
        point.number(4, item.longitude);
        NativePlaceResponse.Wire waypoint = new NativePlaceResponse.Wire();
        waypoint.text(1, item.name);
        waypoint.message(3, point);
        waypoint.text(4, item.name);
        return waypoint;
    }
}
