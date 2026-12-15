package com.ypemc.mapferry.hook;

import com.ypemc.mapferry.hook.NativePlaceResponse.Wire;
import com.ypemc.mapferry.core.RoutePlan;

/** Maps each pedestrian instruction to the entrance of its own walking step. */
final class NativeWalkGuidance implements NativeRouteTrip.Guidance {
    // The 26.49 walking guider completed on an early pass within 10 m; 11 m
    // and wider clearances preserved all subsequent walking steps in the same replay.
    // Each of the two E7 endpoints can round by up to 8 mm.
    private static final double ARRIVAL_APPROACH_METRES = 10.02;
    private final RoutePlan plan;

    private NativeWalkGuidance(RoutePlan plan) {
        this.plan = plan;
    }

    static NativeWalkGuidance from(RoutePlan plan) {
        if (plan.mode != RoutePlan.Mode.WALKING || !plan.arrivalConfirmed
                || plan.distanceMeters <= 0 || plan.durationSeconds <= 0) return null;
        long seconds = 0;
        for (RoutePlan.Step step : plan.steps) {
            if (step.instruction.isEmpty() || step.distanceMeters <= 0 || step.durationSeconds < 0
                    || step.enteringInstruction.isEmpty()) return null;
            seconds += step.durationSeconds;
        }
        if (seconds == 0 || NativeRoadArrival.passesDestinationEarly(plan, ARRIVAL_APPROACH_METRES)) return null;
        return new NativeWalkGuidance(plan);
    }

    @Override public void write(Wire maneuver, int index) {
        String instruction = index == plan.steps.size() ? "目的地" : plan.steps.get(index).enteringInstruction;
        NativeRouteTrip.writeActionCue(maneuver, instruction, 0);
    }
}
