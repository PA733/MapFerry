package cn.mapsbridge.hook;

import cn.mapsbridge.hook.NativePlaceResponse.Wire;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;
import java.util.List;

/** Projects a provider's road maneuvers and arrival instructions into Maps 26.49. */
final class NativeDriveGuidance {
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
        return stepSeconds > 0 && !passesDestinationEarly(plan)
                ? new NativeDriveGuidance(plan) : null;
    }

    private static boolean passesDestinationEarly(RoutePlan plan) {
        List<Coordinates> finalRoad = plan.steps.get(plan.steps.size() - 1).geometry;
        Coordinates end = finalRoad.get(finalRoad.size() - 1).toWgs84();
        double northPerDegree = Math.PI * 6_371_008.8 / 180;
        double eastPerDegree = northPerDegree * Math.cos(Math.toRadians(end.latitude));

        // Allow the final approach its direct distance to the endpoint plus one radius
        // of extra driving for bends. First entry from outside is 100 m from the end.
        // A route which starts inside the area can already have a substantial detour.
        Coordinates start = plan.steps.get(0).geometry.get(0).toWgs84();
        double tailToSkip = ARRIVAL_APPROACH_METERS + Math.min(ARRIVAL_APPROACH_METERS, start.distanceMetersTo(end));
        double laterX = 0, laterY = 0;
        for (int i = plan.steps.size() - 1; i >= 0; i--) {
            List<Coordinates> road = plan.steps.get(i).geometry;
            for (int j = road.size() - 1; j >= 0; j--) {
                Coordinates point = road.get(j).toWgs84();
                double x = (point.longitude - end.longitude) * eastPerDegree;
                double y = (point.latitude - end.latitude) * northPerDegree;
                double dx = laterX - x, dy = laterY - y;
                double length = Math.hypot(dx, dy);
                if (length > tailToSkip) {
                    // Clip the edge at the boundary of the allowed tail and test its
                    // interior as well as its ends. Provider vertices can be far apart.
                    double limit = 1 - tailToSkip / length;
                    double closest = Math.max(0, Math.min(limit, -(x * dx + y * dy) / (length * length)));
                    if (Math.hypot(x + closest * dx, y + closest * dy) < ARRIVAL_APPROACH_METERS) return true;
                }
                tailToSkip = Math.max(0, tailToSkip - length);
                laterX = x;
                laterY = y;
            }
        }
        return false;
    }

    /** maneuverIndex includes the separate DESTINATION maneuver after the last moving step. */
    void write(Wire maneuver, int maneuverIndex) {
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
        Wire cue = new Wire();
        cue.integer(1, 1); // cjox: ACT
        cue.integer(2, rangeEndMeters << 1); // Nonnegative sint32, metres
        cue.text(6, speech);
        maneuver.message(15, cue);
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
