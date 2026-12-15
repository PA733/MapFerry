package com.ypemc.mapferry.ipc;

import java.util.List;
import com.ypemc.mapferry.core.Coordinates;

/** The only service operation at this boundary returns a suggestion page. */
public final class SearchClient {
    public interface Listener {
        void whileCurrent(Runnable send);
        void onResults(String query, String provider, List<Result> rows);
        void onError(String query, String message, boolean needsSettings);
    }

    public static final class Result {
        public final com.ypemc.mapferry.core.PlaceDetails details = com.ypemc.mapferry.core.PlaceDetails.EMPTY;
        public final String name, id = "fixture", address = "";
        public final double latitude = 23.106, longitude = 113.325;
        public final PlaceAliasStore.Alias alias;
        public Result(String name, long low) {
            this.name = name;
            alias = low == 0 ? null : new PlaceAliasStore.Alias();
            if (alias != null) alias.low = low;
        }
    }

    public static Listener listener;
    public static boolean tickets;
    public SearchClient(Object context, Listener target) { listener = target; }
    public void suggest(String query, Coordinates center) { tickets = false; }
    public void suggestWithAliases(String query, Coordinates center) { tickets = true; }
    public void close() {}
    public static void reset() { listener = null; tickets = false; }
}
