package com.ypemc.mapferry.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Photon supports both explicit text search and opt-in type-ahead. All GeoJSON is WGS84. */
final class Photon {
    private static final String BASE = "https://photon.komoot.io/";

    private Photon() {}

    static List<Place> search(PlaceSearch client, String query, String fixedCity, Coordinates center, boolean suggest)
            throws IOException {
        // Photon has no city_limit. Include the municipality in a fixed-city query
        // and independently require the returned administrative area to match.
        String city = fixedCity == null || "全国".equals(fixedCity) ? "" : fixedCity.trim();
        String text = city.isEmpty() || query.contains(shortName(city)) ? query : query + " " + city;
        String url = BASE + "api?lang=default&countrycode=cn&limit=" + (suggest ? 10 : 20)
                + "&q=" + PlaceSearch.encode(text);
        if (city.isEmpty() && center != null) url += "&" + location(center);
        JSONArray rows = features(client.fetch(url));
        List<Place> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < rows.length() && results.size() < 10; i++) {
            JSONObject row = rows.optJSONObject(i);
            Coordinates point = point(row);
            if (point == null) continue;
            JSONObject props = row.optJSONObject("properties");
            if (!city.isEmpty() && !shortName(city).equals(shortName(municipality(props)))) continue;
            String name = string(props, "name");
            if (name.isEmpty()) {
                name = string(props, "street") + string(props, "housenumber");
                if (name.isEmpty()) continue;
            }
            String type = string(props, "osm_type");
            String number = props.optString("osm_id", "");
            String id = type.matches("[NWR]") && number.matches("[1-9][0-9]{0,18}") ? type + number : "";
            if (!id.isEmpty() && !seen.add(id)) continue;
            results.add(Place.osm(id, name, address(props, name), point, category(props)));
        }
        return results;
    }

    static String city(PlaceSearch client, Coordinates center) throws IOException {
        JSONArray rows = features(client.fetch(BASE + "reverse?lang=default&limit=1&" + location(center)));
        JSONObject row = rows.optJSONObject(0);
        return point(row) == null ? "" : municipality(row.optJSONObject("properties"));
    }

    private static String location(Coordinates center) {
        if (!RoutePlanner.isMainlandEndpoint(center)) throw new IllegalArgumentException("无法确认参考位置。");
        Coordinates wgs = center.toWgs84();
        return String.format(Locale.ROOT, "lat=%.6f&lon=%.6f", wgs.latitude, wgs.longitude);
    }

    private static JSONArray features(String body) throws SearchException {
        try {
            JSONObject json = new JSONObject(body);
            if ("FeatureCollection".equals(json.optString("type"))) return json.getJSONArray("features");
        } catch (JSONException malformed) {
            // Do not include the query, URL or the server's reply in the error.
        }
        throw new SearchException("无法读取 OpenStreetMap 的地点信息。");
    }

    private static Coordinates point(JSONObject row) {
        if (row == null) return null;
        JSONObject props = row.optJSONObject("properties"), geometry = row.optJSONObject("geometry");
        if (props == null || !"CN".equalsIgnoreCase(string(props, "countrycode"))
                || geometry == null || !"Point".equals(geometry.optString("type"))) return null;
        JSONArray pair = geometry.optJSONArray("coordinates");
        if (pair == null || pair.length() < 2) return null;
        double lon = pair.optDouble(0), lat = pair.optDouble(1);
        return MainlandRegion.containsLocation(lat, lon, 1) ? Coordinates.wgs84(lat, lon) : null;
    }

    private static String string(JSONObject p, String field) {
        return p.opt(field) instanceof String s ? s.trim() : "";
    }

    private static String municipality(JSONObject p) {
        String state = string(p, "state");
        if (state.equals("北京市") || state.equals("天津市") || state.equals("上海市") || state.equals("重庆市")) {
            return state;
        }
        String city = string(p, "city");
        if (!city.isEmpty()) return city;
        String county = string(p, "county");
        if (county.endsWith("市")) return county;
        return "city".equals(p.optString("type")) ? string(p, "name") : "";
    }

    private static String shortName(String city) {
        return city.endsWith("市") && city.length() > 1 ? city.substring(0, city.length() - 1) : city;
    }

    private static String address(JSONObject p, String name) {
        Set<String> fields = new LinkedHashSet<>();
        for (String key : new String[]{"state", "city", "county", "district", "street", "housenumber"}) {
            String value = string(p, key);
            if ("housenumber".equals(key) && value.matches("[0-9]+")) value += "号";
            if (!value.isEmpty() && !value.equals(name)) fields.add(value);
        }
        return String.join("", fields);
    }

    private static String category(JSONObject p) {
        return switch (string(p, "osm_value")) {
            case "tower" -> "塔";
            case "train_station" -> "车站建筑";
            case "stop", "stop_position" -> "停靠站";
            case "platform" -> "站台";
            case "city_gate" -> "城门";
            case "monument" -> "纪念碑";
            case "restaurant", "fast_food" -> "餐厅";
            case "cafe" -> "咖啡馆";
            case "station" -> "车站";
            case "subway_entrance" -> "地铁出入口";
            case "bus_stop" -> "公交站";
            case "park" -> "公园";
            case "museum" -> "博物馆";
            case "attraction" -> "景点";
            case "hotel" -> "酒店";
            case "hospital" -> "医院";
            case "school" -> "学校";
            case "university" -> "大学";
            case "supermarket" -> "超市";
            default -> "building".equals(string(p, "osm_key")) ? "建筑" : "";
        };
    }
}
