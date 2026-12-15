package com.ypemc.mapferry.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** City search can return nearby businesses named after a mall while suggestion returns the mall itself. */
public final class BaiduCitySuggestionTest {
    private static final String CITY = "广州市", QUERY = "万象城";
    private static final String AK = "public fixture", SK = "dummy%/salt+";
    private static final String SIGNED_TARGET = "/place/v3/suggestion?region_limit=true&ret_coordtype=gcj02ll"
            + "&extensions_adcode=true&output=json&region=%E5%B9%BF%E5%B7%9E%E5%B8%82"
            + "&query=%E4%B8%87%E8%B1%A1%E5%9F%8E&ak=public+fixture&sn=5f2552f23be29659f3d0637543477f2d";
    private static final String HOTEL = row("hotel", "广州万象城酒店", "商务地址");
    private static final String INN = row("inn", "测试旅店（万象城店）", "客房地址");
    private static final String MALL = row("mall", "广州白鹅潭万象城", "商场地址");

    public static void main(String[] args) throws Exception {
        signedPromotion();
        duplicateUsesRegionRow();
        limitAndExactMatch();
        optionalFailureAndCancellation();
        cityMembership();
        crossCitySupplement();
    }

    private static void cityMembership() throws Exception {
        String guangzhou = """
                {"uid":"gz","name":"广州白云站","city":"广州市","province":"广东省",
                 "adcode":440111,"location":{"lat":23.19,"lng":113.24}}
                """;
        String beijing = """
                {"uid":"bj","name":"北京北站","city":"北京市","province":"北京市","area":"海淀区",
                 "adcode":110108,"location":{"lat":39.94,"lng":116.35}}
                """;
        String municipality = """
                {"uid":"municipality","name":"上海站","province":"上海市",
                 "adcode":310106,"location":{"lat":31.25,"lng":121.45}}
                """;
        String legacy = row("legacy", "旧记录", "");
        PlaceSearch mixed = new PlaceSearch(url -> ok(guangzhou, beijing, municipality, legacy));
        for (String city : List.of("北京", "北京市")) {
            require(ids(mixed.search(Provider.BAIDU, city, "车站", AK, null, () -> false))
                    .equals(List.of("bj", "legacy")), "Drop known out-of-city rows and keep older results");
            require(ids(mixed.suggest(Provider.BAIDU, city, null, "车站", AK, null))
                    .equals(List.of("bj", "legacy")), "Strict suggestions also respect returned cities");
        }
        require(ids(mixed.searchWithCityBias(Provider.BAIDU, "北京", "车站", AK, null))
                .equals(List.of("gz", "bj", "municipality", "legacy")), "City bias keeps cross-city rankings");
        Coordinates center = Coordinates.wgs84(39.909230, 116.397428);
        require(ids(mixed.suggest(Provider.BAIDU, "北京", center, "车站", AK, null))
                .equals(List.of("gz", "bj", "municipality", "legacy")), "Biased suggestions keep cross-city rows");
        PlaceSearch nonlocal = new PlaceSearch(url -> ok(guangzhou));
        require(nonlocal.search(Provider.BAIDU, "北京市", "车站", AK, null).isEmpty(),
                "An all-out-of-city response is a successful empty search");
        PlaceSearch direct = new PlaceSearch(url -> ok(municipality));
        require(direct.search(Provider.BAIDU, "上海", "上海站", AK, null).size() == 1,
                "Direct-administered municipalities may appear only in the province field");
        PlaceSearch local = new PlaceSearch(url -> ok(beijing));
        for (String scope : List.of("海淀区", "131")) {
            require(local.search(Provider.BAIDU, scope, "北京北站", AK, null).size() == 1,
                    "Baidu accepts district names and provider city codes as scopes");
        }
    }

    private static void crossCitySupplement() throws Exception {
        String hotel = HOTEL.replace("\"adcode\"", "\"city\":\"广州市\",\"adcode\"");
        String beijingMall = """
                {"uid":"other-city","name":"北京万象城","city":"北京市","adcode":110101,
                 "location":{"lat":39.9,"lng":116.4}}
                """;
        require(ids(run(ok(hotel), ok(beijingMall))).equals(List.of("hotel")),
                "Do not promote a supplemental POI from another city");
    }

    private static void signedPromotion() throws Exception {
        List<String> requests = new ArrayList<>();
        PlaceSearch search = new PlaceSearch(url -> {
            requests.add(url.getPath());
            if (url.getPath().equals("/place/v3/region")) return ok(HOTEL, INN);
            // Fixed vector generated independently with urllib.parse.quote_plus and hashlib.md5.
            require("https".equals(url.getProtocol()) && "api.map.baidu.com".equals(url.getHost())
                    && url.getFile().equals(SIGNED_TARGET), "Signed city suggestion request");
            return ok(row("relative", "万象城东门", ""), row("", "广州万象城", ""),
                    row("foreign", QUERY, "").replace("440103", "810001"),
                    row("missing", QUERY, "").replace("113.25", "200"), MALL,
                    row("otherMall", QUERY, "另一商场"));
        });
        List<Place> places = search.search(Provider.BAIDU, CITY, QUERY, AK, SK);
        require(requests.equals(List.of("/place/v3/region", "/place/v3/suggestion")), "One supplement");
        require(ids(places).equals(List.of("mall", "hotel", "inn")), "Best valid whole-name suggestion first");
        Place first = places.get(0);
        require(first.provider == Provider.BAIDU && first.coordinates.crs == Coordinates.Crs.GCJ02
                && first.coordinates.latitude == 23.10 && first.coordinates.longitude == 113.25,
                "Provider and GCJ coordinate order preserved");
    }

    private static void duplicateUsesRegionRow() throws Exception {
        List<Place> places = run(ok(HOTEL, row("mall", "商业综合体（万象城店）", "详细地址"), INN), ok(MALL));
        require(ids(places).equals(List.of("mall", "hotel", "inn")), "Existing UID promoted once");
        require(places.get(0).address.equals("详细地址"), "Keep detailed original row");
        require(ids(run(ok(HOTEL, INN), ok(INN, HOTEL))).equals(List.of("hotel", "inn")), "Reject weak suggestions");
    }

    private static void limitAndExactMatch() throws Exception {
        String[] originals = new String[10];
        Arrays.setAll(originals, i -> row("hotel" + i, "万象城酒店" + i, ""));
        List<String> ids = ids(run(ok(originals), ok(MALL)));
        require(ids.size() == 10 && ids.get(0).equals("mall") && ids.get(9).equals("hotel8"), "Cap ten");
        for (String named : List.of(QUERY, "广州白鹅潭万象城")) {
            PlaceSearch done = new PlaceSearch(url -> {
                require("/place/v3/region".equals(url.getPath()), "A matching mall needs only the original request");
                return ok(HOTEL, row("mall", named, ""));
            });
            require(ids(done.search(Provider.BAIDU, CITY, QUERY, AK, null)).equals(List.of("hotel", "mall")),
                    "Do not reorder city response with a primary match");
        }
    }

    private static void optionalFailureAndCancellation() throws Exception {
        for (String failed : List.of("{\"status\":211}", "invalid", ok())) {
            require(ids(run(ok(HOTEL, INN), failed)).equals(List.of("hotel", "inn")), "Keep original on failure");
        }
        PlaceSearch blocked = new PlaceSearch(url -> {
            require("/place/v3/region".equals(url.getPath()), "Guard denies suggestion call");
            return ok(HOTEL, INN);
        });
        require(ids(blocked.search(Provider.BAIDU, CITY, QUERY, AK, SK, () -> false))
                .equals(List.of("hotel", "inn")), "Optional lookup may be skipped");
        IOException canceled = new IOException("Fixture canceled");
        try {
            blocked.search(Provider.BAIDU, CITY, QUERY, AK, SK, () -> { throw canceled; });
        } catch (IOException expected) {
            require(expected == canceled, "Propagate caller cancellation");
            return;
        }
        throw new AssertionError("Cancellation swallowed");
    }

    private static List<Place> run(String region, String suggestions) throws IOException {
        PlaceSearch client = new PlaceSearch(url -> switch (url.getPath()) {
            case "/place/v3/region" -> region;
            case "/place/v3/suggestion" -> suggestions;
            default -> throw new AssertionError("Unexpected endpoint");
        });
        return client.search(Provider.BAIDU, CITY, QUERY, AK, SK);
    }

    private static String ok(String... rows) {
        return "{\"status\":0,\"results\":[" + String.join(",", rows) + "]}";
    }

    private static String row(String id, String name, String address) {
        return "{\"uid\":\"" + id + "\",\"name\":\"" + name + "\",\"address\":\"" + address
                + "\",\"adcode\":440103,\"location\":{\"lat\":23.10,\"lng\":113.25}}";
    }

    private static List<String> ids(List<Place> places) {
        return places.stream().map(p -> p.id).toList();
    }

    private static void require(boolean value, String failure) {
        if (!value) throw new AssertionError(failure);
    }
}
