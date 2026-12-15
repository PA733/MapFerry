package com.ypemc.mapferry.core;

import android.content.Context;
import android.os.Process;
import android.os.UserManager;

import java.io.IOException;
import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.List;

/** Offline responses for the temporary Android user's instrumented Maps build. */
public final class FixturePois {
    private static final long USER_SERIAL = __FIXTURE_USER_SERIAL__L;

    private record Poi(String id, String name, String address, double latitude, double longitude) {
        String amapJson() {
            // All fields below are fixed literals in the fixture, including the synthetic provider ID.
            return "{\"id\":\"" + id + "\",\"name\":\"" + name + "\",\"address\":\"" + address
                    + "\",\"adcode\":\"440100\",\"location\":\"" + longitude + "," + latitude + "\"}";
        }
    }

    // Each synthetic point is a fixed offset from the public Canton Tower fixture (GCJ-02).
    private static final Poi TOWER = new Poi("fixture-amap-tower", "广州塔", "阅江西路（试验地址）",
            23.10646, 113.32452);
    private static final Poi A = new Poi("fixture-amap-a", "虚构门店 A", "试验地址 A",
            TOWER.latitude + 0.001, TOWER.longitude - 0.001);
    private static final Poi B = new Poi("fixture-amap-b", "虚构门店 B", "试验地址 B",
            TOWER.latitude - 0.001, TOWER.longitude + 0.001);
    private static final Poi[] PLACES = {TOWER, A, B};

    public static boolean enabled(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        return users != null && !users.isSystemUser()
                && users.getSerialNumberForUser(Process.myUserHandle()) == USER_SERIAL;
    }

    public static boolean supportsQuery(String query) {
        if ("星巴克".equals(query)) return true;
        for (Poi poi : PLACES) if (poi.name.equals(query)) return true;
        return false;
    }

    public static PlaceSearch search(Context context) {
        return enabled(context) ? new PlaceSearch(FixturePois::response) : new PlaceSearch();
    }

    static String response(URL request) throws IOException {
        if (!"https".equals(request.getProtocol()) || !"restapi.amap.com".equals(request.getHost()))
            throw new IOException("Unsupported fixture provider");
        List<String> rows = new ArrayList<>();
        if ("/v5/place/text".equals(request.getPath())) {
            String query = parameter(request, "keywords");
            for (Poi poi : PLACES) {
                if (poi.name.equals(query) || ("星巴克".equals(query) && poi != TOWER)) rows.add(poi.amapJson());
            }
        } else if ("/v5/place/detail".equals(request.getPath())) {
            String id = parameter(request, "id");
            for (Poi poi : PLACES) if (poi.id.equals(id)) rows.add(poi.amapJson());
        } else {
            throw new IOException("Unsupported fixture endpoint");
        }
        return "{\"status\":\"1\",\"pois\":[" + String.join(",", rows) + "]}";
    }

    private static String parameter(URL url, String key) throws IOException {
        if (url.getQuery() != null) {
            for (String field : url.getQuery().split("&")) {
                if (field.startsWith(key + "=")) return URLDecoder.decode(field.substring(key.length() + 1), "UTF-8");
            }
        }
        throw new IOException("Missing fixture input");
    }

    private FixturePois() {}
}
