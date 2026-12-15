package com.ypemc.mapferry.hook;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Scanner;

import com.ypemc.mapferry.ipc.RouteClientFixture;
import com.ypemc.mapferry.core.BaiduDrivingSamples;
import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Read public-landmark Baidu samples on stdin. Print eligibility and progress, not the responses. */
final class BaiduNavigationFixture {
    private static final Coordinates START = Coordinates.wgs84(23.1085, 113.3190);
    private static final Coordinates OFF_ROUTE = Coordinates.wgs84(23.1094424, 113.3118859);
    private static final Coordinates GOAL = Coordinates.wgs84(23.1406, 113.3199);
    private static final Coordinates SHORT_GOAL = Coordinates.wgs84(23.108270, 113.310870);

    private BaiduNavigationFixture() {}

    static void verify(ClassLoader host, Context context) throws Exception {
        JSONArray samples;
        try (Scanner input = new Scanner(System.in, StandardCharsets.UTF_8.name()).useDelimiter("\\A")) {
            samples = new JSONArray(input.next());
        }
        require(samples.length() == 2 || samples.length() == 3, "Expected initial, reroute and optional short drive");
        for (int sample = 0; sample < samples.length(); sample++) {
            boolean reroute = sample == 1;
            Coordinates origin = reroute ? OFF_ROUTE : START;
            Coordinates goal = sample == 2 ? SHORT_GOAL : GOAL;
            JSONObject response = samples.getJSONObject(sample);
            List<RoutePlan> parsed = BaiduDrivingSamples.decode(response.toString(), origin, goal);
            require(!parsed.isEmpty(), "Baidu returned no driving options");
            List<RoutePlan> plans = RouteClientFixture.roundTripDriving(parsed);
            require(parsed.size() == plans.size(), "Missing IPC alternatives");
            Object routes = RouteResponseArt.parseRoutes(host, NativeRouteResponse.build(plans,
                    RouteResponseArt.waypoint(origin), origin, RouteResponseArt.waypoint(goal), goal,
                    Collections.emptyList(), -1, true));
            int eligible = 0;
            for (int i = 0; i < plans.size(); i++) {
                RoutePlan plan = plans.get(i);
                require(plan.provider == Provider.BAIDU && parsed.get(i).distanceMeters == plan.distanceMeters
                        && parsed.get(i).arrivalConfirmed == plan.arrivalConfirmed, "Provider plan changed in IPC");
                Object model = RouteResponseArt.describe(host, context, routes, i, origin, goal);
                Object trip = model.getClass().getField("ac").get(model);
                String issuedId = (String) trip.getClass().getMethod("M").invoke(trip);
                require(NativeRouteResponse.driveTripProvider(issuedId) == Provider.BAIDU,
                        "Host selected a different source for this alternative");
                if (NativeDriveGuidance.from(plan) == null) {
                    require(!model.getClass().getField("Q").getBoolean(model), "An incomplete plan acquired guidance");
                    require(NativeRouteResponse.navigationTripProvider(issuedId) == null,
                            "Preview-only alternative acquired a navigation ID");
                    require(((Enum<?>) trip.getClass().getMethod("w").invoke(trip)).name()
                            .equals("TURN_BY_TURN"), "Candidate lost its step preview");
                    System.out.println("baiduSample=" + sample + " option=" + i + " meters=" + plan.distanceMeters
                            + " steps=" + plan.steps.size() + " navigationEligible=false previewAvailable=true");
                    continue;
                }
                eligible++;
                require(NativeRouteResponse.navigationTripProvider(issuedId) == Provider.BAIDU,
                        "Navigable Baidu alternative lost its source-bound ID");
                verifyModel(host, model, plan);
                System.out.println("baiduSample=" + sample + " option=" + i + " meters=" + plan.distanceMeters
                        + " steps=" + plan.steps.size() + " navigationEligible=true");
                verifyDrive(host, model, plan, goal);
            }
            require(eligible > 0, "No Baidu alternative has usable guidance");
            if (reroute) {
                Object current = NativeRerouteFixture.readReplacement(host, context, origin, GOAL, plans);
                for (RoutePlan plan : plans) {
                    if (NativeDriveGuidance.from(plan) == null) continue;
                    verifyModel(host, current, plan);
                    verifyDrive(host, current, plan, GOAL);
                    System.out.println("baiduRerouteCandidateReadAndAccepted=true meters=" + plan.distanceMeters);
                    break;
                }
            }
        }
    }

    private static void verifyDrive(ClassLoader host, Object model, RoutePlan plan, Coordinates goal)
            throws Exception {
        NativeDrivingReplayFixture.ProviderDriveResult drive =
                NativeDrivingReplayFixture.verifyProviderPlan(host, model, plan, goal);
        require(drive.completeAtEnd && drive.steps.size() == plan.steps.size() + 1,
                "Native guidance skipped a maneuver or did not complete the public drive");
    }

    private static void verifyModel(ClassLoader host, Object model, RoutePlan plan) throws Exception {
        Class<?> type = model.getClass();
        Object nativeTrip = type.getField("ac").get(model);
        require(type.getField("Q").getBoolean(model), "Host considers trip ineligible");
        require(!(Boolean) host.loadClass("vtq").getMethod("v", nativeTrip.getClass(), int.class)
                .invoke(null, nativeTrip, 1), "Host requested another trip upgrade");
        Object[] maneuvers = (Object[]) type.getField("j").get(model);
        require(maneuvers.length == plan.steps.size() + 1, "Unexpected step count");
        for (int i = 0; i < maneuvers.length; i++) {
            Object maneuver = maneuvers[i];
            List<?> cues = (List<?>) maneuver.getClass().getField("E").get(maneuver);
            require(!cues.isEmpty(), "Missing guidance event");
            boolean spoken = false;
            boolean enteringAction = i == 0 || i == plan.steps.size();
            for (Object cue : cues) {
                String words = (String) cue.getClass().getMethod("b").invoke(cue);
                spoken |= words != null && !words.trim().isEmpty();
                if (i > 0 && i < plan.steps.size()) {
                    enteringAction |= plan.steps.get(i).enteringInstruction.equals(words)
                            && ((Enum<?>) cue.getClass().getField("a").get(cue)).name().equals("ACT");
                }
                require(cue.getClass().getMethod("a").invoke(cue) == maneuver, "Cue belongs to another step");
            }
            require(spoken && enteringAction, "Missing or displaced provider instruction");
            Object duration = maneuver.getClass().getField("m").get(maneuver);
            long expectedSeconds = i == 0 ? 0 : plan.steps.get(i - 1).durationSeconds;
            require((Long) duration.getClass().getMethod("getSeconds").invoke(duration) == expectedSeconds,
                    "Step duration shifted in native guidance");
        }
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
