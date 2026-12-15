package com.ypemc.mapferry.hook;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.function.Consumer;

import com.ypemc.mapferry.ipc.SearchClient;

/** Encodes the typed suggestion service's crbx response. Maps decodes it into its own rows. */
final class NativeSuggestionsModel {
    final int placePin;
    private final Object emptyResponse;
    private final Method parse;
    private final Field responsePage, candidates, detailTemplate, anchor;

    NativeSuggestionsModel(HostSymbols symbols) throws ReflectiveOperationException {
        Class<?> message = symbols.type("cnrh");
        Object icon = symbols.enumValue("cooh", "PLACE_PIN");
        placePin = (int) symbols.method(symbols.type("cooh"), "getNumber").invoke(icon);
        if (placePin <= 0) throw new ReflectiveOperationException("Unsupported Maps suggestion icon");
        Class<?> response = symbols.type("crbx"), page = symbols.type("crbv");
        emptyResponse = symbols.field(response, "a").get(null);
        responsePage = symbols.field(response, "c");
        candidates = symbols.field(page, "b");
        detailTemplate = HostSymbols.mutableField(symbols.type("crbw"), symbols.type("cfts"));
        anchor = HostSymbols.mutableField(detailTemplate.getType(), symbols.type("cefu"));
        parse = symbols.method(message, "parseFrom", message, byte[].class);
    }

    static boolean isRouteEndpoint(Enum<?> source) {
        return "START_LOCATION".equals(source.name()) || "END_LOCATION".equals(source.name());
    }

    Object build(boolean routeEndpoint, List<SearchClient.Result> places) throws ReflectiveOperationException {
        NativePlaceResponse.Wire page = new NativePlaceResponse.Wire();
        for (SearchClient.Result place : places) page.message(1, candidate(place, routeEndpoint));
        NativePlaceResponse.Wire response = new NativePlaceResponse.Wire();
        response.message(1, page);
        Object result = parse.invoke(null, emptyResponse, response.toByteArray());
        if (candidates(result).size() != places.size()) throw new ReflectiveOperationException("Missing suggestions");
        return result;
    }

    List<?> candidates(Object response) throws IllegalAccessException {
        return (List<?>) candidates.get(responsePage.get(response));
    }

    // A coordinate-only selection reuses the very same cefu object. Record it for
    // the existing selected-pin renderer, without retaining the editor or row.
    void coordinatePoints(Object response, List<SearchClient.Result> places, Consumer<Object> remember)
            throws IllegalAccessException {
        List<?> rows = candidates(response);
        for (int i = 0; i < rows.size(); i++) {
            if (NativePlaceResponse.featureId(places.get(i).alias) != null) continue;
            Object point = anchor.get(detailTemplate.get(rows.get(i)));
            if (point != null) remember.accept(point);
        }
    }

    private NativePlaceResponse.Wire candidate(SearchClient.Result item, boolean routeEndpoint) {
        if (item.name == null || item.name.trim().isEmpty() || !(item.latitude >= -90 && item.latitude <= 90
                && item.longitude >= -180 && item.longitude <= 180)) throw new IllegalArgumentException("Invalid suggestion");
        NativePlaceResponse.Wire text = new NativePlaceResponse.Wire();
        text.text(1, item.name); // crgd.d: query text, also used by the native fill-in arrow
        text.text(2, item.name); // crgd.e: primary display text
        if (item.address != null && !item.address.isEmpty()) text.text(15, item.address);
        text.integer(19, placePin);
        NativePlaceResponse.Wire suggestion = new NativePlaceResponse.Wire();
        suggestion.message(1, text);
        if (routeEndpoint) {
            suggestion.message(7, waypoint(item));
        } else {
            // Maps consumes the detail template when the user opens this row. With
            // no usable POI ID the same template opens a named coordinate card.
            NativePlaceResponse.Wire point = new NativePlaceResponse.Wire();
            point.number(2, item.longitude);
            point.number(3, item.latitude);
            NativePlaceResponse.Wire detail = new NativePlaceResponse.Wire();
            String id = NativePlaceResponse.featureId(item.alias);
            if (id != null) {
                detail.text(1, id);
                detail.message(38, NativePlaceResponse.featureReference(id));
            }
            detail.text(2, item.name);
            detail.message(10, point);
            suggestion.message(6, detail);
        }
        return suggestion;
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
