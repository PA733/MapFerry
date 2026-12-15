package com.ypemc.mapferry.core;

import java.io.IOException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/** Exercises provider autocomplete independently of submitted place searches. */
public final class PlaceSuggestionTest {
    private static final String QUERY = "万象城广州 & A+B";
    private static final String CITY = "北京市";
    private static final String KEY = "public fixture";
    private static final String SIGNING_KEY = "test%/salt+";
    private static final Coordinates HANDSET = Coordinates.wgs84(39.909230, 116.397428);

    public static void main(String[] args) throws IOException {
        for (Provider provider : List.of(Provider.AMAP, Provider.BAIDU)) {
            explicitCity(provider);
            providerRequestAndRankedRows(provider);
            nationalWithoutLocation(provider);
            unresolvedCityWithAuthorizedLocation(provider);
            invalidAndEmptyResponses(provider);
            emptyInputDoesNotSend(provider);
        }
    }

    private static void providerRequestAndRankedRows(Provider provider) throws IOException {
        boolean amap = provider == Provider.AMAP;
        PlaceSearch search = new PlaceSearch(url -> {
            Map<String, String> params = PlaceSearchTest.params(url);
            require("https".equals(url.getProtocol()), "HTTPS endpoint");
            if (amap) {
                require("restapi.amap.com".equals(url.getHost()) && "/v3/assistant/inputtips".equals(url.getPath()),
                        "AMap input tips endpoint");
                require("poi".equals(params.get("datatype")), "POI type filter");
                require(CITY.equals(params.get("city")) && "false".equals(params.get("citylimit")),
                        "An authorized location should prefer the handset city and allow cross-city suggestions");
                require("116.403672,39.910634".equals(params.get("location")), "GCJ longitude,latitude for AMap");
                require(!params.containsKey("sn"), "Do not send Baidu signature to AMap");
            } else {
                require("api.map.baidu.com".equals(url.getHost()) && "/place/v3/suggestion".equals(url.getPath()),
                        "Baidu suggestion endpoint");
                require(CITY.equals(params.get("region")) && "false".equals(params.get("region_limit")),
                        "An authorized location should prefer the handset city and allow cross-city suggestions");
                require("true".equals(params.get("extensions_adcode")) && "gcj02ll".equals(params.get("ret_coordtype")),
                        "Administrative code and GCJ-02 output requested");
                require("2".equals(params.get("coord_type")) && "39.910634,116.403672".equals(params.get("location")),
                        "GCJ latitude,longitude for Baidu");
                checkSignature(url);
            }
            require(QUERY.equals(params.get(amap ? "keywords" : "query")), "Typed query correctly encoded");
            require(KEY.equals(params.get(amap ? "key" : "ak")), "Key correctly encoded");

            List<String> rows = new ArrayList<>();
            rows.add("{\"name\":\"纯联想词\"}");
            rows.add(row(amap, "", "110101", 116.4, 39.9));
            rows.add(row(amap, "outside", "810101", 114.16, 22.28));
            rows.add(row(amap, "no-code", "", 116.4, 39.9));
            rows.add(row(amap, "invalid", "110101", 181, 39.9));
            rows.add(row(amap, "zero", "110101", 0, 0));
            rows.add(row(amap, "poi-12", "110101", 116.12, 39.9));
            for (int i = 12; i >= 1; i--) rows.add(row(amap, "poi-" + i, "110101", 116 + i / 100.0, 39.9));
            return response(amap, rows);
        });
        List<Place> places = search.suggest(provider, CITY, HANDSET, QUERY, KEY, SIGNING_KEY);
        require(places.size() == 10, "Up to ten valid places");
        for (int i = 0; i < places.size(); i++) {
            Place place = places.get(i);
            int position = 12 - i;
            require(("poi-" + position).equals(place.id), "Provider ranking after filtering");
            require(place.provider == provider && place.coordinates.crs == Coordinates.Crs.GCJ02, "Provider and CRS");
            require(place.coordinates.latitude == 39.9 && place.coordinates.longitude == 116 + position / 100.0,
                    "POI coordinate order");
            require(place.name.equals("地点 " + place.id) && place.address.equals("示例地址"), "Displayed POI fields");
        }
    }

    private static void explicitCity(Provider provider) throws IOException {
        boolean amap = provider == Provider.AMAP;
        PlaceSearch search = new PlaceSearch(url -> {
            Map<String, String> params = PlaceSearchTest.params(url);
            require(CITY.equals(params.get(amap ? "city" : "region"))
                            && "true".equals(params.get(amap ? "citylimit" : "region_limit")),
                    "An explicitly configured city should constrain suggestions");
            require(!params.containsKey("location"), "No handset position when a city is configured");
            return response(amap, List.of(row(amap, "beijing", "110101", 116.43, 39.90)));
        });
        require(search.suggest(provider, CITY, null, QUERY, KEY, null).size() == 1,
                "A configured city works without a handset position");
    }

    private static void checkSignature(URL url) {
        String target = url.getFile();
        require(!target.contains(SIGNING_KEY) && !target.contains("&sk="), "Signing key must stay local");
        int index = target.lastIndexOf("&sn=");
        require(index > 0, "Signed request");
        String material = URLEncoder.encode(target.substring(0, index) + SIGNING_KEY, StandardCharsets.UTF_8);
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(material.getBytes(StandardCharsets.UTF_8));
            require(target.substring(index + 4).equals(HexFormat.of().formatHex(digest)), "SN signs the exact target");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new AssertionError(unavailable);
        }
    }

    private static void nationalWithoutLocation(Provider provider) throws IOException {
        boolean amap = provider == Provider.AMAP;
        PlaceSearch search = new PlaceSearch(url -> {
            Map<String, String> params = PlaceSearchTest.params(url);
            require(!params.containsKey("location") && !params.containsKey("coord_type"), "No device point");
            if (amap) {
                require(!params.containsKey("city") && !"true".equals(params.get("citylimit")), "Nationwide AMap");
            } else {
                require("全国".equals(params.get("region")) && !"true".equals(params.get("region_limit")),
                        "Nationwide Baidu");
                require(!params.containsKey("sn"), "Unsigned Baidu configuration");
            }
            return response(amap, List.of());
        });
        require(search.suggest(provider, "", null, QUERY, KEY, null).isEmpty(), "Empty successful response");
    }

    private static void emptyInputDoesNotSend(Provider provider) throws IOException {
        PlaceSearch search = new PlaceSearch(url -> { throw new AssertionError("Unexpected network call"); });
        require(search.suggest(provider, CITY, HANDSET, "  ", KEY, null).isEmpty(), "Empty input clears suggestions");
    }

    private static void unresolvedCityWithAuthorizedLocation(Provider provider) throws IOException {
        boolean amap = provider == Provider.AMAP;
        PlaceSearch search = new PlaceSearch(url -> {
            Map<String, String> params = PlaceSearchTest.params(url);
            if (amap) {
                require(!params.containsKey("city") && !params.containsKey("location"),
                        "AMap ignores location without a city");
            } else {
                require("全国".equals(params.get("region")) && "false".equals(params.get("region_limit")),
                        "Unresolved city must not restrict to a guessed Baidu city");
                require("39.910634,116.403672".equals(params.get("location")), "Authorized Baidu ranking center");
                checkSignature(url);
            }
            return response(amap, List.of());
        });
        require(search.suggest(provider, null, HANDSET, QUERY, KEY, SIGNING_KEY).isEmpty(), "Unresolved city");
    }

    private static void invalidAndEmptyResponses(Provider provider) throws IOException {
        boolean amap = provider == Provider.AMAP;
        PlaceSearch noPlaces = new PlaceSearch(url -> response(amap, List.of("{\"name\":\"关键词提示\"}")));
        require(noPlaces.suggest(provider, CITY, null, QUERY, KEY, null).isEmpty(), "Keyword-only suggestions");
        for (String body : List.of("[]", amap ? "{\"status\":\"0\",\"infocode\":\"10001\",\"info\":\"SECRET\"}"
                                               : "{\"status\":211,\"message\":\"SECRET\"}")) {
            try {
                new PlaceSearch(url -> body).suggest(provider, CITY, null, QUERY, KEY, null);
            } catch (SearchException expected) {
                require(!expected.getMessage().contains("SECRET"), "Sanitized provider error");
                continue;
            }
            throw new AssertionError("Expected provider or malformed response error");
        }
    }

    private static String row(boolean amap, String id, String code, double lon, double lat) {
        String point = amap ? "\"id\":\"" + id + "\",\"location\":\"" + lon + "," + lat + "\""
                : "\"uid\":\"" + id + "\",\"location\":{\"lng\":" + lon + ",\"lat\":" + lat + "}";
        return "{" + point + ",\"name\":\"地点 " + id + "\",\"address\":\"示例地址\",\"adcode\":\"" + code + "\"}";
    }

    private static String response(boolean amap, List<String> rows) {
        return (amap ? "{\"status\":\"1\",\"tips\":[" : "{\"status\":0,\"results\":[")
                + String.join(",", rows) + "]}";
    }

    private static void require(boolean success, String message) {
        if (!success) throw new AssertionError(message);
    }
}
