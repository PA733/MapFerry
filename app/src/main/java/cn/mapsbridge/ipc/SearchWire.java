package cn.mapsbridge.ipc;

import android.database.sqlite.SQLiteException;
import android.os.Bundle;

import java.util.ArrayList;
import java.util.Collections;

import dev.mapsbridge.core.PlaceDetails;
import dev.mapsbridge.core.PlaceSearch;
import dev.mapsbridge.core.Provider;

final class SearchWire {
    static final int QUERY = 1;
    static final int RESULTS = 2;
    static final int ERROR = 3;
    static final int REQUEST_CENTER = 4;
    static final int QUERY_WITH_CENTER = 5;
    static final int CANCEL = 6;
    static final int CHECK_SUGGESTIONS = 7;
    static final int REQUEST_SUGGESTION_TEXT = 8;
    static final int SUGGEST = 9;
    static final int RESOLVE_ALIAS = 10;
    static final int ALIAS_RESOLUTION = 11;
    static final int FETCH_ALIAS_DETAILS = 12;
    static final int PLACE_DETAILS = 13;
    static final int ALIAS_MISSING = 14;
    static final int PLAN_ROUTE = 15;
    static final int ROUTE_PLANS = 16;
    static final int REROUTE_AMAP_DRIVING = 17;
    static final int REROUTE_BAIDU_DRIVING = 18;
    static final int PLAN_NAVIGATION = 19;
    static final int PLAN_GUIDED_ROUTES = 20;
    static final int REROUTE_AMAP_NON_DRIVING = 21;
    static final int REROUTE_BAIDU_NON_DRIVING = 22;

    static boolean isRouteRequest(int kind) {
        return kind == PLAN_ROUTE || kind == PLAN_NAVIGATION || kind == PLAN_GUIDED_ROUTES || rerouteProvider(kind) != null;
    }

    static Provider rerouteProvider(int kind) {
        return switch (kind) {
            case REROUTE_AMAP_DRIVING, REROUTE_AMAP_NON_DRIVING -> Provider.AMAP;
            case REROUTE_BAIDU_DRIVING, REROUTE_BAIDU_NON_DRIVING -> Provider.BAIDU;
            default -> null;
        };
    }
    static final String ROUTE_MODES = "routeModes";
    static final String WANT_ROUTE_OUTCOMES = "wantRouteOutcomes";
    // Parallel to ROUTE_MODES. Positive values carry the provider's numeric error code.
    static final String ROUTE_OUTCOMES = "routeOutcomes";
    static final int ROUTE_AVAILABLE = 0;
    static final int ROUTE_NO_ROUTES = -1;
    static final int ROUTE_QUERY_FAILED = -2;
    static final String NAVIGATION_MODES = "navigationModes";
    static final String ROUTE_ENDPOINTS = "wgs84RouteEndpoints";
    static final String MAX_ROUTE_FORMAT = "maxRouteFormat";
    static final String ROUTES = "routesV1";
    static final String STYLED_ROUTES = "routesV2";
    static final String DETAILED_ROUTES = "routesV3";
    static final String MANEUVER_ROUTES = "routesV4";
    static final String ARRIVAL_ROUTES = "routesV5";
    static final String PROVIDER_ARRIVAL_ROUTES = "routesV6";
    static final String GUIDED_ROUTES = "routesV7";
    static final String TRANSFER_POINT_ROUTES = "routesV8";
    static final String SPARSE_STATION_ROUTES = "routesV9";
    static final int ROUTE_TIMEOUT_MS = 30_000;
    static final String MODULE = "cn.mapsbridge";
    static final String SERVICE = "cn.mapsbridge.ipc.SearchService";
    static final String MAPS = "com.google.android.apps.maps";
    static final String TEXT = "query";
    static final String SOURCE = "source";
    static final String PROVIDER = "provider";
    static final String ROWS = "places";
    static final String NAME = "name";
    static final String ADDRESS = "address";
    private static final String CARD_DETAILS = "placeCardDetails";
    static final String ID = "id";
    static final String WANT_ALIASES = "wantPlaceAliases";
    static final String WANT_SUGGESTION_ALIASES = "wantSuggestionAliases";
    static final String OPENED_SUGGESTION = "openedSuggestion";
    static final String ALIAS_HIGH = "placeAliasHigh";
    static final String ALIAS_LOW = "placeAliasLow";
    static final String ALIAS_DISPLAY_NAME = "alias_display_name";
    static final String LATITUDE = "wgs84Latitude";
    static final String LONGITUDE = "wgs84Longitude";
    static final String CENTER_AVAILABLE = "hasWgs84Center";
    static final String CENTER_LAT = "centerLatitude";
    static final String CENTER_LON = "centerLongitude";
    static final String SCOPE = "scope";
    static final String DISTANCE = "distanceMeters";
    static final String MESSAGE = "message";
    static final String SETTINGS = "settings";
    static final int MAX_CHARS = 80;
    static final int MAX_ID_CHARS = 200;
    static final int MAX_NAME_CHARS = 256;

    static boolean completeId(String id) {
        return PlaceSearch.supportsDetailId(id) && id.length() <= MAX_ID_CHARS;
    }

    static String completeDisplayName(String name) {
        return name != null && name.length() <= MAX_NAME_CHARS && !name.trim().isEmpty() ? name : null;
    }

    static void putDetails(Bundle row, PlaceDetails details) {
        Bundle card = new Bundle();
        card.putString("category", details.category);
        card.putString("phone", details.phone);
        card.putString("openingHours", details.openingHours);
        card.putDouble("rating", details.rating);
        card.putInt("reviewCount", details.reviewCount);
        card.putStringArrayList("photoUrls", new ArrayList<>(details.photoUrls));
        row.putBundle(CARD_DETAILS, card);
    }

    static PlaceDetails readDetails(Bundle row) {
        Bundle card = row.getBundle(CARD_DETAILS);
        if (card == null) return PlaceDetails.EMPTY;
        ArrayList<String> photos = card.getStringArrayList("photoUrls");
        return new PlaceDetails(card.getString("category", ""), card.getString("phone", ""),
                card.getString("openingHours", ""), card.getDouble("rating", Double.NaN),
                card.getInt("reviewCount", -1), photos == null ? Collections.emptyList() : photos);
    }

    interface AliasIssuer {
        PlaceAliasStore.Alias issue(Provider provider, String id, String displayName);
    }

    static void putPlaceId(Bundle data, Provider provider, String id, String displayName, AliasIssuer issuer) {
        if (id == null) id = "";
        if (issuer == null) {
            data.putString(ID, id.substring(0, Math.min(id.length(), MAX_ID_CHARS)));
        } else if (!completeId(id)) {
            // A prefix is not an identity. Keep unrepresentable rows available by name and coordinates.
            data.putString(ID, "");
        } else {
            data.putString(ID, id);
            try {
                putAlias(data, issuer.issue(provider, id, displayName));
            } catch (SQLiteException unavailable) {
                // Preserve the named coordinate even when a local ID is unavailable.
            }
        }
    }

    static void putAlias(Bundle data, PlaceAliasStore.Alias alias) {
        data.putLong(ALIAS_HIGH, alias.high);
        data.putLong(ALIAS_LOW, alias.low);
    }

    static PlaceAliasStore.Alias readAlias(Bundle data) {
        if (!(data.get(ALIAS_HIGH) instanceof Long high) || !(data.get(ALIAS_LOW) instanceof Long low)
                || high == 0 || low == 0) return null;
        return new PlaceAliasStore.Alias(high, low);
    }

    static Bundle aliasResolution(PlaceAliasStore.PlaceRef place) {
        Bundle data = new Bundle();
        if (place != null) {
            data.putString(PROVIDER, place.provider.name());
            data.putString(ID, place.poiId);
            if (place.displayName != null) data.putString(ALIAS_DISPLAY_NAME, place.displayName);
        }
        return data;
    }

    static PlaceAliasStore.PlaceRef readResolution(Bundle data) {
        if (data.isEmpty()) return null;
        String name = data.getString(PROVIDER);
        String id = data.getString(ID);
        if ((!Provider.AMAP.name().equals(name) && !Provider.BAIDU.name().equals(name))
                || id == null || id.trim().isEmpty()) {
            throw new IllegalArgumentException("Invalid place alias reply");
        }
        return new PlaceAliasStore.PlaceRef(Provider.valueOf(name), id,
                completeDisplayName(data.getString(ALIAS_DISPLAY_NAME)));
    }

    private SearchWire() {}
}
