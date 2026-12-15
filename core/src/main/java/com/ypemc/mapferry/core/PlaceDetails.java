package com.ypemc.mapferry.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Optional attributes from an exact-ID detail response. Empty values mean the provider omitted them. */
public final class PlaceDetails {
    public static final PlaceDetails EMPTY = new PlaceDetails("", "", "", Double.NaN, -1, Collections.emptyList());

    public final String category, phone, openingHours;
    public final double rating;
    public final int reviewCount;
    public final List<String> photoUrls;

    public PlaceDetails(String category, String phone, String openingHours, double rating, int reviewCount,
                        List<String> photoUrls) {
        this.category = category;
        this.phone = phone;
        this.openingHours = openingHours;
        this.rating = rating;
        this.reviewCount = reviewCount;
        this.photoUrls = Collections.unmodifiableList(new ArrayList<>(photoUrls));
    }

    static PlaceDetails fromAmap(JSONObject row) {
        JSONObject business = row.optJSONObject("business");
        String hours = text(business, "opentime_week");
        String today = text(business, "opentime_today");
        if (hours.isEmpty() && !today.isEmpty()) hours = "今天 " + today;
        List<String> photos = new ArrayList<>();
        JSONArray array = row.optJSONArray("photos");
        if (array == null) {
            addPhoto(photos, row.optJSONObject("photos"));
        } else {
            for (int i = 0; i < array.length() && photos.size() < 8; i++) addPhoto(photos, array.optJSONObject(i));
        }
        return new PlaceDetails(category(text(row, "type")), text(business, "tel"), hours,
                rating(business, "rating"), -1, photos);
    }

    static PlaceDetails fromBaidu(JSONObject row) {
        JSONObject detail = row.optJSONObject("detail_info");
        String category = text(detail, "classified_poi_tag");
        if (category.isEmpty()) category = text(detail, "tag");
        double count = detail == null ? -1 : detail.optDouble("comment_num", -1);
        int reviewCount = count >= 0 && count <= Integer.MAX_VALUE && count == Math.floor(count) ? (int) count : -1;
        return new PlaceDetails(category(category), text(row, "telephone"), text(detail, "shop_hours"),
                rating(detail, "overall_rating"), reviewCount, Collections.emptyList());
    }

    private static String text(JSONObject row, String key) {
        Object value = row == null ? null : row.opt(key);
        if (!(value instanceof String)) return "";
        String result = ((String) value).trim();
        return result.length() <= 1024 ? result : "";
    }

    // Use the most specific level of the primary classification, e.g. 餐饮服务;咖啡厅.
    private static String category(String value) {
        String first = value.split("\\|", 2)[0];
        String[] levels = first.split(";");
        return levels.length > 0 ? levels[levels.length - 1].trim() : "";
    }

    private static double rating(JSONObject detail, String key) {
        double value = detail == null ? Double.NaN : detail.optDouble(key, Double.NaN);
        return value > 0 && value <= 5 ? value : Double.NaN;
    }

    private static void addPhoto(List<String> photos, JSONObject photo) {
        String raw = text(photo, "url");
        if (raw.isEmpty()) return;
        try {
            URI uri = new URI(raw);
            if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getPort() != -1
                    || uri.getRawQuery() != null || uri.getRawFragment() != null) return;
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            if (!host.equals("store.is.autonavi.com") && !host.equals("aos-cdn-image.amap.com")
                    && !host.equals("aos-comment.amap.com")) return;
            if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) return;
            if (uri.getRawPath().length() < 2) return;
            String url = "https://" + host + uri.getRawPath();
            if (!photos.contains(url)) photos.add(url);
        } catch (URISyntaxException malformed) {
            // Keep the textual details when a photo cannot be loaded.
        }
    }
}
