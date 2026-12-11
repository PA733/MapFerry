package cn.mapsbridge.hook;

import android.icu.text.MeasureFormat;
import android.icu.util.Measure;
import android.icu.util.MeasureUnit;

import java.util.Locale;

import cn.mapsbridge.hook.NativePlaceResponse.Wire;
import dev.mapsbridge.core.RoutePlan;

/** One origin-to-destination leg in the Maps 26.49 GetDirections preview. */
final class NativeRouteTrip {
    private NativeRouteTrip() {}

    interface Guidance {
        void write(Wire maneuver, int index);
    }

    static Guidance roadGuidance(RoutePlan plan) {
        return plan.mode == RoutePlan.Mode.WALKING ? NativeWalkGuidance.from(plan) : NativeDriveGuidance.from(plan);
    }

    static Wire build(RoutePlan plan, int[] starts, int[] ends, int shapeIndex, NativeRouteColors colors,
                      Guidance guidance, boolean transitGuidance) {
        Wire summary = summary(plan.mode);
        if (plan.mode == RoutePlan.Mode.TRANSIT) {
            NativeRouteTransit.writeSummary(summary, plan, colors);
            if (transitGuidance) NativeRouteTransit.writeGuidanceSummary(summary, plan);
        }
        MeasureFormat format = formatter();
        summary.message(3, distance(plan.distanceMeters, format));
        summary.message(4, duration(plan.durationSeconds, format));

        Wire leg = new Wire();
        leg.message(1, summary);
        if (plan.mode == RoutePlan.Mode.TRANSIT) {
            int groups = 0;
            for (int first = 0; first < plan.steps.size();) {
                RoutePlan.Step step = plan.steps.get(first);
                // The native map labels the start of each transfer group A..Z.
                // Retain every maneuver in a walking transfer, and each separate ride.
                if (++groups > 26) throw new IllegalArgumentException("Too many route transfers for Maps");
                int end = first + 1;
                while (step.mode != RoutePlan.Mode.TRANSIT && end < plan.steps.size()
                        && plan.steps.get(end).mode == step.mode) end++;
                Wire groupSummary = summary(step.mode);
                if (!step.instruction.isEmpty()) groupSummary.text(2, step.instruction);
                Wire group = new Wire();
                long groupMeters = 0;
                long groupSeconds = 0;
                boolean completeDuration = true;
                for (int i = first; i < end; i++) {
                    RoutePlan.Step member = plan.steps.get(i);
                    int meters = member.displayDistanceMeters();
                    // A walking transfer can have a reported total even when the provider
                    // describes only one metre of it in a maneuver.
                    groupMeters += member.distanceContributionMeters >= 0 ? member.distanceContributionMeters : meters;
                    if (member.durationContributionSeconds < 0) completeDuration = false;
                    else groupSeconds += member.durationContributionSeconds;
                    group.message(2, maneuver(member, starts[i], i == 0, meters, format, member.mode == RoutePlan.Mode.TRANSIT
                            ? NativeRouteTransit.instruction(member) : member.instruction, false));
                }
                groupSummary.message(3, distance(Math.toIntExact(groupMeters), format));
                if (transitGuidance && step.mode == RoutePlan.Mode.WALKING) {
                    // Live Trips needs the end of the walk as well as the start of each
                    // walking instruction. This includes the final walk after alighting.
                    Wire arrival = new Wire();
                    arrival.integer(7, 30);
                    arrival.integer(16, ends[end - 1]);
                    group.message(2, arrival);
                }
                // zia.a reads the walking distance and duration from the same group.
                if (completeDuration && groupSeconds <= Integer.MAX_VALUE) {
                    groupSummary.message(4, duration((int) groupSeconds, format));
                }
                group.message(1, groupSummary);
                if (step.mode == RoutePlan.Mode.TRANSIT) NativeRouteTransit.write(group, step, colors.rgb(step), transitGuidance);
                leg.message(2, group);
                first = end;
            }
        } else {
            // yib.f treats the final zero-distance maneuver of each level-6 group as
            // the destination. All road maneuvers belong to this single two-waypoint leg.
            Wire group = new Wire();
            group.message(1, summary);
            for (int i = 0; i < plan.steps.size(); i++) {
                RoutePlan.Step step = plan.steps.get(i);
                // AMap reports a turn at the end of the preceding road. Separate
                // carriageways can have distinct vertices on either side of the junction.
                int vertex = plan.mode == RoutePlan.Mode.DRIVING && i > 0 && step.turn != RoutePlan.Turn.UNKNOWN
                        ? ends[i - 1] : starts[i];
                // The native walking banner describes the turn at the junction ahead. Provider
                // preview text can instead end with the turn after this entire next road.
                String instruction = guidance != null && plan.mode == RoutePlan.Mode.WALKING
                        ? step.enteringInstruction : step.instruction;
                Wire roadStep = maneuver(step, vertex, i == 0, step.displayDistanceMeters(), format, instruction, guidance != null);
                if (guidance != null) guidance.write(roadStep, i);
                group.message(2, roadStep);
            }
            Wire arrival = new Wire();
            arrival.integer(7, 30); // ccbp.DESTINATION. Maps supplies the destination name.
            arrival.integer(16, ends[ends.length - 1]);
            if (guidance != null) guidance.write(arrival, plan.steps.size());
            group.message(2, arrival);
            leg.message(2, group);
        }
        Wire trip = new Wire();
        trip.message(1, summary);
        trip.message(2, leg);
        if (plan.mode == RoutePlan.Mode.TRANSIT) {
            // The map callout reads cjty.A.c.e (yij.V/Y). The trip list and
            // details also consume the numeric and formatted duration in this block.
            Wire mapDuration = duration(plan.durationSeconds, format);
            mapDuration.integer(3, plan.durationSeconds);
            Wire transit = new Wire();
            transit.message(1, mapDuration);
            trip.message(28, transit);
        }
        trip.integer(9, shapeIndex);
        // Each maneuver already has a preview instruction and an index in the shared
        // polyline. The host tests level 6 for the details sheet; full navigation
        // requires the distinct TURN_BY_TURN (4) response.
        trip.integer(42, guidance == null ? 6 : 4); // TURN_BY_TURN_STEPS / TURN_BY_TURN
        return trip;
    }

    private static Wire summary(RoutePlan.Mode mode) {
        Wire summary = new Wire();
        summary.integer(1, travelMode(mode));
        return summary;
    }

    static int travelMode(RoutePlan.Mode mode) {
        return switch (mode) {
            case DRIVING -> 0;
            case WALKING -> 2;
            case TRANSIT -> 3;
        };
    }

    private static Wire maneuver(RoutePlan.Step step, int vertex, boolean depart, int meters,
                                 MeasureFormat format, String instruction, boolean guidedRoad) {
        Wire summary = summary(step.mode);
        // yib.d carries this maneuver's forward distance onto the next step shown in Maps.
        summary.message(3, distance(meters, format));
        if ((step.mode == RoutePlan.Mode.DRIVING || guidedRoad) && step.durationSeconds >= 0) {
            summary.message(4, duration(step.durationSeconds, format));
        }
        if (!instruction.isEmpty()) {
            Wire text = new Wire();
            text.text(1, instruction);
            Wire component = new Wire();
            component.integer(1, 2); // cjrb.RAW_TEXT
            component.message(2, text);
            summary.message(15, component); // yjg.d concatenates the step's renderable text.
        }
        Wire maneuver = new Wire();
        maneuver.message(1, summary);
        if (depart) maneuver.integer(7, 1); // DEPART
        else writeTurn(maneuver, step.turn);
        maneuver.integer(16, vertex);
        return maneuver;
    }

    // Maps 26.49 cjrw uses the ccbp maneuver, cjrv turn and cjru side enums independently.
    private static void writeTurn(Wire maneuver, RoutePlan.Turn turn) {
        switch (turn) {
            case UNKNOWN -> maneuver.integer(7, 0);
            case STRAIGHT -> maneuver.integer(7, 12);
            case ENTER_ROUNDABOUT -> maneuver.integer(7, 9);
            case EXIT_ROUNDABOUT -> maneuver.integer(7, 10);
            case LEFT -> directedTurn(maneuver, 3, 2, 1);
            case RIGHT -> directedTurn(maneuver, 3, 2, 2);
            case SLIGHT_LEFT -> directedTurn(maneuver, 3, 1, 1);
            case SLIGHT_RIGHT -> directedTurn(maneuver, 3, 1, 2);
            case SHARP_LEFT -> directedTurn(maneuver, 3, 3, 1);
            case SHARP_RIGHT -> directedTurn(maneuver, 3, 3, 2);
            case KEEP_LEFT -> directedTurn(maneuver, 3, 4, 1);
            case KEEP_RIGHT -> directedTurn(maneuver, 3, 4, 2);
            case U_TURN_LEFT -> directedTurn(maneuver, 4, 5, 1);
            case U_TURN -> directedTurn(maneuver, 4, 5, 0);
        }
    }

    private static void directedTurn(Wire maneuver, int kind, int turn, int side) {
        maneuver.integer(7, kind);
        maneuver.integer(8, turn);
        maneuver.integer(9, side);
    }

    static void writeActionCue(Wire maneuver, String speech, int rangeEndMeters) {
        Wire cue = new Wire();
        cue.integer(1, 1); // cjox: ACT
        cue.integer(2, rangeEndMeters << 1); // Nonnegative sint32, metres
        cue.text(6, speech);
        maneuver.message(15, cue);
    }

    private static Wire distance(int meters, MeasureFormat format) {
        Wire value = new Wire();
        value.integer(1, meters);
        Measure length = meters < 1000 ? new Measure(meters, MeasureUnit.METER)
                : new Measure(Math.round(meters / 100.0) / 10.0, MeasureUnit.KILOMETER);
        value.text(2, format.formatMeasures(length));
        value.integer(3, 0); // cjnr.KILOMETERS
        return value;
    }

    private static MeasureFormat formatter() {
        Locale locale = Locale.getDefault(Locale.Category.FORMAT);
        return MeasureFormat.getInstance(locale, locale.getLanguage().equals("zh")
                ? MeasureFormat.FormatWidth.WIDE : MeasureFormat.FormatWidth.SHORT);
    }

    static Wire duration(int seconds) {
        return duration(seconds, formatter());
    }

    private static Wire duration(int seconds, MeasureFormat format) {
        Wire value = new Wire();
        value.integer(1, seconds);
        long minutes = Math.round(seconds / 60.0);
        if (seconds < 60) {
            value.text(2, format.formatMeasures(new Measure(seconds, MeasureUnit.SECOND)));
        } else if (minutes < 60) {
            value.text(2, format.formatMeasures(new Measure(minutes, MeasureUnit.MINUTE)));
        } else {
            Measure hours = new Measure(minutes / 60, MeasureUnit.HOUR);
            value.text(2, minutes % 60 == 0 ? format.formatMeasures(hours)
                    : format.formatMeasures(hours, new Measure(minutes % 60, MeasureUnit.MINUTE)));
        }
        return value;
    }
}
