package com.ypemc.mapferry.hook;

import android.content.Context;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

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
            var incomplete = new RoutePlan.Step(RoutePlan.Mode.TRANSIT, "乘车", ride.geometry,
                    "", "", "", ride.distanceMeters, -1, RoutePlan.Vehicle.UNKNOWN, -1, "", -1);
            var partialSteps = new ArrayList<>(steps);
            partialSteps.set(1, incomplete);
            var partial = new RoutePlan(provider, plan.mode, meters, seconds, partialSteps);
            RoutePlan offHours = plan.withEstimatedArrival(0);
            mixed(host, context, List.of(offHours, plan, partial), a, goal);
            mixed(host, context, List.of(plan, offHours, plan), a, goal);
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
            verifySparseRide(host, context, plan, a, goal);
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

    private static void verifySparseRide(ClassLoader host, Context context, RoutePlan plan,
                                         Coordinates start, Coordinates goal) throws Exception {
        List<RoutePlan.Step> steps = new ArrayList<>(plan.steps);
        RoutePlan.Step ride = steps.get(1);
        // The first provider supplies only a count. The second retains a named intermediate
        // and a known point between two gaps. Neither case changes the real ride geometry.
        List<RoutePlan.Stop> rows = plan.provider == Provider.AMAP ? List.of() : List.of(
                new RoutePlan.Stop("东桥", null), new RoutePlan.Stop("中途站", ride.geometry.get(1)),
                new RoutePlan.Stop("西桥", null));
        int count = rows.isEmpty() ? 9 : 4;
        steps.set(1, new RoutePlan.Step(ride.mode, ride.instruction, ride.geometry, ride.lineName, ride.departureStop,
                ride.arrivalStop, ride.distanceMeters, ride.durationSeconds, ride.vehicle, ride.lineColorRgb,
                ride.headsign, count, ride.durationSeconds, rows));
        RoutePlan sparse = plan.withSteps(steps);
        byte[] bytes = NativeRouteResponse.build(List.of(sparse), RouteResponseArt.waypoint(start), start,
                RouteResponseArt.waypoint(goal), goal, List.of(), -1, Set.of(RoutePlan.Mode.TRANSIT), null);
        Object routes = RouteResponseArt.parseRoutes(host, bytes);
        Object trip = routes.getClass().getMethod("x", int.class).invoke(routes, 0);
        TransitProjectionFixture.verify(call(trip, "A"), sparse);
        Object live = TransitEligibilityFixture.model(host, context, routes, start, goal);
        TransitBoardingFixture.verify(host, context, live, sparse);
        Progress estimated = progress(host, List.of(live), 0, sparse);
        // A short final interval may be inside Maps' alighting radius. Compare the real
        // transition with a fully positioned control instead of requiring one event per stop.
        List<RoutePlan.Stop> control = new ArrayList<>();
        for (RoutePlan.Stop stop : TransitStopPositions.project(steps.get(1))) {
            control.add(new RoutePlan.Stop("样例站" + (control.size() + 1), stop.location));
        }
        steps.set(1, new RoutePlan.Step(ride.mode, ride.instruction, ride.geometry, ride.lineName, ride.departureStop,
                ride.arrivalStop, ride.distanceMeters, ride.durationSeconds, ride.vehicle, ride.lineColorRgb,
                ride.headsign, count, ride.durationSeconds, control));
        RoutePlan complete = plan.withSteps(steps);
        byte[] answer = NativeRouteResponse.build(List.of(complete), RouteResponseArt.waypoint(start), start,
                RouteResponseArt.waypoint(goal), goal, List.of(), -1, Set.of(RoutePlan.Mode.TRANSIT), null);
        Object baseline = TransitEligibilityFixture.model(host, context, RouteResponseArt.parseRoutes(host, answer), start, goal);
        Progress known = progress(host, List.of(baseline), 0, complete);
        if (!estimated.equals(known) || !Double.isFinite(known.afterRide) || known.endGap > 40
                || !known.stations.contains("1/" + (count - 2))) {
            throw new AssertionError("Sparse ride " + estimated + " vs control " + known);
        }
        System.out.println("verifiedSparseRide=" + plan.provider + " stops=" + count
                + " controlMatches=true transitionMetres=" + Math.round(known.afterRide));
    }

    static void publicSamples(ClassLoader host, Context context) throws Exception {
        java.util.Scanner input = new java.util.Scanner(System.in, "UTF-8").useDelimiter("\\A");
        org.json.JSONArray responses = new org.json.JSONArray(input.next());
        Coordinates origin = Coordinates.wgs84(23.1085, 113.3190), goal = Coordinates.wgs84(23.1406, 113.3199);
        for (int i = 0; i < responses.length(); i++) {
            Provider provider = i == 0 ? Provider.AMAP : Provider.BAIDU;
            List<RoutePlan> plans = com.ypemc.mapferry.core.TransitNavigationSamples.decode(provider,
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
        int active = -1;
        for (int i = 0; i < plans.size(); i++) {
            Object model = models.get(i);
            String id = (String) call(model.getClass().getField("ac").get(model), "M");
            boolean guideable = NativeRouteTransit.canGuide(plans.get(i));
            if (guideable != (NativeRouteResponse.navigationTripMode(id) == RoutePlan.Mode.TRANSIT))
                throw new AssertionError("Incorrect eligibility for a mixed transit candidate");
            if (guideable) active = i;
        }
        if (active < 0) return;
        for (int i = 0; i < plans.size(); i++) {
            Object group = groupType.getMethod("h", int.class, List.class).invoke(null, i, models);
            if (groupType.getMethod("f").invoke(group) != models.get(i)
                    || !groupType.getMethod("b").invoke(group).equals(models)) {
                throw new AssertionError("Native transit order changed");
            }
            if (!NativeRouteTransit.canGuide(plans.get(i))) {
                TransitEligibilityFixture.verify(host, models.get(active), models.get(i),
                        plans.get(active).estimatedArrivalEpochSeconds);
                TransitBoardingFixture.verify(host, context, models.get(i), plans.get(i));
                continue;
            }
            for (int j = 0; j < plans.size(); j++) {
                Object updated = groupType.getMethod("k", int.class).invoke(group, j);
                if (groupType.getMethod("f").invoke(updated) != models.get(j))
                    throw new AssertionError("Live Trips native selection changed index");
            }
            List<Object> reordered = new ArrayList<>(models);
            reordered.add(0, reordered.remove(i)); // wyh.j puts the selected candidate first
            if (!accepts(host, models, i) || !accepts(host, reordered, 0)
                    || !accepts(host, List.of(models.get(i)), 0)) {
                throw new AssertionError("Live Trips rejected mixed alternatives, selected=" + i);
            }
            if (replay(host, models, i, plans.get(i)) > 40) throw new AssertionError("Mixed approach ended early");
            System.out.println(plans.get(i).provider + " selected=" + i + " candidates=" + models.size()
                    + " original=true selectedFirst=true selectedAlone=true");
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
        return replay(host, List.of(model), 0, plan);
    }

    private static double replay(ClassLoader host, List<Object> models, int selected, RoutePlan plan) throws Exception {
        return progress(host, models, selected, plan).endGap;
    }

    private record Progress(List<String> stations, double afterRide, double endGap) {}

    private static Progress progress(ClassLoader host, List<Object> models, int selected, RoutePlan plan) throws Exception {
        Class<?> type = host.loadClass("com.google.android.apps.gmm.directions.livetrips.jni.LiveTripsGuiderJni");
        Object engine = type.getConstructor().newInstance();
        long ptr = (long) call(engine, "e");
        byte[] trips = (byte[]) host.loadClass("yzq").getMethod("aC", Iterable.class).invoke(null, models);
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
            boolean ok = (boolean) start.invoke(engine, ptr, trips, (byte[]) call(fix, "toByteArray"), selected, 3, new byte[0]);
            if (!ok) throw new AssertionError("Transit candidate rejected by nativeStartGuiding");
            byte[] pressed = (byte[]) type.getMethod("nativeForceStartSession", long.class).invoke(engine, ptr);
            Class<?> base = host.loadClass("cnrh");
            Method parse = base.getMethod("parseFrom", base, byte[].class);
            Object defaults = host.loadClass("chdp").getField("a").get(null);
            Object started = parse.invoke(null, defaults, pressed);
            if (((List<?>) started.getClass().getField("c").get(started)).isEmpty()) throw new AssertionError("No session event");
            long time = System.currentTimeMillis();
            Set<Integer> groups = new LinkedHashSet<>(), matched = new LinkedHashSet<>();
            double endGap = Double.NaN, afterRide = Double.NaN;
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
                                if (groups.add(group) && group == 2 && plan.steps.size() > 1) {
                                    List<Coordinates> shape = plan.steps.get(1).geometry;
                                    afterRide = point.distanceMetersTo(shape.get(shape.size() - 1).toWgs84());
                                }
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
            return new Progress(new ArrayList<>(stopProgress), afterRide, endGap);
        } finally {
            type.getMethod("nativeStopGuiding", long.class).invoke(engine, ptr);
            call(engine, "c");
        }
    }
}
