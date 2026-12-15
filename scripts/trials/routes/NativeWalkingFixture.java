package com.ypemc.mapferry.hook;

import android.content.Context;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.Scanner;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import com.ypemc.mapferry.ipc.RouteClientFixture;
import com.ypemc.mapferry.core.WalkingNavigationSamples;
import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Fixed walking itinerary decoded and replayed with the installed Maps 26.49 native guider. */
final class NativeWalkingFixture {
    static void verify(ClassLoader host, Context context, boolean haveSamples) throws Exception {
        Coordinates[] points = {Coordinates.wgs84(39.9100, 116.4010), Coordinates.wgs84(39.9100, 116.4030),
                Coordinates.wgs84(39.9120, 116.4030), Coordinates.wgs84(39.9120, 116.4050)};
        List<String> words = Arrays.asList("向东步行", "左转向北步行", "右转向东步行", "到达目的地");
        List<RoutePlan.Step> steps = new ArrayList<>();
        int total = 0;
        for (int i = 0; i < 3; i++) {
            int distance = (int) Math.round(points[i].distanceMetersTo(points[i + 1]));
            total += distance;
            steps.add(new RoutePlan.Step(RoutePlan.Mode.WALKING, words.get(i),
                    Arrays.asList(points[i].toGcj02(), points[i + 1].toGcj02()), distance,
                    (int) Math.round(distance / 1.4)).withTurn(i == 1 ? RoutePlan.Turn.LEFT :
                    i == 2 ? RoutePlan.Turn.RIGHT : RoutePlan.Turn.UNKNOWN).withEnteringInstruction(words.get(i)));
        }
        RoutePlan plan = new RoutePlan(Provider.AMAP, RoutePlan.Mode.WALKING, total,
                (int) Math.round(total / 1.4), steps, true);
        for (Set<RoutePlan.Mode> modes : List.of(Set.<RoutePlan.Mode>of(), Set.of(RoutePlan.Mode.DRIVING))) {
            model(host, context, plan, points[0], points[3], modes, false);
        }
        Object selected = model(host, context, plan, points[0], points[3], Set.of(RoutePlan.Mode.WALKING), true);
        replay(host, selected, plan, points[3]);
        NativeDrivingReplayFixture.verifyWalkingDetour(host, selected, plan);
        // A location adapter has already shifted the Maps samples. The IPC origin
        // must still be WGS84 and the native guider must finish on the road-map goal.
        Coordinates shifted = points[0].toGcj02(), goal = points[3].toGcj02();
        NativeRouteRequest live = NativeRouteRequest.parse(RouteRequestFixture.sampleWalk(shifted, points[3], true))
                .withCurrentLocation(shifted);
        if (live.origin.distanceMetersTo(points[0]) > .001) throw new AssertionError("Double-shifted origin");
        byte[] response = NativeRouteResponse.buildPreview(List.of(plan), live, Set.of(RoutePlan.Mode.WALKING),
                null, Coordinates.Crs.GCJ02);
        Object routes = RouteResponseArt.parseRoutes(host, response);
        Object road = RouteResponseArt.describe(host, context, routes, 0, shifted, goal);
        checkModel(road, plan, true);
        replay(host, road, plan, goal);
        verifyReplacement(host, context, plan, points[0], points[3]);
        for (int lateral : new int[]{0, 3, 6, 9, 10, 11, 15, 20, 30}) nearEndpoint(host, context, lateral);
        if (haveSamples) verifyResponses(host, context);
    }

    private static void verifyResponses(ClassLoader host, Context context) throws Exception {
        Coordinates origin = Coordinates.wgs84(23.108500, 113.319000);
        Coordinates goal = Coordinates.wgs84(23.108270, 113.310870);
        JSONArray samples;
        try (Scanner scanner = new Scanner(System.in, StandardCharsets.UTF_8.name()).useDelimiter("\\A")) {
            samples = new JSONArray(scanner.next());
        }
        for (int index = 0; index < samples.length(); index++) {
            Provider provider = index % 2 == 0 ? Provider.AMAP : Provider.BAIDU;
            boolean reroute = index == 2 || index == 3;
            Coordinates start = origin;
            if (reroute) start = Coordinates.wgs84(23.106900, 113.319000);
            if (index >= 4) start = Coordinates.wgs84(23.10636406, 113.31264284);
            List<RoutePlan> decoded = WalkingNavigationSamples.decode(provider,
                    samples.getJSONObject(index).toString(), start, goal);
            List<RoutePlan> plans = RouteClientFixture.roundTripRoad(decoded, RoutePlan.Mode.WALKING);
            if (plans.isEmpty()) throw new AssertionError("Missing walking alternatives");
            if (reroute) {
                Object selected = NativeRerouteFixture.readReplacement(host, context, start, goal, plans);
                RoutePlan first = plans.get(0);
                checkModel(selected, first, true);
                replay(host, selected, first, goal);
                System.out.println("walkingReplacementNativeAccepted=true provider=" + provider + " meters=" + first.distanceMeters);
            } else {
                byte[] bytes = NativeRouteResponse.build(plans, RouteResponseArt.waypoint(start), start,
                        RouteResponseArt.waypoint(goal), goal, Collections.emptyList(), -1, Set.of(RoutePlan.Mode.WALKING), null);
                Object routes = RouteResponseArt.parseRoutes(host, bytes);
                for (int option = 0; option < plans.size(); option++) {
                    Object selected = RouteResponseArt.describe(host, context, routes, option, start, goal);
                    checkModel(selected, plans.get(option), true);
                    replay(host, selected, plans.get(option), goal);
                }
            }
        }
    }

    private static void replay(ClassLoader host, Object model, RoutePlan plan, Coordinates goal) throws Exception {
        NativeDrivingReplayFixture.ProviderDriveResult result =
                NativeDrivingReplayFixture.verifyProviderPlan(host, model, plan, goal);
        List<Integer> expected = new ArrayList<>();
        for (int i = 0; i <= plan.steps.size(); i++) expected.add(i);
        if (!result.steps.equals(expected) || !result.completeAfterRoadHold) {
            throw new AssertionError("Walking itinerary did not advance through the destination at the road endpoint");
        }
    }

    private static Object model(ClassLoader host, Context context, RoutePlan plan, Coordinates from, Coordinates goal,
                                Set<RoutePlan.Mode> modes, boolean guided) throws Exception {
        byte[] bytes = NativeRouteResponse.build(Collections.singletonList(plan), RouteResponseArt.waypoint(from), from,
                RouteResponseArt.waypoint(goal), goal, Collections.emptyList(), -1, modes, null);
        Object routes = RouteResponseArt.parseRoutes(host, bytes);
        Object model = RouteResponseArt.describe(host, context, routes, 0, from, goal);
        checkModel(model, plan, guided);
        return model;
    }

    private static void checkModel(Object model, RoutePlan plan, boolean guided) throws Exception {
        Object trip = model.getClass().getField("ac").get(model);
        String id = (String) trip.getClass().getMethod("M").invoke(trip);
        String mode = ((Enum<?>) model.getClass().getField("g").get(model)).name();
        String detail = ((Enum<?>) trip.getClass().getMethod("w").invoke(trip)).name();
        if (!mode.equals("WALK") || !detail.equals(guided ? "TURN_BY_TURN" : "TURN_BY_TURN_STEPS")
                || model.getClass().getField("Q").getBoolean(model) != guided
                || NativeRouteResponse.navigationTripMode(id) != (guided ? RoutePlan.Mode.WALKING : null)
                || NativeRouteResponse.navigationTripProvider(id) != (guided ? plan.provider : null)) {
            throw new AssertionError("Wrong guide, detail or local trip identity, expected=" + guided + " mode=" + mode + " detail=" + detail + " meters=" + plan.distanceMeters);
        }
        if (guided) {
            Object[] steps = (Object[]) model.getClass().getField("j").get(model);
            if (steps.length != plan.steps.size() + 1) throw new AssertionError("Missing walking maneuvers");
            for (int i = 0; i < steps.length; i++) {
                Object step = steps[i];
                Object duration = step.getClass().getField("m").get(step);
                long expectedSeconds = i == 0 ? 0 : plan.steps.get(i - 1).durationSeconds;
                if (!Long.valueOf(expectedSeconds).equals(duration.getClass().getMethod("getSeconds").invoke(duration))) {
                    throw new AssertionError("Wrong time on walking segment ending at step " + i);
                }
                if (i > 0 && i < plan.steps.size()) {
                    RoutePlan.Turn action = plan.steps.get(i).turn;
                    String side = ((Enum<?>) step.getClass().getField("d").get(step)).name();
                    if (action == RoutePlan.Turn.LEFT && !side.equals("SIDE_LEFT")
                            || action == RoutePlan.Turn.RIGHT && !side.equals("SIDE_RIGHT")) {
                        throw new AssertionError("Walking maneuver side disagrees with the provider");
                    }
                }
                List<?> cues = (List<?>) step.getClass().getField("E").get(step);
                String expected = i == plan.steps.size() ? "目的地" : plan.steps.get(i).enteringInstruction;
                boolean matched = false;
                for (Object cue : cues) {
                    matched |= expected.equals(cue.getClass().getMethod("b").invoke(cue));
                }
                if (!matched) throw new AssertionError("Wrong walking instruction at step " + i);
            }
        }
    }

    private static void verifyReplacement(ClassLoader host, Context context, RoutePlan plan, Coordinates origin,
                                          Coordinates goal) throws Exception {
        Object replacement = NativeRerouteFixture.readReplacement(host, context, origin, goal, Collections.singletonList(plan));
        checkModel(replacement, plan, true);
        replay(host, replacement, plan, goal);
        System.out.println("walkingReplacementNativeAccepted=true provider=" + plan.provider + " meters=" + plan.distanceMeters);
    }

    /** The first eastbound edge passes the endpoint; the actual final approach comes from the north. */
    private static void nearEndpoint(ClassLoader host, Context context, int lateral) throws Exception {
        Coordinates goal = Coordinates.wgs84(39.912, 116.403);
        double north = 180 / (Math.PI * 6371008.8);
        double east = north / Math.cos(Math.toRadians(goal.latitude));
        Coordinates[] points = {Coordinates.wgs84(goal.latitude + north * lateral, goal.longitude - east * 200),
                Coordinates.wgs84(goal.latitude + north * lateral, goal.longitude + east * 200),
                Coordinates.wgs84(goal.latitude + north * 260, goal.longitude + east * 200),
                Coordinates.wgs84(goal.latitude + north * 260, goal.longitude), goal};
        List<String> cues = Arrays.asList("向东步行", "左转向北步行", "左转向西步行", "左转向南步行", "到达目的地");
        List<RoutePlan.Step> steps = new ArrayList<>();
        int total = 0;
        for (int i = 0; i < points.length - 1; i++) {
            int length = (int) Math.round(points[i].distanceMetersTo(points[i + 1]));
            total += length;
            steps.add(new RoutePlan.Step(RoutePlan.Mode.WALKING, cues.get(i),
                    Arrays.asList(points[i].toGcj02(), points[i + 1].toGcj02()), length, (int) Math.round(length / 1.4))
                    .withTurn(i == 0 ? RoutePlan.Turn.UNKNOWN : RoutePlan.Turn.LEFT).withEnteringInstruction(cues.get(i)));
        }
        RoutePlan plan = new RoutePlan(Provider.AMAP, RoutePlan.Mode.WALKING, total, (int) Math.round(total / 1.4), steps, true);
        boolean safe = lateral > 10;
        if (lateral == 6 || lateral == 20) {
            List<Coordinates> shape = new ArrayList<>();
            for (Coordinates point : points) shape.add(point.toGcj02());
            RoutePlan.Step oneRoad = new RoutePlan.Step(RoutePlan.Mode.WALKING, "沿步道前往目的地", shape, total,
                    plan.durationSeconds).withEnteringInstruction("沿步道前行");
            RoutePlan oneStep = new RoutePlan(Provider.AMAP, plan.mode, total, plan.durationSeconds,
                    Collections.singletonList(oneRoad), true);
            model(host, context, oneStep, points[0], goal, Set.of(RoutePlan.Mode.WALKING), safe);
        }
        model(host, context, plan, points[0], goal, Set.of(RoutePlan.Mode.WALKING), safe);
        // Independently run the host semantics even when production kept this particular alternative in preview.
        byte[] original = NativeRouteResponse.build(Collections.singletonList(plan), RouteResponseArt.waypoint(points[0]),
                points[0], RouteResponseArt.waypoint(goal), goal, Collections.emptyList(), -1);
        byte[] enriched = NativeGuidanceDataFixture.withActionCues(original, cues, Collections.nCopies(cues.size(), 0));
        Object routes = RouteResponseArt.parseRoutes(host, enriched);
        Object model = RouteResponseArt.describe(host, context, routes, 0, points[0], goal);
        NativeDrivingReplayFixture.ProviderDriveResult result = NativeDrivingReplayFixture.verifyProviderPlan(host, model, plan, goal);
        if (!result.completeAfterRoadHold || (result.firstCompleteAt > total - 20) != safe) {
            throw new AssertionError("Unexpected first arrival at earlier clearance " + lateral);
        }
        System.out.println("walkEarlierLateralMeters=" + lateral + " firstCompleteAtTraceMeter="
                + Math.round(result.firstCompleteAt) + " length=" + total + " traceSteps=" + result.steps);
    }
}
