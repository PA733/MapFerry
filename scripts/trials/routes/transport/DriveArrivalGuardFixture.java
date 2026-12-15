package com.ypemc.mapferry.hook;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Keep ordinary final approaches navigable and preserve previews for premature passes. */
public final class DriveArrivalGuardFixture {
    public static void main(String[] args) {
        for (Provider source : Arrays.asList(Provider.AMAP, Provider.BAIDU)) {
            // A sparse edge passes 80 m north of the endpoint, leaves by 300 m and has two turns left.
            check(source, false, point(-300, 80), point(300, 80), point(300, -250), point(0, 0));
            // Same turns, with the initial road outside the native completion area.
            check(source, true, point(-300, 120), point(300, 120), point(300, -250), point(0, 0));
            // The vehicle starts in the area, then drives away and later returns.
            check(source, false, point(30, 0), point(320, 0), point(320, 250), point(0, 0));
            // A turn inside the arrival area on a genuine, continuous final approach.
            check(source, true, point(-290, 60), point(0, 60), point(0, 0));
            // A traffic island briefly takes the car from 98 m to 101 m from its destination.
            check(source, true, point(-290, 0), point(-98, 0), point(-101, 0), point(0, 0));
            // A long turning ramp within one road step re-approaches the destination.
            checkRoad(source, false, point(-450, 25), point(350, 25), point(350, 350),
                    point(0, 350), point(0, 0));
            checkRoad(source, true, point(-450, 125), point(350, 125), point(350, 350),
                    point(0, 350), point(0, 0));
            // Real host regressions below a 200 m road length, including one entirely
            // inside the arrival area. Short direct drives and small bends stay usable.
            checkRoad(source, false, point(40, 0), point(110, 0), point(0, 0));
            checkRoad(source, false, point(25, 0), point(80, 0), point(80, 20),
                    point(0, 20), point(0, 0));
            checkRoad(source, true, point(60, 0), point(0, 0));
            checkRoad(source, true, point(170, 0), point(97, 0), point(100, 0), point(0, 0));
            // Intersections only 80 m from the goal can still require a substantial drive.
            check(source, false, point(-450, 80), point(0, 80), point(80, 0),
                    point(0, -80), point(-80, 0), point(0, 0));
        }
        System.out.println("OK driving arrival proximity controls");
    }

    private static Coordinates point(double east, double north) {
        double metersPerDegree = Math.PI * 6_371_008.8 / 180;
        return Coordinates.gcj02(23 + north / metersPerDegree,
                113 + east / (metersPerDegree * Math.cos(Math.toRadians(23))));
    }

    private static void check(Provider source, boolean expected, Coordinates... vertices) {
        List<RoutePlan.Step> steps = new ArrayList<>();
        int meters = 0;
        for (int i = 1; i < vertices.length; i++) {
            int length = (int) Math.round(vertices[i - 1].distanceMetersTo(vertices[i]));
            meters += length;
            steps.add(new RoutePlan.Step(RoutePlan.Mode.DRIVING, "继续行驶",
                    Arrays.asList(vertices[i - 1], vertices[i]), length, 30)
                    .withTurn(RoutePlan.Turn.STRAIGHT).withEnteringInstruction("继续行驶"));
        }
        RoutePlan plan = new RoutePlan(source, RoutePlan.Mode.DRIVING, meters, 30 * steps.size(), steps, true);
        if ((NativeDriveGuidance.from(plan) != null) != expected) throw new AssertionError(source);
    }

    private static void checkRoad(Provider source, boolean expected, Coordinates... vertices) {
        int length = 0;
        for (int i = 1; i < vertices.length; i++) {
            length += (int) Math.round(vertices[i - 1].distanceMetersTo(vertices[i]));
        }
        RoutePlan.Step ramp = new RoutePlan.Step(RoutePlan.Mode.DRIVING, "沿匝道行驶",
                Arrays.asList(vertices), length, 90);
        RoutePlan plan = new RoutePlan(source, RoutePlan.Mode.DRIVING, length, 90, Arrays.asList(ramp), true);
        if ((NativeDriveGuidance.from(plan) != null) != expected) throw new AssertionError(source);
    }
}
