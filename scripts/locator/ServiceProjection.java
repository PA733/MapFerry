package com.ypemc.mapferry.hook;

import android.content.res.AssetManager;
import android.content.res.Resources;
import android.os.Looper;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Run only in shell ART. No live hooks, GPS, provider credentials or RPCs. */
final class ServiceProjection {
    static void verify(HostSymbols s, List<String> apks) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        AssetManager assets = AssetManager.class.getConstructor().newInstance();
        for (String apk : apks) {
            int cookie = (int) assets.getClass().getMethod("addAssetPath", String.class).invoke(assets, apk);
            if (cookie == 0) throw new AssertionError("Maps resources missing");
        }
        Resources system = Resources.getSystem();
        Resources resources = new Resources(assets, system.getDisplayMetrics(), system.getConfiguration());
        if (s.routes == null || resources.getString(s.routes.pointOnMap()).isEmpty()
                || s.method(s.type("ajnt"), "e", s.type("ajnv"), boolean.class).getReturnType() != void.class) {
            throw new AssertionError("Unverified map layer or point label");
        }
        new MapPlaceCamera(s);
        new BasemapTrip(s, () -> {});
        System.out.println("PASS viewport, map layers and trip lifecycle bindings");
        Constructor<NativeRouteTransport> transport = NativeRouteTransport.class.getDeclaredConstructor(
                HostSymbols.class, NativeRouteTransport.Delegate.class, RouteWaypointNames.class);
        transport.setAccessible(true);
        transport.newInstance(s, null, new RouteWaypointNames(s, resources));
        new RerouteOwner(s, id -> false, (from, to) -> false);
        new TransitRerouteOwner(s, id -> false);
        new ArrivalDetails(s, id -> false, waypoint -> null);
        System.out.println("PASS directions, online reroute, transit and arrival bindings");

        NativeRouteRequest request = NativeRouteRequest.parse(RouteRequestFixture.mixedRequest(2));
        for (Provider provider : List.of(Provider.AMAP, Provider.BAIDU, Provider.OSM)) {
            for (Coordinates.Crs frame : List.of(Coordinates.Crs.WGS84, Coordinates.Crs.GCJ02)) {
                verifyRoutes(s, request, provider, frame);
            }
            System.out.println("PASS " + provider + " route modes, distances, durations and both coordinate frames");
        }
        Object empty = routes(s, NativeRouteResponse.noRoutes(request));
        if (!((Enum<?>) call(empty, "h")).name().equals("NO_ROUTES_FOUND")
                || (boolean) call(empty, "t") || (int) call(empty, "c") != 0 || (int) call(empty, "e") != 2) {
            throw new AssertionError("Invalid no-routes response");
        }
        System.out.println("PASS native no-routes status, zero trips and both endpoints");
    }

    private static Object routes(HostSymbols s, byte[] bytes) throws ReflectiveOperationException {
        Class<?> proto = s.type("cnrh"), response = s.type("cqzm");
        Object message = s.method(proto, "parseFrom", proto, byte[].class)
                .invoke(null, s.field(response, "a").get(null), bytes);
        return s.type("yho").getConstructor(response).newInstance(message);
    }

    private static Object call(Object target, String name) throws ReflectiveOperationException {
        return target.getClass().getMethod(name).invoke(target);
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        return target.getClass().getField(name).get(target);
    }

    private static void verifyRoutes(HostSymbols s, NativeRouteRequest request, Provider provider,
                                     Coordinates.Crs frame) throws Exception {
        Coordinates a = request.origin.toGcj02(), b = request.destination.toGcj02();
        Coordinates middle = Coordinates.gcj02((a.latitude + b.latitude) / 2, (a.longitude + b.longitude) / 2);
        List<Coordinates> path = List.of(a, middle, b);
        List<RoutePlan> plans = new ArrayList<>();
        for (RoutePlan.Mode mode : request.modes) {
            if (provider == Provider.OSM && mode == RoutePlan.Mode.TRANSIT) continue;
            RoutePlan.Step step = mode == RoutePlan.Mode.TRANSIT
                    ? new RoutePlan.Step(mode, "甲站至乙站", path, "示例线", "甲站", "乙站",
                            3000, 600, RoutePlan.Vehicle.BUS, -1, "乙站", 2, 600,
                            List.of(new RoutePlan.Stop("中间站", middle)))
                    : new RoutePlan.Step(mode, "前行", path, 3000, 600);
            plans.add(new RoutePlan(provider, mode, 3000, 600, List.of(step)));
        }
        Object routes = routes(s, NativeRouteResponse.buildPreview(plans, request, Set.of(), null, frame));
        if (plans.size() != (provider == Provider.OSM ? 2 : 3) || (int) call(routes, "c") != plans.size()
                || !(boolean) call(routes, "t") || (int) call(routes, "e") != 2) {
            throw new AssertionError("Wrong number of native trips or waypoints");
        }
        for (int i = 0; i < plans.size(); i++) {
            RoutePlan.Mode mode = plans.get(i).mode;
            Object trip = routes.getClass().getMethod("x", int.class).invoke(routes, i);
            String id = (String) call(trip, "M");
            Object summary = call(trip, "x");
            int expected = mode == RoutePlan.Mode.TRANSIT ? 3 : mode == RoutePlan.Mode.WALKING ? 2 : 0;
            if (NativeRouteResponse.navigationTripMode(id) != null
                    || NativeRouteResponse.driveTripProvider(id) != (mode == RoutePlan.Mode.DRIVING ? provider : null)
                    || (int) field(summary, "c") != expected || (int) field(field(summary, "e"), "c") != 3000
                    || (int) field(field(summary, "f"), "c") != 600) {
                throw new AssertionError("Native trip summary differs for " + mode);
            }
            Object line = routes.getClass().getMethod("y", trip.getClass()).invoke(routes, trip);
            if ((int) call(line, "g") != path.size()) throw new AssertionError("Wrong polyline size");
            for (int j = 0; j < path.size(); j++) {
                Object point = call(line.getClass().getMethod("n", int.class).invoke(line, j), "v");
                double lat = (double) field(point, "a"), lng = (double) field(point, "b");
                Coordinates decoded = frame == Coordinates.Crs.GCJ02
                        ? Coordinates.gcj02(lat, lng) : Coordinates.wgs84(lat, lng);
                if (decoded.distanceMetersTo(path.get(j).to(frame)) > 0.1) throw new AssertionError("Route geometry shifted");
            }
        }
    }
}
