package cn.mapsbridge.hook;

import android.content.Context;

import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Drives the 26.49 Live Trips JNI used by yat.i and yat.q in a separate ART process. */
final class TransitGuidanceFixture {
    private static RoutePlan.Step walk(Coordinates a, Coordinates b) {
        return new RoutePlan.Step(RoutePlan.Mode.WALKING, "步行至路口", List.of(a.toGcj02(), b.toGcj02()),
                (int) a.distanceMetersTo(b), 120);
    }

    static void verify(ClassLoader host, Context context, boolean rerouteOnly) throws Exception {
        Coordinates a = Coordinates.wgs84(23.10, 113.32), b = Coordinates.wgs84(23.101, 113.32);
        Coordinates c = Coordinates.wgs84(23.11, 113.32), d = Coordinates.wgs84(23.112, 113.32);
        Coordinates e = Coordinates.wgs84(23.122, 113.32), f = Coordinates.wgs84(23.124, 113.32);
        RoutePlan.Step ride = ride(b, c, RoutePlan.Vehicle.BUS, "示例公交线");
        for (Provider provider : List.of(Provider.AMAP, Provider.BAIDU)) {
            List<RoutePlan.Step> steps = new ArrayList<>(List.of(walk(a, b), ride, walk(c, d)));
            if (provider == Provider.BAIDU) {
                steps.add(ride(d, e, RoutePlan.Vehicle.METRO, "示例地铁线"));
                steps.add(walk(e, f));
            }
            Coordinates goal = steps.get(steps.size() - 1).geometry.get(1).toWgs84();
            int seconds = 0, meters = 0;
            for (RoutePlan.Step step : steps) {
                seconds += step.durationSeconds;
                meters += step.distanceMeters;
            }
            RoutePlan plan = new RoutePlan(provider, RoutePlan.Mode.TRANSIT, meters, seconds, steps,
                    false, System.currentTimeMillis() / 1000 + seconds);
            byte[] bytes = NativeRouteResponse.build(List.of(plan), RouteResponseArt.waypoint(a), a,
                    RouteResponseArt.waypoint(goal), goal, List.of(), -1, Set.of(RoutePlan.Mode.TRANSIT), null);
            Object routes = RouteResponseArt.parseRoutes(host, bytes);
            Object model = TransitEligibilityFixture.model(host, context, routes, a, goal);
            if (rerouteOnly) {
                TransitRerouteFixture.verify(host, context, model, plan, a, goal);
                continue;
            }
            byte[] noZone = TransitRequiredFieldsFixture.withoutRouteTimezone(bytes);
            Object oldModel = TransitEligibilityFixture.model(host, context, RouteResponseArt.parseRoutes(host, noZone), a, goal);
            List<Long> before = TransitBoardingFixture.verifyClock(host, context, oldModel, plan, "Z");
            List<Long> after = TransitBoardingFixture.verifyClock(host, context, model, plan, "Asia/Shanghai");
            if (!after.equals(before)) throw new AssertionError("Adding the boarding timezone changed epoch seconds");
            System.out.println("boarding timezone: UTC -> Asia/Shanghai, epoch unchanged, rides=" + after.size());
            byte[] preview = NativeRouteResponse.build(List.of(plan), RouteResponseArt.waypoint(a), a,
                    RouteResponseArt.waypoint(goal), goal, List.of(), -1);
            Object previewModel = TransitEligibilityFixture.model(host, context,
                    RouteResponseArt.parseRoutes(host, preview), a, goal);
            TransitEligibilityFixture.verify(host, model, previewModel, plan.estimatedArrivalEpochSeconds);
            if (replay(host, model, plan) > 40) throw new AssertionError("Ended before final walking approach");
            if (provider == Provider.AMAP) {
                TransitRequiredFieldsFixture.verify(host, context, a, goal, bytes);
                RoutePlan.Step transfer = new RoutePlan.Step(RoutePlan.Mode.WALKING, "走到换乘点", List.of(c.toGcj02()), 1, 1);
                List<RoutePlan.Step> withTransfer = List.of(walk(a, b), ride, transfer,
                        ride(c, e, RoutePlan.Vehicle.METRO, "示例地铁线"), walk(e, f));
                int totalMeters = withTransfer.stream().mapToInt(s -> s.distanceMeters).sum();
                int totalSeconds = withTransfer.stream().mapToInt(s -> s.durationSeconds).sum();
                RoutePlan changed = new RoutePlan(provider, plan.mode, totalMeters, totalSeconds, withTransfer,
                        false, System.currentTimeMillis() / 1000 + totalSeconds);
                byte[] guided = NativeRouteResponse.build(List.of(changed), RouteResponseArt.waypoint(a), a,
                        RouteResponseArt.waypoint(f), f, List.of(), -1, Set.of(RoutePlan.Mode.TRANSIT), null);
                Object live = TransitEligibilityFixture.model(host, context, RouteResponseArt.parseRoutes(host, guided), a, f);
                if (replay(host, live, changed) > 40) throw new AssertionError("Incomplete point-transfer trip");
            }
        }
    }

    static void publicSamples(ClassLoader host, Context context) throws Exception {
        java.util.Scanner input = new java.util.Scanner(System.in, "UTF-8").useDelimiter("\\A");
        org.json.JSONArray responses = new org.json.JSONArray(input.next());
        Coordinates origin = Coordinates.wgs84(23.1085, 113.3190), goal = Coordinates.wgs84(23.1406, 113.3199);
        for (int i = 0; i < responses.length(); i++) {
            Provider provider = i == 0 ? Provider.AMAP : Provider.BAIDU;
            List<RoutePlan> plans = dev.mapsbridge.core.TransitNavigationSamples.decode(provider,
                    responses.getJSONObject(i).toString(), origin, goal);
            mixed(host, context, plans, origin, goal);
            int accepted = 0;
            for (RoutePlan plan : plans) {
                if (!NativeRouteTransit.canGuide(plan)) continue;
                byte[] bytes = NativeRouteResponse.build(List.of(plan), RouteResponseArt.waypoint(origin), origin,
                        RouteResponseArt.waypoint(goal), goal, List.of(), -1, Set.of(RoutePlan.Mode.TRANSIT), null);
                Object routes = RouteResponseArt.parseRoutes(host, bytes);
                replay(host, TransitEligibilityFixture.model(host, context, routes, origin, goal), plan);
                accepted++;
            }
            if (accepted == 0) throw new AssertionError("No eligible public transit route");
            System.out.println("Public transit " + provider + " eligible=" + accepted + " total=" + plans.size());
        }
    }

    private static void mixed(ClassLoader host, Context context, List<RoutePlan> plans, Coordinates origin,
                              Coordinates goal) throws Exception {
        byte[] bytes = NativeRouteResponse.build(plans, RouteResponseArt.waypoint(origin), origin,
                RouteResponseArt.waypoint(goal), goal, List.of(), -1, Set.of(RoutePlan.Mode.TRANSIT), null);
        Object routes = RouteResponseArt.parseRoutes(host, bytes);
        List<Object> models = new ArrayList<>();
        for (int i = 0; i < plans.size(); i++) models.add(TransitEligibilityFixture.model(host, context, routes, origin, goal, i));
        Class<?> groupType = host.loadClass("yiq");
        Set<String> issued = new LinkedHashSet<>();
        for (Object model : models) {
            Object trip = model.getClass().getField("ac").get(model);
            String id = (String) call(trip, "M");
            if (NativeRouteResponse.navigationTripMode(id) == RoutePlan.Mode.TRANSIT) issued.add(id);
        }
        NativeTransitCandidates adapter = new NativeTransitCandidates(host, issued::contains);
        for (int i = 0; i < plans.size(); i++) {
            Object group = groupType.getMethod("h", int.class, List.class).invoke(null, i, models);
            Object filtered = adapter.filter(group);
            if (!NativeRouteTransit.canGuide(plans.get(i))) {
                if (filtered != group) throw new AssertionError("A selected preview was changed");
                continue;
            }
            if (groupType.getMethod("f").invoke(filtered) != models.get(i)) throw new AssertionError("Wrong active transit trip");
            if (((List<?>) groupType.getMethod("b").invoke(group)).size() != plans.size()) {
                throw new AssertionError("Filtering changed the original directions list");
            }
            if (new NativeTransitCandidates(host, ignored -> false).filter(group) != group) {
                throw new AssertionError("Unissued selected trip changed candidates");
            }
            List<?> retained = (List<?>) groupType.getMethod("b").invoke(filtered);
            for (int j = 0; j < plans.size(); j++) {
                int mapped = adapter.sessionIndex(filtered, j);
                if (mapped < 0) {
                    if (NativeRouteTransit.canGuide(plans.get(j))) throw new AssertionError("Lost a navigable alternative");
                } else {
                    Object changedSelection = groupType.getMethod("k", int.class).invoke(filtered, mapped);
                    if (groupType.getMethod("f").invoke(changedSelection) != models.get(j)
                            || adapter.sessionIndex(changedSelection, i) != retained.indexOf(models.get(i))) {
                        throw new AssertionError("Wrong selection on a subsequent Live Trips update");
                    }
                }
            }
            int mappedIndex = adapter.sessionIndex(filtered, i);
            if (retained.get(mappedIndex) != models.get(i) || !accepts(host, new ArrayList<>(retained), mappedIndex))
                throw new AssertionError("Mixed transit group cannot start its actual selected trip");
            List<Object> reordered = new ArrayList<>(models);
            reordered.add(0, reordered.remove(i)); // wyh.j adds the currently selected candidate first
            boolean original = accepts(host, models, i), reorderedGroup = accepts(host, reordered, 0);
            boolean single = accepts(host, List.of(models.get(i)), 0);
            System.out.println(plans.get(i).provider + " selected=" + i + " candidates=" + models.size()
                    + " original=" + original + " selectedFirst=" + reorderedGroup + " selectedAlone=" + single
                    + " retained=" + retained.size() + " remappedTo=" + mappedIndex);
        }
    }

    private static boolean accepts(ClassLoader host, List<Object> models, int selected) throws Exception {
        Object group = host.loadClass("yiq").getMethod("h", int.class, List.class).invoke(null, selected, models);
        byte[] trips = (byte[])host.loadClass("yzq").getMethod("aC", Iterable.class).invoke(null, group);
        Class<?> type = host.loadClass("com.google.android.apps.gmm.directions.livetrips.jni.LiveTripsGuiderJni");
        Object engine = type.getConstructor().newInstance();
        long ptr = (long) call(engine, "e");
        try {
            return (boolean) type.getMethod("nativeStartGuiding", long.class, byte[].class, byte[].class,
                    int.class, int.class, byte[].class).invoke(engine, ptr, trips, new byte[0], selected, 3, new byte[0]);
        } finally {
            type.getMethod("nativeStopGuiding", long.class).invoke(engine, ptr);
            call(engine, "c");
        }
    }

    private static RoutePlan.Step ride(Coordinates a, Coordinates b, RoutePlan.Vehicle vehicle, String line) {
        Coordinates via = Coordinates.wgs84((a.latitude + b.latitude) / 2, (a.longitude + b.longitude) / 2).toGcj02();
        return new RoutePlan.Step(RoutePlan.Mode.TRANSIT, "乘车到下车站", List.of(a.toGcj02(), via, b.toGcj02()),
                line, "上车站", "下车站", (int) a.distanceMetersTo(b), 300, vehicle, 0x138051,
                "下车站", 2, 300, List.of(new RoutePlan.Stop("中途站", via)), "广州", "local-line");
    }

    private static Object call(Object instance, String name) throws Exception {
        return instance.getClass().getMethod(name).invoke(instance);
    }

    static double replay(ClassLoader host, Object model, RoutePlan plan) throws Exception {
        Class<?> type = host.loadClass("com.google.android.apps.gmm.directions.livetrips.jni.LiveTripsGuiderJni");
        Object engine = type.getConstructor().newInstance();
        long ptr = (long) call(engine, "e");
        byte[] trips = (byte[]) host.loadClass("yzq").getMethod("aC", Iterable.class).invoke(null, List.of(model));
        Method start = type.getMethod("nativeStartGuiding", long.class, byte[].class, byte[].class, int.class,
                int.class, byte[].class);
        Method update = type.getMethod("nativeOnLocationUpdate", long.class, double.class, double.class,
                double.class, double.class, double.class, double.class, boolean.class, byte[].class, boolean.class,
                long.class);
        try {
            Class<?> duration = host.loadClass("j$.time.Duration");
            Object now = duration.getMethod("ofMillis", long.class).invoke(null, System.currentTimeMillis());
            var ctor = host.loadClass("ajtz").getDeclaredConstructor(duration, duration);
            ctor.setAccessible(true);
            Object location = ctor.newInstance(now, now);
            Coordinates origin = plan.steps.get(0).geometry.get(0).toWgs84();
            location.getClass().getMethod("s", double.class, double.class).invoke(location, origin.latitude, origin.longitude);
            location.getClass().getMethod("m", float.class).invoke(location, 4f);
            Object fix = host.loadClass("yzq").getMethod("az", host.loadClass("ajua")).invoke(null, call(location, "a"));
            boolean ok = (boolean) start.invoke(engine, ptr, trips, (byte[]) call(fix, "toByteArray"), 0, 3, new byte[0]);
            if (!ok) throw new AssertionError("Transit candidate rejected by nativeStartGuiding");
            byte[] pressed = (byte[]) type.getMethod("nativeForceStartSession", long.class).invoke(engine, ptr);
            Class<?> base = host.loadClass("cnrh");
            Method parse = base.getMethod("parseFrom", base, byte[].class);
            Object defaults = host.loadClass("chdp").getField("a").get(null);
            Object started = parse.invoke(null, defaults, pressed);
            if (((List<?>) started.getClass().getField("c").get(started)).isEmpty()) throw new AssertionError("No session event");
            long time = System.currentTimeMillis();
            Set<Integer> groups = new LinkedHashSet<>(), matched = new LinkedHashSet<>();
            double endGap = Double.NaN;
            int endGroup = -1;
            Set<String> stopProgress = new LinkedHashSet<>();
            Method stopPosition = host.loadClass("zhi").getDeclaredMethod("o", host.loadClass("chdh"));
            stopPosition.setAccessible(true);
            int totalGroups = 0;
            RoutePlan.Mode previous = null;
            List<Coordinates> finalLeg = plan.steps.get(plan.steps.size() - 1).geometry;
            Coordinates goal = finalLeg.get(finalLeg.size() - 1).toWgs84();
            for (RoutePlan.Step step : plan.steps) {
                if (step.mode == RoutePlan.Mode.TRANSIT || step.mode != previous) totalGroups++;
                previous = step.mode;
                double speed = step.mode == RoutePlan.Mode.TRANSIT ? 7 : 1.5;
                for (int i = 1; i < step.geometry.size(); i++) {
                    Coordinates a = step.geometry.get(i - 1).toWgs84(), b = step.geometry.get(i).toWgs84();
                    double length = a.distanceMetersTo(b);
                    double east = (b.longitude - a.longitude) * Math.cos(Math.toRadians(a.latitude));
                    double bearing = (Math.toDegrees(Math.atan2(east, b.latitude - a.latitude)) + 360) % 360;
                    int samples = Math.max(1, (int) (length / 5));
                    for (int j = 0; j <= samples; j++) {
                        double t = j / (double) samples;
                        Coordinates point = Coordinates.wgs84(a.latitude + (b.latitude - a.latitude) * t,
                                a.longitude + (b.longitude - a.longitude) * t);
                        byte[] result = (byte[]) update.invoke(engine, ptr, point.latitude, point.longitude, 3., speed, bearing,
                                4., false, new byte[0], true, time);
                        time += Math.max(1L, Math.round(length / samples / speed * 1000));
                        Object rsp = parse.invoke(null, defaults, result);
                        Object match = call(engine, "a");
                        if (match.getClass().getField("i").getBoolean(match)) {
                            matched.add(match.getClass().getField("d").getInt(match));
                        }
                        for (Object event : (List<?>) rsp.getClass().getField("c").get(rsp)) {
                            int kind = event.getClass().getField("b").getInt(event);
                            Object body = event.getClass().getField("c").get(event);
                            if (kind == 13) {
                                int group = body.getClass().getField("f").getInt(body);
                                groups.add(group);
                                Object ride = body.getClass().getField("j").get(body);
                                if (ride != null) {
                                    float position = (float) stopPosition.invoke(null, ride);
                                    stopProgress.add(group + "/" + (int) Math.floor(position));
                                }
                            }
                            if (kind == 3 && Double.isNaN(endGap)) {
                                endGroup = totalGroups - 1;
                                endGap = point.distanceMetersTo(goal);
                            }
                        }
                    }
                }
            }
            if (groups.size() != totalGroups || matched.size() < totalGroups || !Double.isFinite(endGap) || endGroup != totalGroups - 1) {
                throw new AssertionError("Native transit progress: groups=" + groups + " maneuvers=" + matched + " endGap=" + endGap);
            }
            System.out.println("provider=" + plan.provider + " LiveTrips nativeStartGuiding=true groups=" + groups
                    + " matchedManeuvers=" + matched + " stopProgress=" + stopProgress + " sessionEndedMetersFromGoal=" + Math.round(endGap));
            return endGap;
        } finally {
            type.getMethod("nativeStopGuiding", long.class).invoke(engine, ptr);
            call(engine, "c");
        }
    }
}
