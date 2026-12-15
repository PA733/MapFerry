package com.ypemc.mapferry.core;

import java.io.IOException;
import java.util.Arrays;
import java.util.Map;

/** Fixed public viewport. No address, phone position or search text is input to this operation. */
final class MapPlacesTest {
    private static final RoadTile AREA = new RoadTile(16, 53957, 24832);
    private static final String AMAP = """
            {"status":"1","pois":[
              {"id":"1","name":"测试馆","address":"甲入口","type":"科教;图书馆","adcode":"110101","location":"116.39740,39.90870"},
              {"id":"1","name":"重复","adcode":"110101","location":"116.39740,39.90870"},
              {"id":"2","name":"测试馆","address":"乙入口","adcode":"110101","location":"116.397400,39.90835"},
              {"id":"3","name":"其他区域","adcode":"110101","location":"117.34000,39.90870"},
              {"id":"4","name":"境外","adcode":"810000","location":"116.39740,39.90870"},
              {"id":"5|6","name":"复合","adcode":"110101","location":"116.39740,39.90870"}
            ]}
            """;
    private static final String BAIDU = """
            {"status":0,"results":[
              {"uid":"1","name":"测试馆","address":"甲入口","detail_info":{"tag":"科教;图书馆"},
                "adcode":110101,"location":{"lng":116.39740,"lat":39.90870}},
              {"uid":"1","name":"重复","adcode":110101,"location":{"lng":116.39740,"lat":39.90870}},
              {"uid":"2","name":"测试馆","address":"乙入口","adcode":110101,"location":{"lng":116.397400,"lat":39.90835}},
              {"uid":"3","name":"范围外","adcode":110101,"location":{"lng":117.34000,"lat":39.90870}}
            ]}
            """;

    static void run() throws Exception {
        RoadTile z17 = new RoadTile(17, 107914, 49664);
        check(z17.supportsMarkers() && !z17.overview() && new RoadTile(10, 843, 388).overview());
        check(!new RoadTile(19, 431658, 198658).supportsMarkers());
        MarkerWindow window = MarkerWindow.at(39.9087, 116.3974, 17);
        check(window.forOverview().equals(MarkerWindow.at(39.9087, 116.3974, 10)));
        check(window.forOverview().includes(new RoadTile(10, 843, 388)));
        check(!window.forOverview().includes(z17));
        check(MarkerWindow.at(39.9087, 116.3974, 13).includes(new RoadTile(12, 3372, 1552)));
        check(MarkerWindow.at(39.9087, 116.3974, 16).includes(new RoadTile(14, 13489, 6208)));
        check(window != null && window.includes(z17) && !window.includes(new RoadTile(17, 106796, 56884)));
        check(MarkerWindow.at(39.9087, 116.3974, 22).zoom() == 18);
        check(MarkerWindow.at(39.9087, 116.3974, 8) == null && MarkerWindow.at(0, 0, 12) == null);
        check(MarkerWindow.at(22.282, 114.16, 16).radius() == 0);
        check(MarkerWindow.at(23.1091, 113.325, 12).radius() > 0);
        check(Arrays.equals(AREA.anchor(AREA.point(.5, .5)), new int[]{2048, 2048}));
        check(AREA.anchor(AREA.point(1, .5)) == null);
        check(Arrays.equals(AREA.anchor(AREA.point(.9999999, .9999999)), new int[]{4095, 4095}));
        try {
            AREA.anchor(AREA.point(.5, .5).toWgs84());
            throw new AssertionError("Accepted unshifted point");
        } catch (IllegalArgumentException expected) { }
        PlaceSearch blocked = new PlaceSearch(url -> { throw new AssertionError("Unlicensed viewport"); });
        for (Provider source : new Provider[]{Provider.AMAP, Provider.BAIDU}) {
            check(blocked.mapPlaces(source, null, "test", "").isEmpty());
            check(blocked.mapPlaces(source, MarkerWindow.at(22.282, 114.16, 16), "test", "").isEmpty());
            check(blocked.mapPlaces(source, window, "", "").isEmpty());
            for (int z = 9; z <= 18; z++) request(source, MarkerWindow.at(39.9087, 116.3974, z));
            try {
                new PlaceSearch(url -> { throw new IOException(url.toString()); })
                        .mapPlaces(source, window, "sensitive", "");
                throw new AssertionError("Expected network failure");
            } catch (SearchException failure) {
                check(!failure.getMessage().contains("sensitive") && failure.getCause() == null);
            }
        }
        check(blocked.mapPlaces(Provider.OSM, window, "", "").isEmpty());
        try {
            new PlaceSearch(url -> "{\"status\":9}").mapPlaces(Provider.BAIDU, window, "test", "");
            throw new AssertionError("Expected permission failure");
        } catch (SearchException expected) { check(expected.providerCode == 9); }
        System.out.println("MapPlacesTest passed (viewport, category, clipping, identities, signing and failure)");
    }

    private static void request(Provider source, MarkerWindow area) throws Exception {
        int[] calls = {0};
        Coordinates point = area.point();
        PlaceSearch search = new PlaceSearch(url -> {
            check(++calls[0] == 1 && "https".equals(url.getProtocol()));
            Map<String, String> p = PlaceSearchTest.params(url);
            check(!p.containsKey("region") && !p.containsKey("city") && !p.containsKey("center"));
            int radius = Integer.parseInt(p.get("radius"));
            check(radius > 0 && radius <= 50_000 && area.radius() == radius);
            Coordinates wgs = point.toWgs84();
            check(MainlandRegion.containsLocation(wgs.latitude, wgs.longitude, radius));
            int z = area.zoom();
            if (source == Provider.AMAP) {
                check("restapi.amap.com".equals(url.getHost()) && "/v5/place/around".equals(url.getPath()));
                check(p.get("location").equals(String.format(java.util.Locale.ROOT, "%.6f,%.6f", point.longitude, point.latitude)));
                check(p.get("types").contains("120000") == (z >= 15) && p.get("types").contains("050000") == (z >= 17));
                check(p.get("sortrule").equals("weight") && !p.containsKey("keywords") && !p.containsKey("sn")
                        && p.get("page_num").equals("1") && p.get("page_size").equals("25"));
                return AMAP;
            }
            check("api.map.baidu.com".equals(url.getHost()) && "/place/v3/around".equals(url.getPath()));
            check(p.get("location").equals(String.format(java.util.Locale.ROOT, "%.6f,%.6f", point.latitude, point.longitude)));
            check(p.get("coord_type").equals("2") && p.get("ret_coordtype").equals("gcj02ll")
                    && p.get("radius_limit").equals("true") && p.get("page_size").equals("20")
                    && p.get("page_num").equals("0") && p.get("extensions_adcode").equals("true"));
            check(p.get("query").contains("美食") == (z >= 17) && p.get("query").split("[$]").length <= 10);
            String target = url.getFile().split("&sn=")[0];
            check(url.getFile().equals(target + "&sn=" + PlaceSearch.baiduSignature(target, "fixture")));
            return BAIDU;
        });
        var places = search.mapPlaces(source, area, "public fixture", "fixture");
        check(calls[0] == 1 && places.size() == 2);
        check(places.get(0).name.equals(places.get(1).name) && places.get(0).id.equals("1")
                && places.get(1).id.equals("2") && places.get(0).details.category.equals("图书馆"));
        check(places.get(0).provider == source && places.get(0).coordinates.crs == Coordinates.Crs.GCJ02);
    }

    private static void check(boolean value) {
        if (!value) throw new AssertionError("Unexpected marker search");
    }
}
