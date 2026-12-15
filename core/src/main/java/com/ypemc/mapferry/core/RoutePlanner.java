package com.ypemc.mapferry.core;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.ToIntFunction;

/** Synchronous mainland route planning for the selected provider. */
public final class RoutePlanner {
    private static final int MAX_ROUTE_BYTES = 2 * 1024 * 1024;
    private enum Purpose { PREVIEW, NAVIGATION, REROUTE }
    /** Only finite categories and counts can cross this diagnostic boundary. */
    public enum Stage {
        COMPLETE, INVALID_ALTERNATIVES, STATUS, INVALID_DRIVING_STEPS,
        MISSING_DRIVING_POLYLINE, INVALID_DRIVING_POLYLINE, SINGLE_POINT_DRIVING_STEP,
        INVALID_DRIVING_DISTANCE, INVALID_DRIVING_DURATION, INVALID_DRIVING_PLAN
    }

    @FunctionalInterface
    public interface Diagnostics {
        void report(Stage stage, int candidates, int accepted, int statusCode);
    }

    private static final Diagnostics SILENT = (stage, candidates, accepted, code) -> {};
    private final PlaceSearch.Transport transport;
    private final Diagnostics diagnostics;
    private final ToIntFunction<RoutePlan.Step> knownMetroColor;

    public RoutePlanner() {
        this(SILENT);
    }

    public RoutePlanner(Diagnostics diagnostics) {
        this(diagnostics, step -> -1);
    }

    public RoutePlanner(Diagnostics diagnostics, ToIntFunction<RoutePlan.Step> knownMetroColor) {
        this(url -> PlaceSearch.download(url, MAX_ROUTE_BYTES), diagnostics, knownMetroColor);
    }

    RoutePlanner(PlaceSearch.Transport transport) {
        this(transport, SILENT);
    }

    RoutePlanner(PlaceSearch.Transport transport, Diagnostics diagnostics) {
        this(transport, diagnostics, step -> -1);
    }

    RoutePlanner(PlaceSearch.Transport transport, Diagnostics diagnostics, ToIntFunction<RoutePlan.Step> knownMetroColor) {
        this.transport = transport;
        this.diagnostics = diagnostics == null ? SILENT : diagnostics;
        this.knownMetroColor = knownMetroColor;
    }

    public List<RoutePlan> plan(Provider provider, RoutePlan.Mode mode, Coordinates origin,
                                Coordinates destination, String key, String signingKey) throws IOException {
        return plan(provider, mode, origin, destination, key, signingKey, () -> true);
    }

    public List<RoutePlan> plan(Provider provider, RoutePlan.Mode mode, Coordinates origin,
                                Coordinates destination, String key, String signingKey,
                                BooleanSupplier mayRequest) throws IOException {
        return plan(provider, mode, origin, destination, key, signingKey, mayRequest, Purpose.PREVIEW, false);
    }

    /** Navigation-authorized planning can request Baidu's driving instructions for every alternative. */
    public List<RoutePlan> planNavigation(Provider provider, RoutePlan.Mode mode, Coordinates origin,
                                          Coordinates destination, String key, String signingKey,
                                          BooleanSupplier mayRequest) throws IOException {
        return plan(provider, mode, origin, destination, key, signingKey, mayRequest, Purpose.NAVIGATION, false);
    }

    /** A preview can include guidance and, for newer clients, the provider's explicit no-route error. */
    public List<RoutePlan> planPreview(Provider provider, RoutePlan.Mode mode, Coordinates origin,
                                       Coordinates destination, String key, String signingKey,
                                       BooleanSupplier mayRequest, boolean guidance, boolean reportNoRouteCode) throws IOException {
        return plan(provider, mode, origin, destination, key, signingKey, mayRequest,
                guidance ? Purpose.NAVIGATION : Purpose.PREVIEW, reportNoRouteCode);
    }

    /** An active drive requires a replacement with guidance. A preview cannot replace the current trip. */
    public List<RoutePlan> rerouteDrive(Provider provider, Coordinates origin, Coordinates destination,
                                        String key, String signingKey, BooleanSupplier mayRequest) throws IOException {
        return reroute(provider, RoutePlan.Mode.DRIVING, origin, destination, key, signingKey, mayRequest);
    }

    /** Recompute the remaining route using the active trip's provider and travel mode. */
    public List<RoutePlan> reroute(Provider provider, RoutePlan.Mode mode, Coordinates origin, Coordinates destination,
                                   String key, String signingKey, BooleanSupplier mayRequest) throws IOException {
        return plan(provider, mode, origin, destination, key, signingKey, mayRequest, Purpose.REROUTE, false);
    }

    private List<RoutePlan> plan(Provider provider, RoutePlan.Mode mode, Coordinates origin,
                                 Coordinates destination, String key, String signingKey,
                                 BooleanSupplier mayRequest, Purpose purpose, boolean reportNoRouteCode) throws IOException {
        if (!Provider.online(provider) || mode == null) {
            throw new IllegalArgumentException("请选择路线来源和出行方式。");
        }
        if (!isMainlandEndpoint(origin) || !isMainlandEndpoint(destination)) {
            throw new IllegalArgumentException("起点和终点均需位于中国大陆。");
        }
        if (provider.needsKey() && (key == null || key.trim().isEmpty())) {
            throw new IllegalArgumentException("请填写路线来源的密钥。");
        }

        // Recheck the submission for each provider call, including transit lookups and fallback.
        PlaceSearch client = new PlaceSearch(url -> {
            if (Thread.currentThread().isInterrupted() || !mayRequest.getAsBoolean()) {
                throw new SearchException("路线查询已取消。");
            }
            return transport.get(url);
        });
        try {
            if (provider == Provider.OSM) {
                if (purpose != Purpose.PREVIEW) throw new SearchException("OpenStreetMap 仅支持路线预览。");
                return OsrmRoutes.preview(client, mode, origin, destination);
            }
            Coordinates start = origin.toGcj02();
            Coordinates end = destination.toGcj02();
            boolean guidedTransit = mode == RoutePlan.Mode.TRANSIT && purpose != Purpose.PREVIEW;
            if (provider == Provider.AMAP) {
                return AmapRoutes.plan(client, mode, start, end, key.trim(), diagnostics, knownMetroColor, guidedTransit);
            }
            if (purpose != Purpose.PREVIEW && mode == RoutePlan.Mode.DRIVING) {
                try {
                    List<RoutePlan> plans = BaiduRoutes.navigation(client, origin.toWgs84(), destination.toWgs84(),
                            key.trim(), signingKey);
                    if (!plans.isEmpty() || purpose == Purpose.REROUTE) return plans;
                } catch (IOException | JSONException | IllegalArgumentException unavailable) {
                    if (purpose == Purpose.REROUTE) throw unavailable;
                }
                // A first lookup can still display Direction v2 steps when guidance is empty or unavailable.
                // The transport rechecks permission/cancellation before this same-source fallback.
            }
            return BaiduRoutes.query(client, mode, start, end, key.trim(), signingKey, guidedTransit, reportNoRouteCode);
        } catch (JSONException | IllegalArgumentException malformed) {
            throw new SearchException("无法读取地图服务返回的路线。");
        }
    }

    /** Suitable for deciding whether an explicit pair of endpoints may be sent to the provider. */
    public static boolean isMainlandEndpoint(Coordinates endpoint) {
        if (endpoint == null) return false;
        try {
            Coordinates geographic = endpoint.toWgs84();
            return MainlandRegion.containsLocation(geographic.latitude, geographic.longitude, 1);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    /** A missing or unusable optional distance can be estimated from the step geometry. */
    static int optionalMeters(JSONObject row, String name) {
        double value = row.optDouble(name, Double.NaN);
        return value >= 0 && value <= Integer.MAX_VALUE ? (int) Math.round(value) : -1;
    }

    static int optionalInteger(JSONObject row, String name) {
        if (row == null) return -1;
        double value = row.optDouble(name, Double.NaN);
        return value >= 0 && value <= Integer.MAX_VALUE && value == Math.rint(value) ? (int) value : -1;
    }

    static int lineColor(String encoded) {
        String hex = encoded.trim();
        if (hex.startsWith("#")) hex = hex.substring(1);
        else if (hex.regionMatches(true, 0, "0x", 0, 2)) hex = hex.substring(2);
        return hex.matches("[a-fA-F0-9]{6}") ? Integer.parseInt(hex, 16) : -1;
    }

    /** Separate only explicit direction suffixes. Preserve branch numbers and other qualifiers. */
    static RoutePlan.Step ride(String instruction, List<Coordinates> geometry, String name,
                               String departure, String arrival, int meters, int seconds,
                               RoutePlan.Vehicle vehicle, int color, int stops, List<RoutePlan.Stop> viaStops,
                               String lineCity, String lineId, String direction) {
        String headsign = "";
        int open = Math.max(name.lastIndexOf('('), name.lastIndexOf('（'));
        if (open > 0 && (name.endsWith(")") || name.endsWith("）"))) {
            String suffix = name.substring(open + 1, name.length() - 1).trim();
            int separator = suffix.lastIndexOf("--");
            if (separator > 0) headsign = suffix.substring(separator + 2).trim();
            else if (suffix.endsWith("方向")) headsign = suffix.substring(0, suffix.length() - 2).trim();
            if (!headsign.isEmpty()) name = name.substring(0, open).trim();
        }
        if (!direction.isEmpty()) {
            headsign = direction.endsWith("方向") ? direction.substring(0, direction.length() - 2).trim() : direction;
        }
        return new RoutePlan.Step(RoutePlan.Mode.TRANSIT, instruction, geometry, name, departure, arrival,
                meters, seconds, vehicle, color, headsign, stops, seconds, viaStops, lineCity, lineId);
    }

    /** Both providers return text polylines in longitude,latitude order. */
    static List<Coordinates> polyline(String encoded) {
        if (encoded == null || encoded.isEmpty()) throw new IllegalArgumentException("缺少路线形状。");
        List<Coordinates> points = new ArrayList<>();
        for (String pair : encoded.split(";")) {
            int comma = pair.indexOf(',');
            if (comma < 1 || comma == pair.length() - 1) throw new IllegalArgumentException("无效的路线坐标。");
            double longitude = Double.parseDouble(pair.substring(0, comma));
            double latitude = Double.parseDouble(pair.substring(comma + 1));
            points.add(Coordinates.gcj02(latitude, longitude));
        }
        return points;
    }

    static void checkStatus(JSONObject response, Provider provider) throws JSONException, SearchException {
        String status = response.getString("status");
        boolean amap = provider == Provider.AMAP;
        if ((amap ? "1" : "0").equals(status)) return;
        String code = amap ? response.optString("infocode") : status;
        throw SearchException.routeFailure(provider, code);
    }
}
