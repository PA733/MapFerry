package com.ypemc.mapferry.hook;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.AssetManager;
import android.content.res.Resources;

import dalvik.system.PathClassLoader;
import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Fixed public-landmark preview modeled with the actual Maps 26.49 classes on Android ART. */
public final class RouteResponseArt {
    public static void main(String[] args) {
        try {
            boolean transitReplay = args.length >= 3 && "transit-navigation".equals(args[1]);
            boolean walkReplay = args.length >= 3 && "walking-navigation".equals(args[1]);
            boolean nativeTranslation = args.length == 3 && "navigation-translate".equals(args[1]);
            boolean nativeReplay = args.length == 3 && "navigation-replay".equals(args[1]);
            boolean baiduNavigation = args.length == 3 && "baidu-navigation".equals(args[1]);
            ClassLoader parent = RouteResponseArt.class.getClassLoader();
            ClassLoader host = transitReplay || walkReplay || nativeTranslation || nativeReplay || baiduNavigation
                    ? new PathClassLoader(args[0] + ":" + args[2], args[2] + "!/lib/arm64-v8a", parent)
                    : new PathClassLoader(args.length == 3 && "navigation-reroute".equals(args[1])
                            ? args[2] + ":" + args[0] : args[0], parent);
            if (android.os.Looper.getMainLooper() == null) android.os.Looper.prepareMainLooper();
            // Resolve the same members and enforce the same type guards as the production hook
            // installer. This independent shell process never attaches a hook or dispatches an RPC.
            Constructor<NativeRouteTransport> transport = NativeRouteTransport.class.getDeclaredConstructor(
                    HostSymbols.class, NativeRouteTransport.Delegate.class, RouteWaypointNames.class);
            transport.setAccessible(true);
            AssetManager assets = AssetManager.class.getConstructor().newInstance();
            assets.getClass().getMethod("addAssetPath", String.class).invoke(assets, args[0]);
            Resources system = Resources.getSystem();
            Resources res = new Resources(
                    assets, system.getDisplayMetrics(), system.getConfiguration());
            HostSymbols symbols = new HostSymbols(host);
            transport.newInstance(symbols, null, new RouteWaypointNames(symbols, res));
            Context context = new ContextWrapper(null) {
                @Override public Resources getResources() { return res; }
            };
            if (transitReplay) {
                if (args.length == 4) TransitGuidanceFixture.publicSamples(host, context);
                TransitGuidanceFixture.verify(host, context, true);
                TransitGuidanceFixture.verify(host, context, false);
                System.out.println("OK native-transit-navigation");
                return;
            }
            if (walkReplay) {
                NativeWalkingFixture.verify(host, context, args.length == 4 && "samples".equals(args[3]));
                System.out.println("OK native-walking-navigation");
                return;
            }
            if (nativeReplay) {
                NativeDrivingReplayFixture.verify(host, context);
                System.out.println("OK native-guidance-replay");
                return;
            }
            if (nativeTranslation) {
                NativeTripTranslationFixture.verify(host, context);
                return;
            }
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE); // Only this shell fixture process.
            if (baiduNavigation) {
                BaiduNavigationFixture.verify(host, context);
                System.out.println("OK native-baidu-navigation");
                return;
            }
            if (args.length == 3 && args[1].equals("navigation-reroute")) {
                NativeRerouteFixture.verify(host, context);
                System.out.println("OK native-reroute");
                return;
            }
            if (args.length == 2 && args[1].equals("navigation-contract")) {
                inspectDriverNavigation(host, context);
                NativeGuidanceDataFixture.verify(host, context);
                System.out.println("OK native-navigation-contract");
                return;
            }
            TransferSegmentsFixture.verify(host, context);
            TransitPolylineFixture.verify(host, context);
            for (RoutePlan.Mode mode : RoutePlan.Mode.values()) verify(host, context, mode);
            LongWalkFixture.verify(host, context);
            TransitBadgeFixture.verify(host, res);
            verify(host, context, RoutePlan.Mode.values());
            verifyRoadCoordinates(host, context);
            // Same five requested tabs, but the provider found no public-transit itinerary.
            verify(host, context, RoutePlan.Mode.DRIVING, RoutePlan.Mode.WALKING);
            for (int mode : new int[]{0, 2, 3}) {
                verifyNoRoutes(host, RouteRequestFixture.sampleRequest(2, mode));
            }
            verifyNoRoutes(host, RouteRequestFixture.mixedRequest(1));
            System.out.println("OK route-projection");
        } catch (Throwable error) {
            error.printStackTrace(System.err);
            System.exit(1);
        }
    }

    // Exercise the same endpoint decoder used by the direction panel, and the actual
    // route shape and station consumers. Fixed Beijing landmarks only.
    private static void verifyRoadCoordinates(ClassLoader host, Context context) throws Exception {
        NativeRouteRequest request = NativeRouteRequest.parse(RouteRequestFixture.mixedRequest(2));
        Coordinates a = request.origin.toGcj02(), b = request.destination.toGcj02();
        android.location.Location sample = new android.location.Location("gps");
        sample.setLatitude(request.origin.latitude);
        sample.setLongitude(request.origin.longitude);
        long now = android.os.SystemClock.elapsedRealtimeNanos();
        equal(DeviceRegion.GateStatus.NO_FIX, DeviceRegion.Snapshot.EMPTY.status());
        equal(DeviceRegion.GateStatus.INVALID_FIX, DeviceRegion.Snapshot.from(sample, now).status());
        sample.setAccuracy(10);
        equal(DeviceRegion.GateStatus.STALE, DeviceRegion.Snapshot.from(sample, now - 130_000_000_000L).status());
        equal(DeviceRegion.GateStatus.MAINLAND, DeviceRegion.Snapshot.from(sample, now).status());
        android.location.Location outside = new android.location.Location(sample);
        outside.setLatitude(35.68);
        outside.setLongitude(139.76);
        equal(DeviceRegion.GateStatus.OUTSIDE_OR_BOUNDARY, DeviceRegion.Snapshot.from(outside, now).status());
        // Reproduce both the stock getters and a projected getter for the same stored sample.
        equal(request.origin, DeviceRegion.routePoint(sample, request.origin, 5));
        Coordinates readAsRoad = Coordinates.wgs84(a.latitude, a.longitude);
        Coordinates tagged = DeviceRegion.routePoint(sample, readAsRoad, 5);
        if (tagged == null || tagged.distanceMetersTo(a) > .001
                || DeviceRegion.routePoint(sample, request.destination, 5) != null) {
            throw new AssertionError("Unexpected location frame");
        }
        Coordinates middle = Coordinates.gcj02((a.latitude + b.latitude) / 2, (a.longitude + b.longitude) / 2);
        for (Provider provider : List.of(Provider.AMAP, Provider.BAIDU, Provider.OSM)) {
            List<RoutePlan> plans = new ArrayList<>();
            for (RoutePlan.Mode mode : request.modes) {
                if (provider == Provider.OSM && mode == RoutePlan.Mode.TRANSIT) continue;
                List<Coordinates> path = List.of(a, middle, b);
                RoutePlan.Step step = mode == RoutePlan.Mode.TRANSIT
                        ? new RoutePlan.Step(mode, "甲站至乙站", path, "示例线", "甲站", "乙站",
                                3000, 600, RoutePlan.Vehicle.BUS, -1, "乙站", 2, 600,
                                List.of(new RoutePlan.Stop("中间站", middle)))
                        : new RoutePlan.Step(mode, "前行", path, 3000, 600);
                plans.add(new RoutePlan(provider, mode, 3000, 600, List.of(step)));
            }
            Object routes = parseRoutes(host, NativeRouteResponse.buildPreview(plans, request,
                    java.util.Set.of(), null, Coordinates.Crs.GCJ02));
            for (int i = 0; i < 2; i++) {
                Object resolved = routes.getClass().getMethod("j", int.class).invoke(routes, i);
                Object waypoint = host.loadClass("aail").getMethod("aQ", String.class, host.loadClass("cjus"), Context.class)
                        .invoke(null, null, resolved, context);
                Object actual = host.loadClass("yjm").getMethod("m").invoke(waypoint);
                equal((i == 0 ? a : b).latitude, field(actual, "a"));
                equal((i == 0 ? a : b).longitude, field(actual, "b"));
            }
            for (int i = 0; i < plans.size(); i++) {
                Object trip = routes.getClass().getMethod("x", int.class).invoke(routes, i);
                Object line = routes.getClass().getMethod("y", trip.getClass()).invoke(routes, trip);
                equal(3, call(line, "g"));
                List<Coordinates> path = plans.get(i).steps.get(0).geometry;
                for (int j = 0; j < path.size(); j++) {
                    Object point = call(line.getClass().getMethod("n", int.class).invoke(line, j), "v");
                    Coordinates read = Coordinates.gcj02((double) field(point, "a"), (double) field(point, "b"));
                    if (read.distanceMetersTo(path.get(j)) > .1) throw new AssertionError("Shifted route shape");
                }
                if (plans.get(i).mode == RoutePlan.Mode.TRANSIT) {
                    TransitProjectionFixture.verifyStopIdentityConsumer(host, call(trip, "A"), plans.get(i),
                            Coordinates.Crs.GCJ02);
                }
            }
        }
    }

    private static void verifyNoRoutes(ClassLoader host, byte[] requestBytes) throws Exception {
        NativeRouteRequest request = NativeRouteRequest.parse(requestBytes);
        Object routes = parseRoutes(host, NativeRouteResponse.noRoutes(request));
        equal("NO_ROUTES_FOUND", ((Enum<?>) call(routes, "h")).name());
        equal(false, call(routes, "t"));
        equal(0, call(routes, "c"));
        equal(2, call(routes, "e"));
        if (!request.tabModes.isEmpty()) verifyTabSlots(routes, request.tabModes, request.selectedTab, List.of());
    }

    // Observe the actual Maps model, without setting a navigation flag, starting a service
    // or submitting either of these synthetic driving alternatives to a server.
    private static void inspectDriverNavigation(ClassLoader host, Context context) throws Exception {
        Coordinates start = Coordinates.wgs84(39.9100, 116.4010);
        Coordinates end = Coordinates.wgs84(39.9050, 116.3910);
        List<RoutePlan> plans = new ArrayList<>();
        for (double latitude : new double[]{39.9110, 39.9070}) {
            Coordinates junction = Coordinates.wgs84(latitude, 116.3980).toGcj02();
            RoutePlan.Step first = new RoutePlan.Step(RoutePlan.Mode.DRIVING, "驶至路口",
                    Arrays.asList(start.toGcj02(), junction), 600);
            RoutePlan.Step next = new RoutePlan.Step(RoutePlan.Mode.DRIVING, "驶向终点",
                    Arrays.asList(junction, end.toGcj02()), 800).withTurn(RoutePlan.Turn.RIGHT);
            plans.add(new RoutePlan(Provider.AMAP, RoutePlan.Mode.DRIVING, 1400, 240, Arrays.asList(first, next)));
        }
        byte[] response = NativeRouteResponse.build(plans, waypoint(start), start, waypoint(end), end,
                java.util.Collections.emptyList(), -1);
        Object routes = parseRoutes(host, response);
        equal(plans.size(), call(routes, "c"));
        for (int i = 0; i < plans.size(); i++) {
            Object trip = routes.getClass().getMethod("x", int.class).invoke(routes, i);
            equal(i, call(trip, "o"));
            Object model = describe(host, context, routes, i, start, end);
            Object[] steps = (Object[]) field(model, "j");
            int populated = 0;
            for (Object step : steps) {
                if (!((List<?>) field(step, "E")).isEmpty()) populated++;
            }
            boolean upgrade = (Boolean) host.loadClass("vtq").getMethod("v", trip.getClass(), int.class)
                    .invoke(null, trip, 1);
            equal(false, field(model, "Q"));
            equal(0, populated);
            equal(false, host.loadClass("vtq").getMethod("v", trip.getClass(), int.class).invoke(null, trip, 2));
            System.out.println("alternative=" + i + " detail=" + ((Enum<?>) call(trip, "w")).name()
                    + " hasStartHint=" + call(trip, "P") + " requiresUpgrade=" + upgrade
                    + " hasUpgradeData=" + call(trip, "aa")
                    + " stepsWithGuidance=" + populated + "/" + steps.length + " navigable=" + field(model, "Q"));
        }
    }

    private static void verify(ClassLoader host, Context context, RoutePlan.Mode... modes) throws Exception {
        // A bend heading south-west exercises both signs of the latitude/longitude deltas.
        Coordinates origin = Coordinates.wgs84(39.9100, 116.4010);
        Coordinates middle = Coordinates.wgs84(39.9120, 116.4050);
        Coordinates farSideOfJunction = Coordinates.wgs84(39.91218, 116.4050);
        Coordinates destination = Coordinates.wgs84(39.9050, 116.3910);
        List<RoutePlan> plans = new ArrayList<>();
        for (RoutePlan.Mode mode : modes) {
            Coordinates nextRoad = mode == RoutePlan.Mode.DRIVING ? farSideOfJunction : middle;
            List<RoutePlan.Step> steps = Arrays.asList(
                new RoutePlan.Step(mode == RoutePlan.Mode.TRANSIT ? RoutePlan.Mode.WALKING : mode,
                        "到路口", Arrays.asList(origin.toGcj02(), middle.toGcj02()), 618),
                new RoutePlan.Step(mode, "前往终点", Arrays.asList(nextRoad.toGcj02(), destination.toGcj02()),
                        mode == RoutePlan.Mode.TRANSIT ? "示例公交线" : "",
                        mode == RoutePlan.Mode.TRANSIT ? "示例起点站" : "",
                        mode == RoutePlan.Mode.TRANSIT ? "示例终点站" : "", 982));
            if (mode == RoutePlan.Mode.DRIVING) {
                steps.set(1, steps.get(1).withTurn(RoutePlan.Turn.RIGHT));
            }
            int alternatives = modes.length == 1 ? 2 : RoutePlan.maxAlternatives(Provider.AMAP, mode);
            for (int i = 0; i < alternatives; i++) {
                int number = plans.size();
                plans.add(new RoutePlan(Provider.AMAP, mode, 1600 + number, number == 0 ? 901 : 4320 + number, steps));
            }
        }
        // Unsupported cycling lies between the supported tabs. Taxi follows them.
        List<Integer> tabModes = modes.length > 1 ? Arrays.asList(0, 1, 3, 2, 8) : java.util.Collections.emptyList();
        byte[] bytes = NativeRouteResponse.build(plans, waypoint(origin), origin, waypoint(destination), destination,
                tabModes, tabModes.isEmpty() ? -1 : 2);
        Object routes = parseRoutes(host, bytes);
        Class<?> model = routes.getClass();
        equal(plans.size(), call(routes, "c")); // number of native trip models
        equal(2, call(routes, "e")); // resolved waypoints
        for (int i = 0; i < 2; i++) {
            Object resolved = model.getMethod("j", int.class).invoke(routes, i);
            Object endpoint = field(field(field(resolved, "c"), "c"), "f");
            Coordinates expected = i == 0 ? origin : destination;
            equal(expected.latitude, field(endpoint, "c"));
            equal(expected.longitude, field(endpoint, "d"));
        }
        equal(true, call(routes, "t")); // native SUCCESS
        HashSet<String> drivingIds = new HashSet<>();
        for (int i = 0; i < plans.size(); i++) {
            RoutePlan plan = plans.get(i);
            RoutePlan.Mode mode = plan.mode;
            Object trip = model.getMethod("x", int.class).invoke(routes, i);
            String tripId = (String) call(trip, "M");
            equal(mode == RoutePlan.Mode.DRIVING, NativeRouteResponse.isProviderDriveTrip(tripId));
            if (mode == RoutePlan.Mode.DRIVING) equal(true, drivingIds.add(tripId));
            Class<?> level = host.loadClass("cjqq");
            equal(true, trip.getClass().getMethod("ad", level).invoke(trip, level.getField("f").get(null)));
            equal(mode == RoutePlan.Mode.DRIVING, trip.getClass().getMethod("ad", level).invoke(trip, level.getField("d").get(null)));
            Class<?> upgrade = host.loadClass("vtq");
            equal(false, upgrade.getMethod("v", trip.getClass(), int.class).invoke(null, trip, 3));
            equal(mode != RoutePlan.Mode.DRIVING, upgrade.getMethod("v", trip.getClass(), int.class).invoke(null, trip, 2));
            Object summary = call(trip, "x");
            Object distance = field(summary, "e"), time = field(summary, "f");
            equal(plan.distanceMeters, field(distance, "c"));
            equal(plan.durationSeconds, field(time, "c"));
            if (!((String) field(distance, "d")).contains("公里") || !((String) field(time, "d")).contains("分钟")
                    || i == 1 && !((String) field(time, "d")).contains("小时")) {
                throw new AssertionError("Missing display time or distance");
            }
            equal(mode == RoutePlan.Mode.WALKING ? 2 : mode == RoutePlan.Mode.TRANSIT ? 3 : 0, field(summary, "c"));
            equal(i, call(trip, "o")); // each alternative's compact polyline index
            Object line = model.getMethod("y", trip.getClass()).invoke(routes, trip);
            Coordinates[] vertices = mode == RoutePlan.Mode.DRIVING
                    ? new Coordinates[]{origin, middle, farSideOfJunction, destination}
                    : new Coordinates[]{origin, middle, destination};
            equal(vertices.length, call(line, "g"));
            for (int j = 0; j < vertices.length; j++) {
                Object vertex = line.getClass().getMethod("n", int.class).invoke(line, j);
                Object latLng = call(vertex, "v");
                if (Math.abs((Double) field(latLng, "a") - vertices[j].latitude) > 1e-6
                        || Math.abs((Double) field(latLng, "b") - vertices[j].longitude) > 1e-6) {
                    throw new AssertionError("Vertex " + j + " of " + mode);
                }
            }
            Object description = describe(host, context, routes, i, origin, destination);
            equal(vertices.length, call(field(description, "k"), "g"));
            equal(plan.distanceMeters, field(description, "I"));
            equal((long) plan.durationSeconds, call(field(description, "G"), "getSeconds"));
            // ygn builds the map callout's duration table from V(), not the list summary G.
            // ainp.e formats that value with axpr.l for the time printed on the route.
            Object mapDuration = call(description, "V");
            equal((long) plan.durationSeconds, call(mapDuration, "getSeconds"));
            if (mode == RoutePlan.Mode.TRANSIT) {
                Class<?> duration = host.loadClass("j$.time.Duration");
                Method formatMap = host.loadClass("axpr").getMethod("l", Context.class, duration,
                        boolean.class, boolean.class, boolean.class);
                Object expected = duration.getMethod("ofSeconds", long.class).invoke(null, (long) plan.durationSeconds);
                String[] text = (String[]) formatMap.invoke(null, context, mapDuration, false, false, false);
                String[] expectedText = (String[]) formatMap.invoke(null, context, expected, false, false, false);
                if (text[0].isEmpty() || !Arrays.equals(text, expectedText))
                    throw new AssertionError("Wrong route-map duration label");
            }
            StepProjectionFixture.verify(trip, plan, description);
            if (mode == RoutePlan.Mode.TRANSIT) {
                TransitProjectionFixture.verify(call(trip, "A"), plan);
                TransitBoardingFixture.verify(host, context, description, plan);
            }
        }
        if (modes.length > 1) {
            verifyTabs(host, routes, modes, plans, tabModes);
        }
    }

    /** Run the production local grouping, tab selection and detail-upgrade predicate on ART. */
    private static void verifyTabs(ClassLoader host, Object routes, RoutePlan.Mode[] modes, List<RoutePlan> plans, List<Integer> tabModes)
            throws Exception {
        Class<?> immutable = host.loadClass("com.google.common.collect.ImmutableList");
        Class<?> parameters = host.loadClass("cqzl");
        Object epoch = host.loadClass("j$.time.Instant").getField("EPOCH").get(null);
        NativePlaceResponse.Wire tabRequest = new NativePlaceResponse.Wire();
        for (int mode : tabModes) {
            NativePlaceResponse.Wire modeEntry = new NativePlaceResponse.Wire();
            modeEntry.integer(1, mode);
            NativePlaceResponse.Wire entry = new NativePlaceResponse.Wire();
            entry.message(1, modeEntry);
            tabRequest.message(1, entry);
        }
        NativePlaceResponse.Wire request = tabRequest;
        for (int tag : new int[]{13, 17, 6, 1}) {
            NativePlaceResponse.Wire wrapper = new NativePlaceResponse.Wire();
            wrapper.message(tag, request);
            request = wrapper;
        }
        Class<?> proto = host.loadClass("cnrh");
        Object nativeRequest = proto.getMethod("parseFrom", proto, byte[].class)
                .invoke(null, parameters.getField("a").get(null), request.toByteArray());
        Object state = host.loadClass("wzt").getConstructors()[0].newInstance(0L, false, false,
                epoch, nativeRequest, routes, epoch, immutable.getMethod("of").invoke(null));
        Class<?> grouping = host.loadClass("wys");
        Class<?> sessionFlags = host.loadClass("aapl");
        Class<?> dependencies = host.loadClass("crko");
        Object unused = java.lang.reflect.Proxy.newProxyInstance(host, new Class<?>[]{dependencies},
                (proxy, method, args) -> { throw new AssertionError("Unexpected flag service access"); });
        Object flags = sessionFlags.getConstructor(host.loadClass("azce"), dependencies)
                .newInstance(defaultFlags(host, "cgfi"), unused);
        Class<?> modeState = host.loadClass("xak");
        equal(true, modeState.getMethod("p", modeState).invoke(null, state)); // tab changes can reuse this response
        verifyTabSlots(routes, tabModes, 2, plans);
        Object adapter = grouping.getConstructors()[0].newInstance(flags, defaultFlags(host, "cgun"),
                defaultFlags(host, "cgtu"), defaultFlags(host, "cgkk"));
        List<?> builders = (List<?>) grouping.getMethod("f", host.loadClass("xak"), java.util.Map.class)
                .invoke(adapter, state, java.util.Collections.emptyMap());
        equal(modes.length, builders.size());
        Object upgrades = host.loadClass("wwe").getConstructors()[0].newInstance(null, null, null);
        Class<?> groupClass = host.loadClass("xaa");
        int globalIndex = 0;
        for (int modeIndex = 0; modeIndex < builders.size(); modeIndex++) {
            Object builder = builders.get(modeIndex);
            Object group = call(builder, "a");
            Object groupKind = field(call(group, "f"), "a");
            equal("PRIMARY_TRAVEL_MODE", ((Enum<?>) groupKind).name());
            equal(true, ((java.util.Set<?>) grouping.getField("b").get(null)).contains(groupKind));
            equal(false, upgrades.getClass().getMethod("b", groupClass).invoke(upgrades, group));
            Object tab = groupClass.getMethod("p").invoke(group);
            RoutePlan.Mode mode = modes[modeIndex];
            int count = (int) plans.stream().filter(plan -> plan.mode == mode).count();
            equal(count, call(tab, "c"));
            List<?> labels = (List<?>) field(call(tab, "w"), "b");
            equal(count, labels.size());
            for (int i = 0; i < count; i++) {
                Object trip = tab.getClass().getMethod("x", int.class).invoke(tab, i);
                equal(i, field(labels.get(i), "c"));
                equal(globalIndex, call(trip, "o"));
                Object summary = call(trip, "x");
                equal(NativeRouteTrip.travelMode(mode), field(summary, "c"));
                equal(plans.get(globalIndex++).distanceMeters, field(field(summary, "e"), "c"));
            }
        }
    }

    private static void verifyTabSlots(Object routes, List<Integer> tabModes, int selected, List<RoutePlan> plans)
            throws ReflectiveOperationException {
        Object metadata = field(field(routes, "b"), "r");
        equal(selected, field(metadata, "d"));
        List<?> slots = (List<?>) field(metadata, "c");
        equal(tabModes.size(), slots.size());
        for (int i = 0; i < slots.size(); i++) {
            int mode = tabModes.get(i);
            boolean supported = mode == 0 || mode == 2 || mode == 3;
            equal(supported ? 2 : 0, field(slots.get(i), "c"));
            if (supported) {
                List<?> groups = (List<?>) field(field(slots.get(i), "d"), "c");
                boolean hasPlans = plans.stream().anyMatch(p -> NativeRouteTrip.travelMode(p.mode) == mode);
                equal(hasPlans ? 1 : 0, groups.size());
            }
        }
    }

    // The shell process does not install Maps' application feature-flag registry.
    static Object defaultFlags(ClassLoader host, String message) throws Exception {
        Class<?> type = host.loadClass("azce");
        Object flags = type.getConstructors()[0].newInstance(null, null, null);
        java.lang.reflect.Field cached = type.getDeclaredField("f");
        cached.setAccessible(true);
        cached.set(flags, host.loadClass(message).getField("a").get(null));
        return flags;
    }

    static Object parseRoutes(ClassLoader host, byte[] bytes) throws ReflectiveOperationException {
        Class<?> message = host.loadClass("cnrh");
        Class<?> responseType = host.loadClass("cqzm");
        Object proto = message.getMethod("parseFrom", message, byte[].class)
                .invoke(null, responseType.getField("a").get(null), bytes);
        Class<?> model = host.loadClass("yho");
        return model.getConstructor(responseType).newInstance(proto);
    }

    static Object describe(ClassLoader host, Context context, Object routes, int index,
                           Coordinates origin, Coordinates destination) throws ReflectiveOperationException {
        Class<?> coordinate = host.loadClass("bkas");
        Class<?> place = host.loadClass("yjm");
        List<Object> places = new ArrayList<>();
        for (Coordinates point : new Coordinates[]{origin, destination}) {
            Object location = coordinate.getConstructor(double.class, double.class)
                    .newInstance(point.latitude, point.longitude);
            places.add(place.getMethod("Y", String.class, coordinate).invoke(null, "固定地点", location));
        }
        Class<?> descriptor = host.loadClass("yij"), parameters = host.loadClass("cqzi");
        Object builder = descriptor.getMethod("q", routes.getClass(), int.class, List.class, parameters)
                .invoke(null, routes, index, places, parameters.getField("a").get(null));
        return builder.getClass().getMethod("b", Context.class).invoke(builder, context);
    }

    static byte[] waypoint(Coordinates wgs) {
        NativePlaceResponse.Wire point = new NativePlaceResponse.Wire();
        point.number(3, wgs.latitude);
        point.number(4, wgs.longitude);
        NativePlaceResponse.Wire endpoint = new NativePlaceResponse.Wire();
        endpoint.message(3, point);
        return endpoint.toByteArray();
    }

    private static Object field(Object o, String name) throws ReflectiveOperationException {
        return o.getClass().getField(name).get(o);
    }

    private static Object call(Object o, String name) throws ReflectiveOperationException {
        return o.getClass().getMethod(name).invoke(o);
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + " but got " + actual);
    }
}
