package dev.mapsbridge.core;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLDecoder;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class PlaceSearchTest {
    private static final Coordinates TIANANMEN = Coordinates.wgs84(39.909230, 116.397428);

    public static void main(String[] args) throws Exception {
        CoordinatesTest.main(args);
        MainlandRegionTest.main(args);
        RoadTileTest.run();
        OsmServicesTest.run();
        OsmTileTest.run();
        checkProvider(Provider.AMAP, "amap-search", "restapi.amap.com", "/v5/place/text");
        checkProvider(Provider.BAIDU, "baidu-search", "api.map.baidu.com", "/place/v3/region");
        checkBaiduSigning();
        checkPlaceDetail();
        checkMainlandSearch();
        NearbySearchTest.main(args);
        checkCityResolution();
        checkCityBias(Provider.AMAP, null);
        checkCityBias(Provider.BAIDU, null);
        Locale original = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.GERMANY);
            MapPlacesTest.run();
            checkCityBias(Provider.AMAP, TIANANMEN);
            checkCityBias(Provider.BAIDU, TIANANMEN);
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, original);
        }
        BaiduCitySuggestionTest.main(args);
        PlaceSuggestionTest.main(args);
        RoutePlannerTest.run();
        checkOffline();
        checkEmptyAndErrors();
        System.out.println("PlaceSearchTest, NearbySearchTest, BaiduCitySuggestionTest, PlaceSuggestionTest, CoordinatesTest and MainlandRegionTest passed");
    }

    private static void checkPlaceDetail() throws Exception {
        String amapId = "B000TEST01";
        String amapJson = """
                {"status":"1","pois":[{"id":"B000TEST01","name":"测试图书馆","address":"测试路",
                    "location":"116.403672,39.910634","adcode":"110101","type":"科教文化;图书馆|公共设施",
                    "business":{"tel":"010-00000000","opentime_today":"10:00-17:00","opentime_week":"周一闭馆","rating":"4.3"},
                    "photos":[{"url":"http://store.is.autonavi.com/showpic/test"},{"url":"https://store.is.autonavi.com/showpic/test"},
                    {"url":"https://unrelated.example/test"},{"url":"https://aos-comment.amap.com/test?q=private"}]}]}
                """;
        Place place = detailAfterReconnect(Provider.AMAP, amapId, "unused", url -> {
            check("https".equals(url.getProtocol()) && "restapi.amap.com".equals(url.getHost()));
            check("/v5/place/detail".equals(url.getPath()));
            check(params(url).equals(Map.of("id", amapId, "key", "public fixture", "show_fields", "business,photos")));
            return amapJson;
        });
        check(place.provider == Provider.AMAP && place.id.equals(amapId));
        check("测试图书馆".equals(place.name) && "测试路".equals(place.address));
        check(place.coordinates.crs == Coordinates.Crs.GCJ02 && place.coordinates.latitude == 39.910634
                && place.coordinates.longitude == 116.403672);
        check("图书馆".equals(place.details.category) && "010-00000000".equals(place.details.phone));
        check("周一闭馆".equals(place.details.openingHours) && place.details.rating == 4.3 && place.details.reviewCount == -1);
        check(place.details.photoUrls.equals(List.of("https://store.is.autonavi.com/showpic/test")));

        String uid = "fixture-uid";
        String row = """
                {"uid":"fixture-uid","name":"测试图书馆","address":"测试路","location":{"lat":39.910634,"lng":116.403672},
                 "telephone":"010-00000001","detail_info":{"classified_poi_tag":"文化;图书馆","shop_hours":"周二至周日",
                 "overall_rating":4.8,"comment_num":"13","photos":[{"url":"https://store.is.autonavi.com/showpic/ignored"}]}}
                """;
        String baiduJson = "{\"status\":0,\"results\":[" + row + "]}";
        Place baiduPlace = detailAfterReconnect(Provider.BAIDU, uid, "fixture", url -> {
            check("https".equals(url.getProtocol()) && "api.map.baidu.com".equals(url.getHost()));
            String target = "/place/v3/detail?uid=fixture-uid&scope=2&ret_coordtype=gcj02ll&extensions_adcode=true"
                    + "&output=json&ak=public+fixture";
            check((target + "&sn=" + PlaceSearch.baiduSignature(target, "fixture")).equals(url.getFile()));
            return baiduJson;
        });
        check(baiduPlace.provider == Provider.BAIDU && uid.equals(baiduPlace.id));
        check("图书馆".equals(baiduPlace.details.category) && "010-00000001".equals(baiduPlace.details.phone));
        check("周二至周日".equals(baiduPlace.details.openingHours) && baiduPlace.details.rating == 4.8
                && baiduPlace.details.reviewCount == 13 && baiduPlace.details.photoUrls.isEmpty());
        String sparse = row.replace("4.8", "8.0").replace("\"13\"", "[]").replace("\"周二至周日\"", "null");
        PlaceDetails partial = new PlaceSearch(url -> "{\"status\":0,\"result\":" + sparse + "}")
                .detail(Provider.BAIDU, uid, "fixture", null).details;
        check(Double.isNaN(partial.rating) && partial.reviewCount == -1 && partial.openingHours.isEmpty());
        check(baiduPlace.coordinates.crs == Coordinates.Crs.GCJ02 && baiduPlace.coordinates.latitude == 39.910634
                && baiduPlace.coordinates.longitude == 116.403672);
        check(uid.equals(new PlaceSearch(url -> "{\"status\":0,\"result\":" + row + "}")
                .detail(Provider.BAIDU, uid, "fixture", null).id));

        for (String invalid : new String[]{"", "a|b", "a,b", "a b", "a\nb", "a".repeat(257)}) {
            PlaceSearch offline = new PlaceSearch(url -> { throw new AssertionError("Invalid ID reached transport"); });
            safeError(() -> offline.detail(Provider.AMAP, invalid, "fixture", null), "地点");
        }
        for (String rejected : new String[]{amapJson.replace(amapId, "DIFFERENT"),
                amapJson.replace("110101", "810000"), amapJson.replace("116.403672,39.910634", "0,0"),
                amapJson.replace("116.403672,39.910634", "200,400"), "{\"status\":1,\"pois\":[]}"}) {
            safeError(() -> new PlaceSearch(url -> rejected).detail(Provider.AMAP, amapId, "fixture", null), "地点");
        }
        String offshore = baiduJson.replace("39.910634", "22.28").replace("116.403672", "114.16");
        safeError(() -> new PlaceSearch(url -> offshore).detail(Provider.BAIDU, uid, "fixture", null), "大陆");
        PlaceSearch failure = new PlaceSearch(url -> { throw new IOException(url.toString()); });
        safeError(() -> failure.detail(Provider.BAIDU, uid, "SECRET", "SECRET"), "连接");
    }

    /** Reopening the same POI after connectivity returns must issue a fresh exact-ID request. */
    private static Place detailAfterReconnect(Provider provider, String id, String signingKey,
                                               PlaceSearch.Transport online) throws Exception {
        List<String> attempts = new ArrayList<>();
        PlaceSearch client = new PlaceSearch(url -> {
            attempts.add(url.toExternalForm());
            if (attempts.size() == 1) throw new UnknownHostException("disconnected fixture");
            return online.get(url);
        });
        safeError(() -> client.detail(provider, id, "public fixture", signingKey), "连接");
        check(attempts.size() == 1);
        Place recovered = client.detail(provider, id, "public fixture", signingKey);
        check(attempts.size() == 2 && attempts.get(0).equals(attempts.get(1)));
        return recovered;
    }

    private static void checkCityResolution() throws Exception {
        Coordinates handset = TIANANMEN;
        PlaceSearch amap = new PlaceSearch(url -> {
            check("https".equals(url.getProtocol()) && "restapi.amap.com".equals(url.getHost())
                    && "/v3/geocode/regeo".equals(url.getPath()));
            check(params(url).equals(Map.of("location", "116.403672,39.910634", "extensions", "base",
                    "output", "json", "key", "public fixture")));
            return "{\"status\":\"1\",\"regeocode\":{\"addressComponent\":"
                    + "{\"adcode\":\"110101\",\"province\":\"北京市\",\"city\":[],\"citycode\":\"010\"}}}";
        });
        check("北京市".equals(amap.resolveSearchCity(Provider.AMAP, handset, "public fixture", "ignored")));
        PlaceSearch baidu = new PlaceSearch(url -> {
            check("api.map.baidu.com".equals(url.getHost()) && "https".equals(url.getProtocol()));
            // Independently computed from the exact encoded request target, including the trailing slash.
            check(url.getFile().equals("/reverse_geocoding/v3/?output=json&coordtype=gcj02ll"
                    + "&location=39.910634%2C116.403672&ak=public+fixture&sn=e78d8946683972eb24342745b90bffbc"));
            return "{\"status\":0,\"result\":{\"addressComponent\":{\"adcode\":110101,\"city\":\"北京市\"}}}";
        });
        check("北京市".equals(baidu.resolveSearchCity(Provider.BAIDU, handset, "public fixture", "dummy%/salt+")));

        check("广州市".equals(amapCity("{'adcode':'440103','city':'广州市','citycode':'020'}")));
        check("020".equals(amapCity("{'adcode':'440103','city':[],'citycode':'020'}")));
        check(amapCity("{'adcode':'440103','province':'广东省','city':[],'citycode':[]}").isEmpty());
        check(amapCity("{'adcode':'810001','city':'香港'}").isEmpty());
        check(amapCity("{'city':'未确定的城市'}").isEmpty());
        PlaceSearch noReversePermission = new PlaceSearch(url -> "{\"status\":240,\"message\":\"SECRET\"}");
        safeError(() -> noReversePermission.resolveSearchCity(Provider.BAIDU, handset, "SECRET", null), "城市");
    }

    private static String amapCity(String address) throws IOException {
        PlaceSearch client = new PlaceSearch(url -> ("{'status':'1','regeocode':{'addressComponent':"
                + address + "}}").replace('\'', '"'));
        return client.resolveSearchCity(Provider.AMAP, Coordinates.gcj02(23.13, 113.26), "fixture", null);
    }

    private static void checkProvider(Provider provider, String fixture, String host, String path) throws Exception {
        boolean amap = provider == Provider.AMAP;
        String query = "测试 & A+B/路";
        String city = "北京市";
        String key = "fixture +&=";
        PlaceSearch client = new PlaceSearch(url -> {
            check("https".equals(url.getProtocol()) && host.equals(url.getHost()) && path.equals(url.getPath()));
            Map<String, String> params = params(url);
            check(!params.containsKey("sn") && !params.containsKey("sk"));
            check(city.equals(params.get("region")));
            check(query.equals(params.get(amap ? "keywords" : "query")));
            check(key.equals(params.get(amap ? "key" : "ak")));
            check("true".equals(params.get(amap ? "city_limit" : "region_limit")));
            checkNoLocation(params);
            check("10".equals(params.get("page_size")));
            check((amap ? "1" : "0").equals(params.get("page_num")));
            if (!amap) {
                check("gcj02ll".equals(params.get("ret_coordtype")));
                check("true".equals(params.get("extensions_adcode")));
                check("false".equals(params.get("address_result")));
            }
            return fixture(fixture);
        });

        List<Place> results = client.search(provider, city, query, key, null, () -> false);
        check(results.size() == (amap ? 2 : 1));
        Place place = results.get(0);
        check(Double.isNaN(place.distanceMeters));
        check(place.provider == provider && "fixture-101".equals(place.id));
        check("测试路1号".equals(place.address) && "测试图书馆".equals(place.name));
        check(place.coordinates.crs == Coordinates.Crs.GCJ02);
        check(place.coordinates.latitude == 39.910634 && place.coordinates.longitude == 116.403672);
        checkNamedPin(place, false, "geo:0,0?q=39.9106340,116.4036720");
        checkNamedPin(place, true, "geo:0,0?q=39.9092305,116.3974284");
        check(Math.abs(place.coordinates.toWgs84().longitude - 116.397428) < 0.000002);
        if (amap) check(results.get(1).address.isEmpty());
    }

    private static void checkNamedPin(Place place, boolean satellite, String expectedPoint) throws Exception {
        String uri = place.mainlandMapsPinUri(satellite);
        check(uri.startsWith(expectedPoint + "(") && uri.endsWith(")"));
        String label = uri.substring(expectedPoint.length() + 1, uri.length() - 1);
        check(place.name.equals(URLDecoder.decode(label, "UTF-8")));
    }

    private static void checkBaiduSigning() throws Exception {
        // Published Java test vector: https://lbsyun.baidu.com/faq/api?title=webapi/appendix
        String example = "/geocoder/v2/?address=%E7%99%BE%E5%BA%A6%E5%A4%A7%E5%8E%A6&output=json&ak=yourak";
        check("7de5a22212ffaa9e326444c75a58f9a0".equals(PlaceSearch.baiduSignature(example, "yoursk")));

        // Expected literal computed separately with Python urllib.parse and hashlib.
        String expectedTarget = "/place/v3/region?region_limit=true&ret_coordtype=gcj02ll"
                + "&address_result=false&extensions_adcode=true&page_size=10&page_num=0&output=json"
                + "&region=%E5%8C%97%E4%BA%AC%E5%B8%82&query=%E6%B5%8B%E8%AF%95+50%25+%26+A%2BB%2F%E8%B7%AF"
                + "&ak=public+fixture&sn=21157f528b5c046cc319ed5c8ac4b04e";
        PlaceSearch client = new PlaceSearch(url -> {
            check(expectedTarget.equals(url.getFile()));
            return fixture("baidu-search");
        });
        check(client.search(Provider.BAIDU, "北京市", "测试 50% & A+B/路", "public fixture", "dummy%/salt+",
                () -> false).size() == 1);

        PlaceSearch unsigned = new PlaceSearch(url -> {
            check(!params(url).containsKey("sn") && !url.toString().contains("testSK"));
            return fixture("amap-search");
        });
        check(unsigned.search(Provider.AMAP, "北京", "书店", "public fixture", "testSK").size() == 2);
    }

    static Map<String, String> params(URL url) throws IOException {
        Map<String, String> values = new HashMap<>();
        for (String pair : url.getQuery().split("&")) {
            String[] parts = pair.split("=", 2);
            check(parts.length == 2);
            check(values.put(parts[0], URLDecoder.decode(parts[1], "UTF-8")) == null);
        }
        return values;
    }

    private static void checkNoLocation(Map<String, String> params) {
        check(!params.containsKey("location") && !params.containsKey("center") && !params.containsKey("coord_type"));
    }

    private static void checkMainlandSearch() throws Exception {
        String query = "上海 博物馆";
        PlaceSearch amap = new PlaceSearch(url -> {
            Map<String, String> values = params(url);
            check(!values.containsKey("city_limit") && !values.containsKey("region"));
            checkNoLocation(values);
            check(query.equals(values.get("keywords")));
            return fixture("amap-search");
        });
        // The fixture includes a Hong Kong entry and a row without usable coordinates.
        check(amap.searchMainland(Provider.AMAP, query, "public fixture", null).size() == 2);
        check(amap.searchWithCityBias(Provider.AMAP, null, query, "public fixture", null).size() == 2);
        check(amap.searchWithCityBias(Provider.AMAP, "", query, "public fixture", null).size() == 2);
        // An authorized location with an unresolved city must still take the nationwide path.
        check(amap.searchWithCityBias(Provider.AMAP, "", TIANANMEN, query, "public fixture", null).size() == 2);
        check(amap.searchWithCityBias(Provider.AMAP, "全国", TIANANMEN, query, "public fixture", null).size() == 2);
        PlaceSearch baidu = new PlaceSearch(url -> {
            Map<String, String> values = params(url);
            check("全国".equals(values.get("region")) && "false".equals(values.get("region_limit")));
            checkNoLocation(values);
            check(query.equals(values.get("query")) && "gcj02ll".equals(values.get("ret_coordtype")));
            // Covers the encoded path, ordered query and signing key for this region.
            check(url.getQuery().endsWith("&sn=7d9e406570626c2f79d0816455aec7fc"));
            return fixture("baidu-search");
        });
        check(baidu.searchMainland(Provider.BAIDU, query, "public fixture", "dummy%/salt+").size() == 1);
        check(baidu.searchWithCityBias(Provider.BAIDU, null, query, "public fixture", "dummy%/salt+").size() == 1);
        check(baidu.searchWithCityBias(Provider.BAIDU, "", query, "public fixture", "dummy%/salt+").size() == 1);
        check(baidu.searchWithCityBias(Provider.BAIDU, "", TIANANMEN, query, "public fixture", "dummy%/salt+").size() == 1);
        check(baidu.searchWithCityBias(Provider.BAIDU, "全国", TIANANMEN, query, "public fixture", "dummy%/salt+").size() == 1);
        PlaceSearch cities = new PlaceSearch(url -> "{\"status\":0,\"result_type\":\"city_type\","
                + "\"results\":[{\"name\":\"上海市\",\"num\":30}]}");
        safeError(() -> cities.searchMainland(Provider.BAIDU, "博物馆", "public fixture", null), "加上城市名");
        PlaceSearch offline = new PlaceSearch(url -> { throw new AssertionError("Unexpected network access"); });
        check(offline.searchMainland(Provider.SAMPLE, "天安门", null, null).size() == 1);
        invalid(() -> offline.searchMainland(Provider.AMAP, " ", "public fixture", null));
    }

    private static void checkCityBias(Provider provider, Coordinates center) throws IOException {
        boolean amap = provider == Provider.AMAP;
        for (String query : List.of("广州 白云火车站", "广州白云火车站", "火车站", "肯德基")) {
            PlaceSearch search = new PlaceSearch(url -> {
                check((amap ? "/v5/place/text" : "/place/v3/region").equals(url.getPath()));
                Map<String, String> values = params(url);
                check("北京市".equals(values.get("region")));
                check("false".equals(values.get(amap ? "city_limit" : "region_limit")));
                check(query.equals(values.get(amap ? "keywords" : "query")));
                check(!values.containsKey("radius") && !values.containsKey("sortrule") && !values.containsKey("filter"));
                if (center == null) {
                    checkNoLocation(values);
                } else if (amap) {
                    check("116.403672,39.910634".equals(values.get("location")));
                } else {
                    check("39.910634,116.403672".equals(values.get("center")));
                    check("2".equals(values.get("coord_type")) && !values.containsKey("location"));
                }
                if (!amap) {
                    if ("广州 白云火车站".equals(query)) {
                        // Independent hashlib vectors cover the signed request with and without a center.
                        String expectedSn = center == null ? "961c7064ee359a405b481e568cf510f9"
                                : "ed8a065caf8b90c00c4a31322a7b6734";
                        check(expectedSn.equals(values.get("sn")));
                    }
                    return """
                            {"status":0,"results":[
                              {"uid":"far","name":"广州白云站","adcode":440111,"location":{"lng":113.24,"lat":23.19}},
                              {"uid":"local","name":"北京站","adcode":110101,"location":{"lng":116.43,"lat":39.90}}]}
                            """;
                }
                return """
                        {"status":"1","pois":[
                          {"id":"far","name":"广州白云站","adcode":"440111","location":"113.24,23.19"},
                          {"id":"local","name":"北京站","adcode":"110101","location":"116.43,39.90"}]}
                        """;
            });
            List<Place> rows = center == null
                    ? search.searchWithCityBias(provider, "北京市", query, "public fixture", "dummy%/salt+")
                    : search.searchWithCityBias(provider, "北京市", center, query, "public fixture", "dummy%/salt+");
            check(rows.size() == 2 && "far".equals(rows.get(0).id) && "local".equals(rows.get(1).id));
        }
    }

    private static String fixture(String name) throws IOException {
        try (InputStream in = PlaceSearchTest.class.getResourceAsStream("/fixtures/" + name + ".json")) {
            if (in == null) throw new AssertionError("Missing fixture " + name);
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static void checkOffline() throws Exception {
        PlaceSearch client = new PlaceSearch(url -> { throw new AssertionError("Unexpected network access"); });
        List<Place> demo = client.search(Provider.SAMPLE, "北京", " 北京站 ", null);
        check(demo.size() == 1 && demo.get(0).provider == Provider.SAMPLE);
        checkNamedPin(demo.get(0), false, "geo:0,0?q=39.9028300,116.4273540");
        checkNamedPin(demo.get(0), true, "geo:0,0?q=39.9014339,116.4211222");
        List<Place> gate = client.search(Provider.SAMPLE, "北京市", "天安门", "");
        check(gate.size() == 1);
        checkNamedPin(gate.get(0), false, "geo:0,0?q=39.9087170,116.3974880");
        checkNamedPin(gate.get(0), true, "geo:0,0?q=39.9073158,116.3912469");
        Coordinates point = Coordinates.gcj02(39.908717, 116.397488);
        String special = "A & B (东门) + #50%";
        String uri = Place.mapsPinUri(point, special);
        check(uri.equals("geo:0,0?q=39.9087170,116.3974880(A%20%26%20B%20%28%E4%B8%9C%E9%97%A8%29%20%2B%20%2350%25)"));
        check(Place.mapsPinUri(point, " ").equals("geo:0,0?q=39.9087170,116.3974880"));
        check(client.search(Provider.SAMPLE, "上海", "北京站", "").isEmpty());
        check(client.search(Provider.SAMPLE, "北京", "不存在", "").isEmpty());
        invalid(() -> client.search(Provider.BAIDU, "上海", "钟楼", ""));
        invalid(() -> client.search(Provider.AMAP, " ", "钟楼", "test"));
        invalid(() -> client.search(Provider.AMAP, "上海", " ", "test"));
    }

    private static void checkEmptyAndErrors() throws Exception {
        check(search(Provider.AMAP, "{'status':'1','pois':[]}").isEmpty());
        check(search(Provider.BAIDU, "{'status':0,'results':[]}").isEmpty());
        safeError(() -> search(Provider.AMAP, "{'status':'0','infocode':'10001','info':'SECRET'}"), "10001");
        safeError(() -> search(Provider.BAIDU, "{'status':302,'message':'SECRET'}"), "302");
        safeError(() -> search(Provider.BAIDU, "{'status':'SECRET'}"), "百度");
        safeError(() -> search(Provider.AMAP, "{'pois':[]}"), "无法读取");
        safeError(() -> search(Provider.AMAP, "{'status':'1'}"), "无法读取");
        safeError(() -> search(Provider.BAIDU, "<HTML>SECRET"), "无法读取");
        safeError(() -> search(Provider.BAIDU, "{'status':0,'result_type':'city_type','results':[]}"), "城市");
        safeError(() -> search(Provider.AMAP,
                "{'status':'1','pois':[{'name':'港澳台地点','location':'114.15,22.28','id':'z','adcode':'810001'}]}"), "大陆地点");
        PlaceSearch failed = new PlaceSearch(url -> { throw new IOException(url.toExternalForm()); });
        safeError(() -> failed.search(Provider.AMAP, "北京", "SECRET", "SECRET"), "连接");
    }

    private static List<Place> search(Provider provider, String json) throws IOException {
        return new PlaceSearch(url -> json.replace('\'', '"')).search(provider, "北京", "书店", "SECRET");
    }

    interface Operation { void run() throws Exception; }

    private static void safeError(Operation operation, String fragment) throws Exception {
        try {
            operation.run();
        } catch (SearchException error) {
            check(error.getMessage().contains(fragment) && !error.getMessage().contains("SECRET"));
            check(error.getCause() == null);
            return;
        }
        throw new AssertionError("Expected search failure");
    }

    private static void invalid(Operation operation) throws Exception {
        try {
            operation.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected invalid input");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
