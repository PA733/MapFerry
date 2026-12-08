package dev.mapsbridge.core;

import java.io.IOException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class NearbySearchTest {
    private static final Coordinates CENTER = Coordinates.gcj02(39.910634, 116.403672);
    private static final String QUERY = "测试 50% & A+B/路";
    private static final String KEY = "public fixture";
    private static final String SIGNING_KEY = "dummy%/salt+";

    public static void main(String[] args) throws Exception {
        checkRequests();
        for (Provider provider : List.of(Provider.AMAP, Provider.BAIDU)) {
            checkDistanceAndOrder(provider);
            checkLimit(provider);
            checkNoEligible(provider);
            checkServiceError(provider);
        }
        checkSample();
    }

    private static void checkRequests() throws IOException {
        // Same physical point as CENTER. The published Beijing coordinates also exercise
        // WGS84 handset locations, six-decimal rounding and provider-specific axis order.
        Coordinates handset = Coordinates.wgs84(39.909230, 116.397428);
        PlaceSearch amap = new PlaceSearch(url -> {
            require(url.getProtocol().equals("https") && url.getHost().equals("restapi.amap.com")
                    && url.getPath().equals("/v5/place/around"), "AMap nearby endpoint");
            require(params(url).equals(Map.of(
                    "location", "116.403672,39.910634", "radius", "5000", "sortrule", "distance",
                    "page_size", "25", "page_num", "1", "keywords", QUERY, "key", KEY)),
                    "AMap nearby parameters");
            return response(Provider.AMAP, List.of());
        });
        require(amap.searchNear(Provider.AMAP, handset, QUERY, KEY, SIGNING_KEY).isEmpty(), "AMap empty");

        // Calculated independently with Python urllib.parse.urlencode, quote_plus and hashlib.
        String expected = "/place/v3/around?location=39.910634%2C116.403672&coord_type=2&ret_coordtype=gcj02ll"
                + "&radius=5000&radius_limit=true&filter=sort_name%3Adistance%7Csort_rule%3A1"
                + "&extensions_adcode=true&page_size=20&page_num=0&output=json"
                + "&query=%E6%B5%8B%E8%AF%95+50%25+%26+A%2BB%2F%E8%B7%AF&ak=public+fixture";
        for (boolean signed : List.of(false, true)) {
            PlaceSearch baidu = new PlaceSearch(url -> {
                require(url.getProtocol().equals("https") && url.getHost().equals("api.map.baidu.com"),
                        "Baidu HTTPS host");
                String target = signed ? expected + "&sn=657af33980ac2be26dbeae5e0716dd05" : expected;
                require(url.getFile().equals(target), "Baidu encoded nearby request target");
                return response(Provider.BAIDU, List.of());
            });
            require(baidu.searchNear(Provider.BAIDU, CENTER, QUERY, KEY, signed ? SIGNING_KEY : "")
                    .isEmpty(), "Baidu empty");
        }
    }

    private static Map<String, String> params(URL url) {
        Map<String, String> params = new HashMap<>();
        for (String pair : url.getQuery().split("&")) {
            String[] parts = pair.split("=", 2);
            String value = URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
            require(params.put(parts[0], value) == null, "Duplicate query parameter");
        }
        return params;
    }

    private static void checkDistanceAndOrder(Provider provider) throws IOException {
        // Provider distances are deliberately misleading. At Beijing's latitude 0.011°
        // east is nearer than 0.010° north. Tied POIs preserve the response order.
        List<String> rows = List.of(
                row(provider, "north", .010, 0, "110101", 0),
                row(provider, "tie-z", 0, .011, "110101", 999999),
                row(provider, "tie-a", 0, .011, "110101", 0),
                row(provider, "outside", .0453, 0, "110101", 0),
                row(provider, "inside", .0447, 0, "110101", 999999),
                row(provider, "unknown-region", 0, 0, "", 0),
                row(provider, "center", 0, 0, "110101", 999999));
        List<Place> places = search(provider, rows);
        require(ids(places).equals(List.of("center", "tie-z", "tie-a", "north", "inside")),
                provider + " geographic order and five-kilometre limit");
        require(places.get(0).distanceMeters == 0 && places.get(1).distanceMeters > 900
                && places.get(1).distanceMeters < 980 && places.get(4).distanceMeters < 5000,
                provider + " distances in metres relative to the query center");
    }

    private static void checkLimit(Provider provider) throws IOException {
        List<String> rows = new ArrayList<>();
        for (int i = 12; i > 0; i--) {
            rows.add(row(provider, "p" + i, i * .001, 0, "110101", 0));
        }
        require(ids(search(provider, rows)).equals(List.of(
                "p1", "p2", "p3", "p4", "p5", "p6", "p7", "p8", "p9", "p10")),
                provider + " top ten after geographic filtering and sorting");
    }

    private static void checkNoEligible(Provider provider) throws IOException {
        require(search(provider, List.of(row(provider, "far", 1, 1, "110101", 1))).isEmpty(),
                provider + " all POIs outside radius");
        require(search(provider, List.of(row(provider, "excluded", 0, 0, "810001", 0))).isEmpty(),
                provider + " all POIs outside mainland scope");
    }

    private static void checkServiceError(Provider provider) throws IOException {
        String error = provider == Provider.AMAP ? "{\"status\":\"0\",\"infocode\":\"10001\"}"
                : "{\"status\":302}";
        PlaceSearch failed = new PlaceSearch(url -> error);
        try {
            failed.searchNear(provider, CENTER, QUERY, KEY, SIGNING_KEY);
        } catch (SearchException expected) {
            require(expected.getMessage().contains(provider == Provider.AMAP ? "10001" : "302"),
                    provider + " exposes a safe service error code");
            return;
        }
        throw new AssertionError(provider + " authentication failure returned no results");
    }

    private static void checkSample() throws IOException {
        PlaceSearch offline = new PlaceSearch(url -> { throw new AssertionError("Unexpected network access"); });
        List<Place> beijing = offline.searchNear(Provider.SAMPLE, CENTER, "北京", null, null);
        require(ids(beijing).equals(List.of("tiananmen", "beijing-station")), "Offline Beijing order");
        require(offline.searchNear(Provider.SAMPLE, Coordinates.gcj02(31.237678, 121.504188),
                "北京站", null, null).isEmpty(), "No nearby Beijing sample in Shanghai");
    }

    private static List<Place> search(Provider provider, List<String> rows) throws IOException {
        return new PlaceSearch(url -> response(provider, rows)).searchNear(provider, CENTER, QUERY, KEY, null);
    }

    private static String response(Provider provider, List<String> rows) {
        String prefix = provider == Provider.AMAP ? "{\"status\":\"1\",\"pois\":["
                : "{\"status\":0,\"results\":[";
        return prefix + String.join(",", rows) + "]}";
    }

    private static String row(Provider provider, String id, double latOffset, double lonOffset,
                              String adcode, int reportedDistance) {
        double lat = CENTER.latitude + latOffset;
        double lon = CENTER.longitude + lonOffset;
        String fields = provider == Provider.AMAP
                ? "\"id\":\"" + id + "\",\"location\":\"" + lon + "," + lat + "\",\"distance\":" + reportedDistance
                : "\"uid\":\"" + id + "\",\"location\":{\"lat\":" + lat + ",\"lng\":" + lon
                        + "},\"detail_info\":{\"distance\":" + reportedDistance + "}";
        return "{" + fields + ",\"name\":\"测试地点\",\"adcode\":\"" + adcode + "\"}";
    }

    private static List<String> ids(List<Place> places) {
        List<String> ids = new ArrayList<>();
        for (Place place : places) ids.add(place.id);
        return ids;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
