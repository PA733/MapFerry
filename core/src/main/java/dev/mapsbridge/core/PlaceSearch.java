package dev.mapsbridge.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class PlaceSearch {
    private static final int MAX_BYTES = 512 * 1024;
    private static final int NEARBY_RADIUS_METERS = 5000;
    private static final int MAX_NEARBY_RESULTS = 10;
    private static final int MAX_CITY_RESULTS = 10;
    private static final int MAX_SUGGESTIONS = 10;
    private static final String AMAP_SUGGESTION = "/v3/assistant/inputtips";
    private static final String BAIDU_SUGGESTION = "/place/v3/suggestion";
    private enum ResponseKind { SEARCH, NEARBY, SUGGESTION, MARKERS }
    private enum SearchScope { FIXED_CITY, RELEVANCE, NEARBY }
    // Prefixes of mainland province-level administrative division codes.
    private static final Pattern MAINLAND_ADCODE = Pattern.compile(
            "(?:1[1-5]|2[1-3]|3[1-7]|4[1-6]|5[0-4]|6[1-5])[0-9]{4}");
    // The settings field asks for a city name. Other accepted region forms, e.g. provider city
    // codes or compound administrative names, are interpreted by Baidu itself.
    private static final Pattern SIMPLE_CITY_NAME = Pattern.compile("[\\p{sc=Han}&&[^市省区县旗]]{2,}市?");

    interface Transport {
        String get(URL url) throws IOException;
    }

    @FunctionalInterface
    public interface SearchPermission {
        boolean canContinue() throws IOException;
    }

    private final Transport transport;

    public PlaceSearch() {
        this(PlaceSearch::download);
    }

    PlaceSearch(Transport transport) {
        this.transport = transport;
    }

    /** Synchronous. Call off the UI thread. A city and nonempty query are required. */
    public List<Place> search(Provider provider, String city, String query, String key) throws IOException {
        return search(provider, city, query, key, null);
    }

    /** An optional Baidu SK signs the GET request locally. Other providers ignore it. */
    public List<Place> search(Provider provider, String city, String query, String key, String signingKey)
            throws IOException {
        return search(provider, city, query, key, signingKey, () -> true);
    }

    /** The optional Baidu lookup must still belong to the same authorized, active submission. */
    public List<Place> search(Provider provider, String city, String query, String key, String signingKey,
                              SearchPermission permission) throws IOException {
        if (city == null || city.trim().isEmpty()) throw new IllegalArgumentException("请输入大陆城市名。");
        city = city.trim();
        List<Place> matches = searchWithScope(provider, city, SearchScope.FIXED_CITY, null, query, key, signingKey);
        if (provider != Provider.BAIDU || "全国".equals(city)) return matches;
        String wanted = normalizedName(query);
        if (wanted.isEmpty()) return matches;
        for (Place place : matches) {
            if (matchesPrimaryName(place.name, wanted)) return matches;
        }
        if (!permission.canContinue()) return matches;

        // Region search can rank tenants and neighbouring businesses while omitting their landmark.
        // Suggestion is also a lightweight POI search. Discard pure keyword/city hints without a POI.
        List<Place> suggestions;
        try {
            suggestions = suggest(Provider.BAIDU, city, null, query, key, signingKey);
        } catch (IOException unavailable) {
            return matches;
        }
        for (Place suggestion : suggestions) {
            if (matchesPrimaryName(suggestion.name, wanted)) return promote(matches, suggestion);
        }
        return matches;
    }

    /**
     * Ranked, selectable mainland POI suggestions. A null center sends no location. The caller
     * supplies a center only with permission to use it for this provider's type-ahead request.
     * A city derived from that center biases the ranking; a configured city limits it.
     */
    public List<Place> suggest(Provider provider, String city, Coordinates authorizedCenter,
                               String typedQuery, String key, String signingKey) throws IOException {
        if (typedQuery == null || typedQuery.trim().isEmpty()) return Collections.emptyList();
        String query = typedQuery.trim();
        if (provider == null) throw new IllegalArgumentException("请选择地点来源。");
        String region = city == null ? "" : city.trim();
        if ("全国".equals(region)) region = "";
        if (provider == Provider.SAMPLE) return sample(region.isEmpty() ? null : region, query);
        if (provider == Provider.OSM) {
            return Photon.search(this, query, authorizedCenter == null ? region : null,
                    region.isEmpty() ? null : authorizedCenter, true);
        }
        if (key == null || key.trim().isEmpty()) throw new IllegalArgumentException("请输入所选服务的测试密钥。");
        boolean cityLimit = !region.isEmpty() && authorizedCenter == null;

        String url;
        if (provider == Provider.AMAP) {
            url = "https://restapi.amap.com" + AMAP_SUGGESTION
                    + "?output=json&datatype=poi&keywords=" + encode(query) + "&key=" + encode(key.trim());
            if (!region.isEmpty()) {
                url += "&city=" + encode(region) + "&citylimit=" + cityLimit;
                // AMap only uses the location hint when city is specified.
                if (authorizedCenter != null) {
                    url += "&location=" + encodedAmapLocation(authorizedCenter);
                }
            }
        } else {
            String target = BAIDU_SUGGESTION + "?region_limit=" + cityLimit + "&ret_coordtype=gcj02ll"
                    + "&extensions_adcode=true&output=json&region=" + encode(region.isEmpty() ? "全国" : region);
            if (authorizedCenter != null) {
                target += "&coord_type=2&location=" + encodedBaiduLocation(authorizedCenter);
            }
            target += "&query=" + encode(query) + "&ak=" + encode(key.trim());
            url = baiduSignedUrl(target, signingKey);
        }
        return parse(provider, fetch(url), ResponseKind.SUGGESTION, cityLimit ? region : null);
    }

    private static String normalizedName(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFKC).trim().toLowerCase(Locale.ROOT);
    }

    private static boolean matchesPrimaryName(String name, String wanted) {
        String normalized = normalizedName(name);
        if (normalized.equals(wanted)) return true;
        int note = normalized.indexOf('(');
        String primary = note < 0 ? normalized : normalized.substring(0, note).trim();
        return primary.endsWith(wanted);
    }

    private static List<Place> promote(List<Place> matches, Place candidate) {
        List<Place> ordered = new ArrayList<>(MAX_CITY_RESULTS);
        ordered.add(candidate);
        for (Place place : matches) {
            if (place.id.equals(candidate.id)) {
                ordered.set(0, place); // The region result has the detailed address and original coordinates.
            } else if (ordered.size() < MAX_CITY_RESULTS) {
                ordered.add(place);
            }
        }
        return ordered;
    }

    /** Searches across cities, retaining only results verified to be on the mainland. */
    public List<Place> searchMainland(Provider provider, String query, String key, String signingKey)
            throws IOException {
        return searchWithScope(provider, null, SearchScope.RELEVANCE, null, query, key, signingKey);
    }

    /** Rank the complete query across mainland cities, optionally favoring the handset's city. */
    public List<Place> searchWithCityBias(Provider provider, String cityHint, String query, String key,
                                          String signingKey) throws IOException {
        return searchWithCityBias(provider, cityHint, null, query, key, signingKey);
    }

    /** With a resolved city, also let the provider rank by the authorized handset position. */
    public List<Place> searchWithCityBias(Provider provider, String cityHint, Coordinates authorizedCenter,
                                          String query, String key, String signingKey) throws IOException {
        String region = cityHint == null ? "" : cityHint.trim();
        if (region.isEmpty() || "全国".equals(region)) {
            return searchMainland(provider, query, key, signingKey);
        }
        return searchWithScope(provider, region, SearchScope.RELEVANCE, authorizedCenter, query, key, signingKey);
    }

    /** The two detail APIs also accept batches. A saved identity must address exactly one POI. */
    public static boolean supportsDetailId(String poiId) {
        return poiId != null && !poiId.isEmpty() && poiId.length() <= 256 && poiId.indexOf('|') < 0
                && poiId.indexOf(',') < 0 && poiId.chars().noneMatch(c -> Character.isWhitespace(c)
                        || Character.isISOControl(c));
    }

    /** Opens one saved provider POI by its exact ID, without a keyword or device location. */
    public Place detail(Provider provider, String poiId, String key, String signingKey) throws IOException {
        if (provider != Provider.AMAP && provider != Provider.BAIDU) throw new SearchException("无法识别地点来源。");
        if (!supportsDetailId(poiId)) throw new SearchException("无法识别这个地点。");
        if (key == null || key.trim().isEmpty()) throw new SearchException("请先设置这个地点来源的密钥。");
        boolean amap = provider == Provider.AMAP;
        String url = amap
                ? "https://restapi.amap.com/v5/place/detail?id=" + encode(poiId)
                        + "&show_fields=business,photos&key=" + encode(key.trim())
                : baiduSignedUrl("/place/v3/detail?uid=" + encode(poiId)
                        + "&scope=2&ret_coordtype=gcj02ll&extensions_adcode=true&output=json&ak=" + encode(key.trim()), signingKey);
        String body = fetch(url);
        try {
            JSONObject response = new JSONObject(body);
            checkStatus(response, amap);
            JSONArray rows = response.optJSONArray(amap ? "pois" : "results");
            JSONObject row = null;
            if (rows != null && rows.length() == 1) row = rows.optJSONObject(0);
            else if (rows == null && !amap) row = response.optJSONObject("result");
            if (row == null || !poiId.equals(row.opt(amap ? "id" : "uid")) || string(row, "name").isEmpty()) {
                throw new SearchException("找不到这个地点。");
            }
            Coordinates point = amap ? amapPoint(row) : baiduPoint(row);
            if (point.latitude == 0 || point.longitude == 0) throw new SearchException("无法确定这个地点的位置。");
            if (!mainlandDetail(row, point)) throw new SearchException("无法确认这个地点位于大陆。");
            return new Place(provider, poiId, string(row, "name"), string(row, "address"), point,
                    amap ? PlaceDetails.fromAmap(row) : PlaceDetails.fromBaidu(row), Double.NaN);
        } catch (JSONException | IllegalArgumentException malformed) {
            throw new SearchException("无法读取地图服务返回的地点详情。");
        }
    }

    private static boolean mainlandDetail(JSONObject row, Coordinates point) {
        String code = row.isNull("adcode") ? "" : row.optString("adcode");
        JSONArray array = row.optJSONArray("adcode");
        if (!code.isEmpty() && !(array != null && array.length() == 0)) return MAINLAND_ADCODE.matcher(code).matches();
        // Some detail records omit the code (or use an empty array). Check the actual POI on the offline outline.
        Coordinates wgs84 = point.toWgs84();
        return MainlandRegion.containsLocation(wgs84.latitude, wgs84.longitude, 1);
    }

    /**
     * Up to ten nearby matches from the provider's first page, sorted by straight-line distance.
     * Caller supplies a confirmed mainland search center. An empty list leaves fallback to the caller.
     */
    public List<Place> searchNear(Provider provider, Coordinates center, String query, String key, String signingKey)
            throws IOException {
        if (center == null) throw new IllegalArgumentException("无法确定附近搜索的位置。");
        return searchWithScope(provider, null, SearchScope.NEARBY, center.toGcj02(), query, key, signingKey);
    }

    /** A single page for the approved display area. No typed query, city or GPS fix. */
    public List<Place> mapPlaces(Provider provider, MarkerWindow window, String key, String signingKey)
            throws IOException {
        if (provider != Provider.AMAP && provider != Provider.BAIDU || key == null || key.trim().isEmpty()
                || window == null) return Collections.emptyList();
        int radius = window.radius();
        if (radius == 0) return Collections.emptyList();
        Coordinates center = window.point();
        boolean amap = provider == Provider.AMAP;
        String types = switch (window.zoom()) {
            case 9, 10 -> amap ? "110201|110202|150104" : "风景区$公园$火车站$飞机场";
            case 11, 12 -> amap ? "110201|110202|150104|150200|090101|060101"
                    : "旅游景点$公园$火车站$高等院校$综合医院$购物中心";
            case 13, 14 -> amap ? "110201|110202|110101|150500|141201|090101|060101"
                    : "旅游景点$公园$地铁站$博物馆$高等院校$综合医院$购物中心$酒店";
            case 15, 16 -> amap ? "120000|150000|110000|140000|090000|060100|100000"
                    : "房地产$交通设施$旅游景点$教育培训$医疗$购物$酒店";
            case 17, 18 -> amap ? "120000|150000|110000|140000|090000|060000|100000|050000|070000"
                    : "房地产$交通设施$旅游景点$教育培训$医疗$购物$酒店$美食$生活服务$公司企业";
            default -> null;
        };
        if (types == null) return Collections.emptyList();
        String url;
        if (amap) {
            url = "https://restapi.amap.com/v5/place/around?location=" + encodedAmapLocation(center)
                    + "&radius=" + radius + "&sortrule=weight&types=" + encode(types)
                    + "&page_size=25&page_num=1&key=" + encode(key.trim());
        } else {
            url = baiduSignedUrl("/place/v3/around?location=" + encodedBaiduLocation(center)
                    + "&radius=" + radius + "&radius_limit=true&query=" + encode(types)
                    + "&coord_type=2&ret_coordtype=gcj02ll&extensions_adcode=true&scope=2"
                    + "&page_size=20&page_num=0&output=json&ak=" + encode(key.trim()), signingKey);
        }
        List<Place> result = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (Place place : parse(provider, fetch(url), ResponseKind.MARKERS, null)) {
            if (supportsDetailId(place.id) && place.name.length() <= 120 && center.distanceMetersTo(place.coordinates) <= radius
                    && ids.add(place.id)) result.add(place);
            if (result.size() >= (provider == Provider.AMAP ? 25 : 20)) break;
        }
        return result;
    }

    /** Asks the selected provider for the city of an authorized location to use as a ranking hint. */
    public String resolveSearchCity(Provider provider, Coordinates center, String key, String signingKey)
            throws IOException {
        if (provider == Provider.SAMPLE) return "";
        if (provider == Provider.OSM) return Photon.city(this, center);
        if (provider == null || center == null || key == null || key.trim().isEmpty()) {
            throw new IllegalArgumentException("无法确定搜索城市。");
        }
        JSONObject address = resolveAddress(provider, center, key, signingKey);
        if (address == null) return "";
        String city = string(address, "city");
        if (!city.isEmpty()) return city;
        // Direct-administered municipalities may appear only in the province field.
        String province = string(address, "province");
        if (province.endsWith("市")) return province;
        String code = string(address, "citycode");
        return provider == Provider.AMAP && code.matches("[0-9]{3,4}") ? code : "";
    }

    /** Transit needs the dialing code; color matching needs the actual city name. */
    static final class AmapCity {
        final String code, name;
        AmapCity(String code, String name) { this.code = code; this.name = name; }
    }

    AmapCity resolveAmapRouteCity(Coordinates point, String key) throws IOException {
        JSONObject address = resolveAddress(Provider.AMAP, point, key, null);
        String code = address == null ? "" : string(address, "citycode");
        if (!code.matches("[0-9]{3,4}")) throw new SearchException("高德未能识别路线端点所在的城市。");
        String city = string(address, "city");
        String province = string(address, "province");
        if (city.isEmpty() && province.endsWith("市")) city = province;
        return new AmapCity(code, city);
    }

    private JSONObject resolveAddress(Provider provider, Coordinates center, String key,
                                      String signingKey) throws IOException {
        boolean amap = provider == Provider.AMAP;
        String url;
        if (amap) {
            url = "https://restapi.amap.com/v3/geocode/regeo?extensions=base&output=json&location="
                    + encodedAmapLocation(center) + "&key=" + encode(key.trim());
        } else {
            String target = "/reverse_geocoding/v3/?output=json&coordtype=gcj02ll&location="
                    + encodedBaiduLocation(center) + "&ak=" + encode(key.trim());
            url = baiduSignedUrl(target, signingKey);
        }

        String body = fetch(url);
        try {
            JSONObject response = new JSONObject(body);
            if (!(amap ? "1" : "0").equals(response.getString("status"))) {
                String statusCode = amap ? response.optString("infocode") : response.optString("status");
                throw new SearchException("地图服务未能确定搜索城市。", SearchException.numericCode(statusCode));
            }
            JSONObject result = response.optJSONObject(amap ? "regeocode" : "result");
            JSONObject address = result == null ? null : result.optJSONObject("addressComponent");
            return address != null && MAINLAND_ADCODE.matcher(address.optString("adcode")).matches()
                    ? address : null;
        } catch (JSONException malformed) {
            throw new SearchException("无法读取地图服务返回的城市。");
        }
    }

    private List<Place> searchWithScope(Provider provider, String city, SearchScope scope, Coordinates center,
                                        String query, String key, String signingKey) throws IOException {
        if (provider == null) throw new IllegalArgumentException("请选择地点来源。");
        if (query == null || query.trim().isEmpty()) throw new IllegalArgumentException("请输入地点名称。");
        query = query.trim();
        boolean cityLimit = scope == SearchScope.FIXED_CITY;
        boolean nearby = scope == SearchScope.NEARBY;
        List<Place> matches;
        if (provider == Provider.SAMPLE) {
            matches = sample(cityLimit ? city : null, query);
        } else if (provider == Provider.OSM) {
            matches = Photon.search(this, query, cityLimit ? city : null, center, false);
        } else {
            if (key == null || key.trim().isEmpty()) throw new IllegalArgumentException("请输入所选服务的测试密钥。");
            String url = provider == Provider.AMAP
                    ? amapUrl(city, scope, center, query, key.trim())
                    : baiduUrl(city, scope, center, query, key.trim(), signingKey);
            matches = parse(provider, fetch(url), nearby ? ResponseKind.NEARBY : ResponseKind.SEARCH,
                    cityLimit ? city : null);
        }
        return nearby ? closestMatches(center, matches) : matches;
    }

    private static String encodedAmapLocation(Coordinates center) throws IOException {
        Coordinates point = center.toGcj02();
        return encode(String.format(Locale.ROOT, "%.6f,%.6f", point.longitude, point.latitude));
    }

    private static String encodedBaiduLocation(Coordinates center) throws IOException {
        Coordinates point = center.toGcj02();
        return encode(String.format(Locale.ROOT, "%.6f,%.6f", point.latitude, point.longitude));
    }

    private static String amapUrl(String city, SearchScope scope, Coordinates center, String query, String key)
            throws IOException {
        String url;
        if (scope == SearchScope.NEARBY) {
            url = "https://restapi.amap.com/v5/place/around?location=" + encodedAmapLocation(center)
                    + "&radius=" + NEARBY_RADIUS_METERS + "&sortrule=distance&page_size=25&page_num=1";
        } else {
            url = "https://restapi.amap.com/v5/place/text?page_size=10&page_num=1";
            if (city != null) url += "&city_limit=" + (scope == SearchScope.FIXED_CITY) + "&region=" + encode(city);
            // The text endpoint honors this optional ranking hint in live tests (docs/amap-search.md).
            if (center != null) url += "&location=" + encodedAmapLocation(center);
        }
        return url + "&keywords=" + encode(query) + "&key=" + encode(key);
    }

    private static String baiduUrl(String city, SearchScope scope, Coordinates center, String query, String key,
                                   String signingKey) throws IOException {
        String target;
        if (scope == SearchScope.NEARBY) {
            target = "/place/v3/around?location=" + encodedBaiduLocation(center) + "&coord_type=2&ret_coordtype=gcj02ll"
                    + "&radius=" + NEARBY_RADIUS_METERS + "&radius_limit=true&filter=" + encode("sort_name:distance|sort_rule:1")
                    + "&extensions_adcode=true&page_size=20&page_num=0&output=json";
        } else {
            target = "/place/v3/region?region_limit=" + (scope == SearchScope.FIXED_CITY) + "&ret_coordtype=gcj02ll"
                    + "&address_result=false&extensions_adcode=true&page_size=10&page_num=0&output=json&region="
                    + encode(city == null ? "全国" : city);
            if (center != null) target += "&coord_type=2&center=" + encodedBaiduLocation(center);
        }
        target += "&query=" + encode(query) + "&ak=" + encode(key);
        return baiduSignedUrl(target, signingKey);
    }

    static String baiduSignedUrl(String target, String signingKey) throws IOException {
        String url = "https://api.map.baidu.com" + target;
        if (signingKey != null && !signingKey.trim().isEmpty()) url += "&sn=" + baiduSignature(target, signingKey.trim());
        return url;
    }

    String fetch(String url) throws IOException {
        try {
            return transport.get(new URL(url));
        } catch (SearchException safeError) {
            throw safeError;
        } catch (SocketTimeoutException timeout) {
            throw new SearchException("地图服务响应超时，请重试。");
        } catch (IOException networkError) {
            // Some URLConnection exceptions contain the entire request URL, including the key.
            throw new SearchException("无法连接地图服务，请检查网络后重试。");
        }
    }

    static String encode(String value) throws IOException {
        return URLEncoder.encode(value, "UTF-8");
    }

    // Sign the same encoded path and ordered query that go on the wire. Per Baidu's
    // SN protocol this second form-encoding includes the SK, path, separators and % signs.
    static String baiduSignature(String requestTarget, String signingKey) throws IOException {
        String material = encode(requestTarget + signingKey);
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(material.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte octet : digest) {
                hex.append(Character.forDigit((octet & 0xff) >>> 4, 16));
                hex.append(Character.forDigit(octet & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException unavailable) {
            throw new SearchException("无法为百度地图搜索生成签名。");
        }
    }

    static String download(URL url) throws IOException {
        return download(url, MAX_BYTES);
    }

    static String download(URL url, int byteLimit) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        try {
            boolean suggestion = BAIDU_SUGGESTION.equals(url.getPath()) || AMAP_SUGGESTION.equals(url.getPath());
            connection.setConnectTimeout(suggestion ? 2000 : 5000);
            connection.setReadTimeout(suggestion ? 2000 : 8000);
            if (url.getPath().equals("/v5/place/around") && url.getQuery().contains("&sortrule=weight&")
                    || url.getPath().equals("/place/v3/around") && url.getQuery().contains("&scope=2&")) {
                connection.setConnectTimeout(1000);
                connection.setReadTimeout(1200);
            }
            if (AmapLineColors.PATH.equals(url.getPath())) {
                connection.setConnectTimeout(800);
                connection.setReadTimeout(1000);
            }
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", "application/json");
            if ("photon.komoot.io".equals(url.getHost()) || "routing.openstreetmap.de".equals(url.getHost())) {
                connection.setRequestProperty("User-Agent", OpenFreeMap.AGENT);
            }
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new SearchException("地图服务暂时不可用（HTTP " + status + "）。");
            }
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    if (body.size() + count > byteLimit) throw new SearchException("地图服务返回的数据过大。");
                    body.write(buffer, 0, count);
                }
                return body.toString("UTF-8");
            }
        } finally {
            connection.disconnect();
        }
    }

    private static List<Place> parse(Provider provider, String json, ResponseKind kind, String restrictedCity)
            throws SearchException {
        try {
            JSONObject response = new JSONObject(json);
            boolean amap = provider == Provider.AMAP;
            checkStatus(response, amap);
            if (!amap && "city_type".equals(response.optString("result_type"))) {
                if (kind != ResponseKind.SEARCH) return Collections.emptyList();
                throw new SearchException("请在地点名称前加上城市名，再试一次。");
            }
            boolean suggestion = kind == ResponseKind.SUGGESTION;
            String rowsKey = !amap ? "results" : suggestion ? "tips" : "pois";
            JSONArray rows = response.getJSONArray(rowsKey);
            List<Place> results = new ArrayList<>();
            Set<String> suggestedIds = suggestion ? new HashSet<>() : null;
            boolean checkCity = !amap && restrictedCity != null && !"全国".equals(restrictedCity)
                    && SIMPLE_CITY_NAME.matcher(restrictedCity).matches();
            boolean filteredByCity = false;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null || !MAINLAND_ADCODE.matcher(row.optString("adcode")).matches()) continue;
                String id = string(row, amap ? "id" : "uid");
                String name = string(row, "name");
                if (id.isEmpty() || name.isEmpty()) continue;
                try {
                    Coordinates point = amap ? amapPoint(row) : baiduPoint(row);
                    if (checkCity && outsideBaiduCity(row, restrictedCity)) {
                        filteredByCity = true;
                        continue;
                    }
                    String address = string(row, "address");
                    if (suggestion) {
                        if (point.latitude == 0 || point.longitude == 0 || !suggestedIds.add(id)) continue;
                        if (address.isEmpty()) address = string(row, "district");
                    }
                    if (kind == ResponseKind.MARKERS) {
                        results.add(new Place(provider, id, name, address, point,
                                amap ? PlaceDetails.fromAmap(row) : PlaceDetails.fromBaidu(row), Double.NaN));
                    } else results.add(new Place(provider, id, name, address, point));
                    if (suggestion && results.size() == MAX_SUGGESTIONS) break;
                } catch (JSONException | IllegalArgumentException invalidPoint) {
                    // A single unusable POI should not hide other results.
                }
            }
            if (kind == ResponseKind.SEARCH && rows.length() > 0 && results.isEmpty() && !filteredByCity) {
                throw new SearchException("这些结果中没有可在地图上显示的大陆地点。");
            }
            return results;
        } catch (JSONException malformed) {
            throw new SearchException("无法读取地图服务返回的搜索结果。");
        }
    }

    private static boolean outsideBaiduCity(JSONObject row, String region) {
        String city = string(row, "city");
        String province = string(row, "province");
        if (city.isEmpty() || city.equals("市辖区")) {
            if (!province.endsWith("市")) return false;
            city = province;
        }
        // The district may itself be the configured county-level city. In older responses the
        // field for the district is named "area". Keep matching administrative names/short forms.
        return !city.startsWith(region) && !region.equals(city + "市") && !province.startsWith(region)
                && !string(row, "district").startsWith(region) && !string(row, "area").startsWith(region);
    }

    private static void checkStatus(JSONObject response, boolean amap) throws JSONException, SearchException {
        String status = response.getString("status");
        if ((amap ? "1" : "0").equals(status)) return;
        String code = amap ? response.optString("infocode") : status;
        String label = amap ? "高德" : "百度";
        throw SearchException.providerFailure(label + "未能完成搜索", code);
    }

    private static List<Place> closestMatches(Coordinates center, List<Place> matches) {
        Coordinates origin = center.toWgs84();
        List<Place> nearby = new ArrayList<>();
        for (Place place : matches) {
            // For ground distances use a common geographic frame, keeping the provider coordinates for display.
            double meters;
            try {
                meters = origin.distanceMetersTo(place.coordinates.toWgs84());
            } catch (IllegalArgumentException invalidPoint) {
                continue;
            }
            if (meters <= NEARBY_RADIUS_METERS) nearby.add(place.withDistanceMeters(meters));
        }
        nearby.sort(Comparator.comparingDouble(place -> place.distanceMeters));
        if (nearby.size() > MAX_NEARBY_RESULTS) {
            nearby.subList(MAX_NEARBY_RESULTS, nearby.size()).clear();
        }
        return nearby;
    }

    private static String string(JSONObject row, String key) {
        Object value = row.opt(key);
        return value instanceof String ? ((String) value).trim() : "";
    }

    private static Coordinates amapPoint(JSONObject row) throws JSONException {
        String[] parts = row.getString("location").split(",", -1);
        if (parts.length != 2) throw new IllegalArgumentException();
        return Coordinates.gcj02(Double.parseDouble(parts[1]), Double.parseDouble(parts[0]));
    }

    private static Coordinates baiduPoint(JSONObject row) throws JSONException {
        JSONObject location = row.getJSONObject("location");
        return Coordinates.gcj02(location.getDouble("lat"), location.getDouble("lng"));
    }

    private static List<Place> sample(String city, String query) {
        if (city != null && !"北京".equals(city) && !"北京市".equals(city)) return Collections.emptyList();
        Place[] examples = {
                new Place(Provider.SAMPLE, "beijing-station", "北京站", "北京市东城区毛家湾胡同甲13号",
                        Coordinates.gcj02(39.902830, 116.427354)),
                new Place(Provider.SAMPLE, "tiananmen", "天安门", "北京市东城区长安街",
                        Coordinates.gcj02(39.908717, 116.397488))
        };
        List<Place> results = new ArrayList<>();
        for (Place place : examples) {
            if (place.name.contains(query) || place.address.contains(query)) results.add(place);
        }
        return results;
    }
}
