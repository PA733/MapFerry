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
    // cooh.PLACE_PIN in Maps 26.49.00. The presenter maps this semantic icon to its
    // own themed drawable. All entries in this projection are selectable provider POIs.
    private static final int PLACE_PIN = 12;

    static final class Page {
        final Object response;
        final IdentityHashMap<Object, SearchClient.Result> places;

        Page(Object response, IdentityHashMap<Object, SearchClient.Result> places) {
            this.response = response;
            this.places = places;
        }
    }

    private final Object emptyRow;
    private final Method parseRow;
    private final Method immutableCopy;
    private final Constructor<?> update;

    NativeSuggestionsModel(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> row = loader.loadClass("ayqj");
        Class<?> message = loader.loadClass("cnrh");
        Class<?> list = loader.loadClass("com.google.common.collect.ImmutableList");
        emptyRow = row.getField("a").get(null);
        parseRow = message.getMethod("parseFrom", message, byte[].class);
        immutableCopy = list.getMethod("copyOf", Collection.class);
        update = loader.loadClass("ayod").getConstructor(loader.loadClass("aypz"), String.class,
                list, loader.loadClass("aypx"), boolean.class, loader.loadClass("clbv"));
    }

    Page build(Object source, String query, List<SearchClient.Result> suggestions)
            throws ReflectiveOperationException {
        List<Object> rows = new ArrayList<>(suggestions.size());
        IdentityHashMap<Object, SearchClient.Result> places = new IdentityHashMap<>();
        for (SearchClient.Result item : suggestions) {
            if (item.name == null || item.name.trim().isEmpty()) continue;
            NativePlaceResponse.Wire text = new NativePlaceResponse.Wire();
            text.text(1, item.name); // crgd.d: query text, also used by the native fill-in arrow
            text.text(2, item.name); // crgd.e: primary display text
            if (item.address != null && !item.address.isEmpty()) text.text(15, item.address);
            text.integer(19, PLACE_PIN); // crgd.l: native leading icon
            NativePlaceResponse.Wire suggestion = new NativePlaceResponse.Wire();
            suggestion.message(1, text); // crbw.c
            NativePlaceResponse.Wire row = new NativePlaceResponse.Wire();
            row.message(1, suggestion); // ayqj.c
            Object nativeRow = parseRow.invoke(null, emptyRow, row.toByteArray());
            rows.add(nativeRow);
            places.put(nativeRow, item);
        }
        // Like Maps' own local updates, this is a completed page with no remote logging tokens.
        Object response = update.newInstance(source, query, immutableCopy.invoke(null, rows), null, false, null);
        return new Page(response, places);
    }
}
