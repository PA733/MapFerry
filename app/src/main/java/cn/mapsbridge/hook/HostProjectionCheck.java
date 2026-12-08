package cn.mapsbridge.hook;

import java.util.Collections;
import java.util.List;

import cn.mapsbridge.ipc.SearchClient;

/** Exercise the production encoders and the installed host's actual parser before enabling a relocated profile. */
final class HostProjectionCheck {
    static void verify(HostSymbols symbols, NativePlaceResponse responses) throws ReflectiveOperationException {
        SearchClient.Result sample = new SearchClient.Result("fixture", "广州塔", "阅江西路", 23.106, 113.325, Double.NaN);
        List<SearchClient.Result> places = Collections.singletonList(sample);
        Object response = responses.build(sample.name, places, 0, 0, false);
        Class<?> resultType = symbols.type("crbs");
        List<?> rows = (List<?>) symbols.field(resultType, "d").get(response);
        require(rows != null && rows.size() == 1 && !symbols.field(resultType, "e").getBoolean(response));
        Object row = rows.get(0);
        Class<?> rowType = symbols.type("cqyu");
        require(sample.name.equals(symbols.field(rowType, "l").get(row)));
        require(Collections.singletonList(sample.address).equals(symbols.field(rowType, "s").get(row)));
        Object point = symbols.field(rowType, "g").get(row);
        Class<?> pointType = symbols.type("cefu");
        require(pointType.isInstance(point) && sample.latitude == symbols.field(pointType, "d").getDouble(point)
                && sample.longitude == symbols.field(pointType, "c").getDouble(point));

        verifySuggestions(symbols, sample);
    }

    static void verifySuggestions(HostSymbols symbols, SearchClient.Result sample) throws ReflectiveOperationException {
        Object mode = symbols.enumValue("aypz", "SEARCH");
        symbols.enumValue("aypo", "HOMESCREEN_SEARCH");
        symbols.enumValue("ayps", "ENTER_KEY");
        symbols.enumValue("ayps", "SEARCH_FOR_QUERY_SUGGESTION");
        NativeSuggestionsModel suggestions = new NativeSuggestionsModel(symbols);
        NativeSuggestionsModel.Page page = suggestions.build(mode, sample.name, Collections.singletonList(sample));
        require(page.places.size() == 1);
        Object suggestion = page.places.keySet().iterator().next();
        Object payload = symbols.field(symbols.type("ayqj"), "c").get(suggestion);
        Object descriptor = symbols.field(symbols.type("crbw"), "c").get(payload);
        Class<?> textType = symbols.type("crgd");
        require(sample.name.equals(symbols.field(textType, "d").get(descriptor))
                && sample.name.equals(symbols.field(textType, "e").get(descriptor))
                && symbols.field(textType, "l").getInt(descriptor) == suggestions.placePin);
    }

    private static void require(boolean matches) throws ReflectiveOperationException {
        if (!matches) throw new ReflectiveOperationException("Unsupported Maps place response");
    }
}
