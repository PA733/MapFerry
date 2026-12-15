package com.ypemc.mapferry.hook;

import com.ypemc.mapferry.hook.NativePlaceResponse.Wire;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Projects a provider's road maneuvers and arrival instructions into Maps 26.49. */
final class NativeDriveGuidance implements NativeRouteTrip.Guidance {
    // In the 26.49 host, independent real and synthetic drives completed on the first
    // approach to within ~100 m of the driving endpoint, even with several turns left.
    private static final double ARRIVAL_APPROACH_METERS = 100;
    private final RoutePlan plan;

    private NativeDriveGuidance(RoutePlan plan) {
        this.plan = plan;
    }

    static NativeDriveGuidance from(RoutePlan plan) {
        boolean baidu = plan.provider == Provider.BAIDU;
        if ((!baidu && plan.provider != Provider.AMAP) || plan.mode != RoutePlan.Mode.DRIVING
                || !plan.arrivalConfirmed || plan.distanceMeters <= 0 || plan.durationSeconds <= 0) return null;
        long stepSeconds = 0;
        for (int i = 0; i < plan.steps.size(); i++) {
            RoutePlan.Step step = plan.steps.get(i);
            if (step.distanceMeters <= 0 || step.durationSeconds < 0 || step.instruction.isEmpty()) return null;
            if (i > 0 && (baidu ? step.enteringInstruction.isEmpty() : step.turn == RoutePlan.Turn.UNKNOWN)) return null;
            stepSeconds += step.durationSeconds;
        }
        return stepSeconds > 0 && !NativeRoadArrival.passesDestinationEarly(plan, ARRIVAL_APPROACH_METERS)
                ? new NativeDriveGuidance(plan) : null;
    }

    /** maneuverIndex includes the separate DESTINATION maneuver after the last moving step. */
    @Override public void write(Wire maneuver, int maneuverIndex) {
        String speech;
        int rangeEndMeters = 0;
        if (maneuverIndex == 0) {
            speech = "开始行驶";
        } else if (maneuverIndex == plan.steps.size()) {
            speech = "目的地";
        } else {
            // AMap's step text often gives an action at the *end* of the road. Speak only the
            // entering maneuver here. RoutePlan carries it from the preceding provider step.
            RoutePlan.Step step = plan.steps.get(maneuverIndex);
            // Baidu can identify the road to enter, including an unnamed ramp,
            // without identifying a side. Keep that explicit provider instruction.
            speech = plan.provider == Provider.BAIDU ? step.enteringInstruction : actionText(step.turn);
            // Anchor the last road action at its actual junction. Extending its ACT range
            // beyond a short final road overlaps the destination cue in Maps' guider.
            if (maneuverIndex < plan.steps.size() - 1) {
                rangeEndMeters = Math.min(15, plan.steps.get(maneuverIndex - 1).distanceMeters / 2);
            }
        }
        NativeRouteTrip.writeActionCue(maneuver, speech, rangeEndMeters);
    }

    private static String actionText(RoutePlan.Turn turn) {
        return switch (turn) {
            case STRAIGHT -> "请直行";
            case LEFT -> "请左转";
            case RIGHT -> "请右转";
            case SLIGHT_LEFT -> "请向左前方行驶";
            case SLIGHT_RIGHT -> "请向右前方行驶";
            case SHARP_LEFT -> "请向左后方行驶";
            case SHARP_RIGHT -> "请向右后方行驶";
            case U_TURN_LEFT -> "请向左掉头";
            case U_TURN -> "请掉头";
            case KEEP_LEFT -> "请靠左行驶";
            case KEEP_RIGHT -> "请靠右行驶";
            case ENTER_ROUNDABOUT -> "请进入环岛";
            case EXIT_ROUNDABOUT -> "请驶离环岛";
            case UNKNOWN -> throw new IllegalArgumentException("Missing driving maneuver");
        };
    }
}
