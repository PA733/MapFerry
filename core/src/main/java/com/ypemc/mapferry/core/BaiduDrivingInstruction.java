package com.ypemc.mapferry.core;

/** Ordinary navigation route_plan returns a sentence describing travel followed by an action.
 * The Maps maneuver and its spoken action are anchored at entry to the next step. */
final class BaiduDrivingInstruction {
    private BaiduDrivingInstruction() {}

    static String entering(String previousInstruction, String currentInstruction, String roadName) {
        String tail = lastClause(previousInstruction);
        if (turn(tail) != RoutePlan.Turn.UNKNOWN || tail.startsWith("进入") || tail.startsWith("驶入")
                || tail.startsWith("驶出") || tail.startsWith("上") || tail.startsWith("下")
                || tail.startsWith("通过")) return tail;
        String first = currentInstruction.split("[,，;；。]", 2)[0].trim();
        if (!first.isEmpty() && movement(first)) return first;
        if (!roadName.isEmpty() && !"无名路".equals(roadName)) return "沿" + roadName + "行驶";
        return "";
    }

    private static boolean movement(String clause) {
        return clause.startsWith("从起点") || clause.startsWith("沿") || clause.startsWith("继续沿")
                || clause.startsWith("行驶") || clause.startsWith("继续行驶");
    }

    private static String lastClause(String instruction) {
        String[] clauses = instruction.split("[,，;；。]");
        return clauses.length > 0 ? clauses[clauses.length - 1].trim() : "";
    }

    static boolean arrives(String instruction) {
        return lastClause(instruction).matches("(?:即可)?到达(?:目的地|终点)(?:[（(]在道路[左右]侧[）)])?");
    }

    static RoutePlan.Turn turn(String cue) {
        if (cue.startsWith("调头") || cue.startsWith("掉头")) return RoutePlan.Turn.U_TURN;
        if (cue.startsWith("左前方转弯") || cue.startsWith("向左前方")) return RoutePlan.Turn.SLIGHT_LEFT;
        if (cue.startsWith("右前方转弯") || cue.startsWith("向右前方")) return RoutePlan.Turn.SLIGHT_RIGHT;
        if (cue.startsWith("左后方转弯") || cue.startsWith("向左后方")) return RoutePlan.Turn.SHARP_LEFT;
        if (cue.startsWith("右后方转弯") || cue.startsWith("向右后方")) return RoutePlan.Turn.SHARP_RIGHT;
        if (cue.startsWith("左转")) return RoutePlan.Turn.LEFT;
        if (cue.startsWith("右转")) return RoutePlan.Turn.RIGHT;
        if (cue.startsWith("靠左")) return RoutePlan.Turn.KEEP_LEFT;
        if (cue.startsWith("靠右")) return RoutePlan.Turn.KEEP_RIGHT;
        if (cue.startsWith("直行")) return RoutePlan.Turn.STRAIGHT;
        if (cue.startsWith("进入环岛")) return RoutePlan.Turn.ENTER_ROUNDABOUT;
        if (cue.startsWith("驶出环岛") || cue.startsWith("离开环岛")) return RoutePlan.Turn.EXIT_ROUNDABOUT;
        return RoutePlan.Turn.UNKNOWN;
    }
}
