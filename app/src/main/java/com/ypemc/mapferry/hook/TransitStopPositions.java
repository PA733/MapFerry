package com.ypemc.mapferry.hook;

import java.util.Arrays;
import java.util.List;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.RoutePlan;
import com.ypemc.mapferry.core.RoutePlan.Stop;

/** Resolve gaps on one ride's GCJ-02 shape only when building its Maps response. */
final class TransitStopPositions {
    private static final String MISSING = "（地图位置无法获取）";
    private final List<Coordinates> path;
    private final double[] metres;

    private TransitStopPositions(List<Coordinates> path) {
        this.path = path;
        metres = new double[path.size()];
        for (int i = 1; i < metres.length; i++) {
            metres[i] = metres[i - 1] + path.get(i - 1).distanceMetersTo(path.get(i));
        }
    }

    static List<Stop> project(RoutePlan.Step ride) {
        List<Stop> rows = ride.viaStops;
        int expected = ride.stopCount > 0 && ride.stopCount <= RoutePlan.MAX_VIA_STOPS + 1
                ? ride.stopCount - 1 : rows.size();
        // Some lists include the endpoints. Only strip an excess row known to be an endpoint.
        if (rows.size() > expected && !ride.departureStop.isEmpty()
                && rows.get(0).name.equals(ride.departureStop)) rows = rows.subList(1, rows.size());
        if (rows.size() > expected && !ride.arrivalStop.isEmpty()
                && rows.get(rows.size() - 1).name.equals(ride.arrivalStop)) rows = rows.subList(0, rows.size() - 1);
        int size = Math.max(rows.size(), expected);
        if (size == rows.size() && rows.stream().allMatch(s -> s.location != null && !s.name.isEmpty())) return rows;
        return new TransitStopPositions(ride.geometry).fill(rows, size);
    }

    private List<Stop> fill(List<Stop> rows, int size) {
        Stop[] result = new Stop[size];
        double length = metres[metres.length - 1];
        int previous = 0, previousRow = -1;
        double start = 0;
        Coordinates from = path.get(0);
        // The endpoints bracket the first and last gaps. Only real positions become anchors.
        for (int row = 0; row <= rows.size(); row++) {
            boolean last = row == rows.size();
            Coordinates to = last ? path.get(path.size() - 1) : rows.get(row).location;
            if (to == null) continue;
            double end = last ? length : along(to, start, length * (row + 1) / (rows.size() + 1));
            int next = row + 1;
            if (last) next = size + 1;
            else if (rows.size() < size) {
                // An omitted row has no index. Choose the nearest ordinal while preserving
                // provider order and leaving room for every other reported station.
                int desired = (int) Math.round(end / length * (size + 1));
                next = Math.max(previous + row - previousRow, Math.min(desired, size - rows.size() + row + 1));
            }
            // Preserve named rows without positions between the same two known stations.
            for (int i = previousRow + 1; i < row; i++) {
                double rank = (double) (i - previousRow) / (row - previousRow);
                int slot = previous + (int) Math.round(rank * (next - previous));
                result[slot - 1] = rows.get(i);
            }
            for (int i = previous + 1; i < next; i++) {
                double fraction = (double) (i - previous) / (next - previous);
                String name = name(result[i - 1], i);
                Coordinates point = between(from, to, start, end, fraction);
                result[i - 1] = new Stop(name.endsWith(MISSING) ? name : name + MISSING, point);
            }
            if (!last) {
                Stop anchor = rows.get(row);
                result[next - 1] = anchor.name.isEmpty() ? new Stop(name(anchor, next), to) : anchor;
            }
            previous = next;
            previousRow = row;
            start = end;
            from = to;
        }
        return Arrays.asList(result);
    }

    private static String name(Stop stop, int index) {
        return stop == null || stop.name.isEmpty() ? "第" + index + "站" : stop.name;
    }

    // Project onto successive segments, not just vertices. Provider vertices are unevenly spaced.
    private double along(Coordinates station, double minimum, double expected) {
        double scale = Math.cos(Math.toRadians(station.latitude));
        double best = Double.POSITIVE_INFINITY, distance = minimum;
        for (int i = 1; i < path.size(); i++) {
            if (metres[i] <= minimum || metres[i] == metres[i - 1]) continue;
            Coordinates a = path.get(i - 1), b = path.get(i);
            double x = (b.longitude - a.longitude) * scale, y = b.latitude - a.latitude;
            double dx = (station.longitude - a.longitude) * scale, dy = station.latitude - a.latitude;
            double length = metres[i] - metres[i - 1];
            double lower = Math.max(0, (minimum - metres[i - 1]) / length);
            double t = Math.max(lower, Math.min(1, (dx * x + dy * y) / (x * x + y * y)));
            double error = (dx - t * x) * (dx - t * x) + (dy - t * y) * (dy - t * y);
            double offset = metres[i - 1] + t * length;
            // At repeated vertices on a loop prefer the occurrence nearest this row's rank.
            if (error < best || error == best && Math.abs(offset - expected) < Math.abs(distance - expected)) {
                best = error;
                distance = offset;
            }
        }
        return distance;
    }

    private Coordinates between(Coordinates from, Coordinates to, double start, double end, double fraction) {
        // Use actual station positions at both ends, including platforms offset from the road.
        int first = Arrays.binarySearch(metres, start), last = Arrays.binarySearch(metres, end);
        first = first < 0 ? -first - 1 : first + 1;
        last = last < 0 ? -last - 2 : last - 1;
        if (first > last) return interpolate(from, to, fraction);
        double enter = from.distanceMetersTo(path.get(first)), leave = path.get(last).distanceMetersTo(to);
        double middle = metres[last] - metres[first];
        double target = (enter + middle + leave) * fraction;
        if (target < enter) return interpolate(from, path.get(first), target / enter);
        if (target > enter + middle) return interpolate(path.get(last), to, (target - enter - middle) / leave);
        double distance = metres[first] + (target - enter);
        int i = Arrays.binarySearch(metres, first, last + 1, distance);
        if (i >= 0) return path.get(i);
        i = -i - 1;
        if (i > last) return path.get(last);
        return interpolate(path.get(i - 1), path.get(i), (distance - metres[i - 1]) / (metres[i] - metres[i - 1]));
    }

    private static Coordinates interpolate(Coordinates a, Coordinates b, double t) {
        return Coordinates.gcj02(a.latitude + t * (b.latitude - a.latitude),
                a.longitude + t * (b.longitude - a.longitude));
    }
}
