package com.ypemc.mapferry.hook;

import java.util.List;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.RoutePlan;
import com.ypemc.mapferry.core.RoutePlan.Stop;

/** Fixed GCJ-02 examples exercise the same response builder used for previews and navigation. */
public final class TransitStopPositionsFixture {
    private static Coordinates at(double index) {
        return Coordinates.gcj02(23.1 + index * .001, 113.32);
    }

    private static RoutePlan.Step ride(List<Coordinates> shape, int count, Stop... stops) {
        return new RoutePlan.Step(RoutePlan.Mode.TRANSIT, "乘公交", shape, "示例线", "起点", "终点",
                1200, 540, RoutePlan.Vehicle.BUS, -1, "", count, 540, List.of(stops));
    }

    private static void check(boolean value, String test) {
        if (!value) throw new AssertionError(test);
    }

    private static void position(Stop stop, String name, Coordinates at) {
        check(name.equals(stop.name), name + " received " + stop.name);
        check(stop.location != null && stop.location.distanceMetersTo(at) < .02, "position of " + name);
    }

    public static void main(String[] args) {
        List<Coordinates> path = List.of(at(0), at(.1), at(.2), at(8.6), at(9));
        RoutePlan.Step counted = ride(path, 9);
        List<Stop> filled = TransitStopPositions.project(counted);
        check(filled.size() == 8 && counted.viaStops.isEmpty(), "alighting is included in count");
        for (int i = 1; i <= 8; i++) position(filled.get(i - 1), "第" + i + "站（地图位置无法获取）", at(i));
        Stop a = new Stop("甲站", at(1));
        Stop b = new Stop("乙站", at(7));
        RoutePlan.Step gaps = ride(path, 6, new Stop("上游", null), a, new Stop("桥东", null),
                b, new Stop("", null));
        List<Stop> projected = TransitStopPositions.project(gaps);
        check(projected.get(1) == a && projected.get(3) == b, "unchanged anchors");
        position(projected.get(0), "上游（地图位置无法获取）", at(.5));
        position(projected.get(2), "桥东（地图位置无法获取）", at(4));
        position(projected.get(4), "第5站（地图位置无法获取）", at(8));
        check(gaps.viaStops.get(2).location == null && gaps.viaStops.get(2).name.equals("桥东"),
                "raw positions and names unchanged");

        List<Stop> adjacent = TransitStopPositions.project(ride(path, 5, a, new Stop("南门", null),
                new Stop("北门", null), b));
        position(adjacent.get(1), "南门（地图位置无法获取）", at(3));
        position(adjacent.get(2), "北门（地图位置无法获取）", at(5));
        List<Stop> omitted = TransitStopPositions.project(ride(path, 9, a, b));
        check(omitted.size() == 8 && omitted.get(0) == a && omitted.get(6) == b, "omitted rows");
        position(omitted.get(3), "第4站（地图位置无法获取）", at(4));
        position(TransitStopPositions.project(ride(path, 2, new Stop("", at(4)))).get(0), "第1站", at(4));

        // Two legs of equal length. The midpoint is the actual turn, far from the chord.
        Coordinates corner = at(3);
        Coordinates east = Coordinates.gcj02(corner.latitude, corner.longitude + .003 / Math.cos(Math.toRadians(corner.latitude)));
        position(TransitStopPositions.project(ride(List.of(at(0), corner, east), 2)).get(0),
                "第1站（地图位置无法获取）", corner);
        Stop returning = new Stop("南行", at(3));
        List<Stop> loop = TransitStopPositions.project(ride(List.of(at(0), at(3), at(6), at(3), at(0)),
                4, new Stop("北行", null), new Stop("", null), returning));
        position(loop.get(0), "北行（地图位置无法获取）", at(3));
        position(loop.get(1), "第2站（地图位置无法获取）", at(6));
        check(loop.get(2) == returning, "return-side anchor");

        Stop platform = new Stop("路东站台", east);
        List<Stop> offset = TransitStopPositions.project(ride(List.of(at(0), at(3), at(6), at(9)),
                3, platform, new Stop("路口", null)));
        check(offset.get(0) == platform, "platform retained");
        double interval = (east.distanceMetersTo(at(6)) + at(6).distanceMetersTo(at(9))) / 2;
        check(Math.abs(east.distanceMetersTo(offset.get(1).location) - interval) < .02,
                "interval begins at the actual platform");
        List<Stop> missing = TransitStopPositions.project(ride(path, 2,
                new Stop("广场（地图位置无法获取）", Coordinates.gcj02(0, 0))));
        position(missing.get(0), "广场（地图位置无法获取）", at(4.5));
        check(TransitStopPositions.project(ride(path, -1, a, b)).equals(List.of(a, b)), "complete list without count");
        check(TransitStopPositions.project(ride(path, 3, new Stop("起点", at(0)), a, b,
                new Stop("终点", at(9)))).equals(List.of(a, b)), "reported endpoints excluded");
        for (int count : new int[]{-1, 0, 1, Integer.MAX_VALUE}) {
            check(TransitStopPositions.project(ride(path, count)).isEmpty(), "bounded count " + count);
        }
        check(TransitStopPositions.project(ride(path, RoutePlan.MAX_VIA_STOPS + 1)).size() == RoutePlan.MAX_VIA_STOPS,
                "maximum supported gap");
        System.out.println("OK transit station positions");
    }
}
