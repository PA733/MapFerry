package com.ypemc.mapferry.hook;

import android.content.Context;
import android.content.res.Resources;

import java.lang.reflect.Method;
import java.util.List;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** The details sheet's native readers on a walk–metro–transfer–bus–walk trip. */
final class TransferSegmentsFixture {
    private TransferSegmentsFixture() {}

    static void verify(ClassLoader host, Context context) throws ReflectiveOperationException {
        Resources resources = context.getResources();
        List<RoutePlan.Step> steps = List.of(
                walk(0, 180), walk(1, 0),
                ride(2, "示例地铁", RoutePlan.Vehicle.METRO, "北站", 2, 360,
                        List.of(new RoutePlan.Stop("中间站", at(2.5)))),
                walk(3, 120),
                ride(4, "示例公车", RoutePlan.Vehicle.BUS, "南站", 9, 600, List.of()),
                walk(5, -1));
        RoutePlan plan = new RoutePlan(Provider.AMAP, RoutePlan.Mode.TRANSIT, 2400, 1260, steps);
        byte[] bytes = NativeRouteTrip.build(plan, new int[]{0, 1, 2, 3, 4, 5}, new int[]{1, 2, 3, 4, 5, 6},
                0, new NativeRouteColors(List.of(plan)), null, false, Coordinates.Crs.WGS84).toByteArray();
        Class<?> type = host.loadClass("cjty"), message = host.loadClass("cnrh");
        Object proto = message.getMethod("parseFrom", message, byte[].class)
                .invoke(null, type.getField("a").get(null), bytes);
        Object trip = host.loadClass("crhu").getConstructor(type, boolean.class).newInstance(proto, false);
        Object leg = trip.getClass().getMethod("s", int.class).invoke(trip, 0);
        Object[] groups = (Object[]) leg.getClass().getMethod("i").invoke(leg);
        equal(5, groups.length);
        int[] modes = {2, 3, 2, 3, 2}, seconds = {180, 360, 120, 600, -1}, source = {0, 2, 3, 4, 5};
        Method durationGetter = host.loadClass("yzq").getMethod("Q", host.loadClass("cjsb"));
        for (int i = 0; i < groups.length; i++) {
            Object group = groups[i];
            Object summary = group.getClass().getMethod("q").invoke(group);
            equal(modes[i], field(summary, "c"));
            Object duration = durationGetter.invoke(null, summary);
            equal(seconds[i], duration == null ? -1 : field(duration, "c"));
            equal(i == 0 ? 2 : 1, group.getClass().getMethod("l").invoke(group));
            if (modes[i] != 3) continue;
            RoutePlan.Step step = steps.get(source[i]);
            Object ride = group.getClass().getMethod("r").invoke(group);
            equal(step.departureStop, field(field(ride, "d"), "c"));
            equal(step.arrivalStop, field(field(ride, "e"), "c"));
            equal(step.stopCount, field(ride, "f"));
            List<?> via = (List<?>) field(ride, "k");
            equal(step.stopCount - 1, via.size());
            if (step.stopCount == 2) {
                equal("中间站", field(via.get(0), "c"));
            } else {
                for (int slot = 1; slot < 9; slot++) {
                    equal("第" + slot + "站（地图位置无法获取）", field(via.get(slot - 1), "c"));
                }
            }
            Object block = ((List<?>) field(ride, "m")).get(0);
            equal(step.durationSeconds, field(field(block, "f"), "c"));
            List<?> components = (List<?>) field(field(block, "c"), "c");
            equal(step.headsign, host.loadClass("yka").getMethod("p", Iterable.class).invoke(null, components));
            Object raw = field(group, "b");
            Method stationCount = host.loadClass("aaoj").getMethod("bA", raw.getClass(), int.class,
                    Resources.class, host.loadClass("chdf"));
            CharSequence nativeCount = (CharSequence) stationCount.invoke(null, raw, 0, resources, null);
            if (!nativeCount.toString().contains(Integer.toString(step.stopCount))) {
                throw new AssertionError("Native boarding count: " + nativeCount);
            }
            Object render = host.loadClass("ajjc").getConstructor(Resources.class).newInstance(resources);
            Method display = host.loadClass("aaoj").getMethod("bz", raw.getClass(), int.class, Context.class,
                    boolean.class, render.getClass(), host.loadClass("chdf"));
            // No hook and no fabricated live updates. Maps reads the response directly.
            String label = display.invoke(null, raw, 0, context, false, render, null).toString();
            if (!label.contains(nativeCount) || !label.contains(Integer.toString(step.durationSeconds / 60))) {
                throw new AssertionError("Missing actual count or duration in boarding details: " + label);
            }
            if (step.stopCount == 9) {
                // An explicit end index alone still clamps to one without the intermediate points.
                NativePlaceResponse.Wire rideWithoutVia = new NativePlaceResponse.Wire();
                rideWithoutVia.integer(3, 9);
                NativePlaceResponse.Wire range = new NativePlaceResponse.Wire();
                range.integer(3, 0);
                range.integer(4, 9);
                rideWithoutVia.message(13, range);
                NativePlaceResponse.Wire groupWithoutVia = new NativePlaceResponse.Wire();
                groupWithoutVia.message(6, rideWithoutVia);
                Object extended = message.getMethod("parseFrom", message, byte[].class)
                        .invoke(null, raw.getClass().getField("a").get(null), groupWithoutVia.toByteArray());
                if (!stationCount.invoke(null, extended, 0, resources, null).toString().contains("1")) {
                    throw new AssertionError("Expected Maps' coordinate clamp");
                }
            }
        }
        for (int secondsKnown : new int[]{300, -1}) {
            RoutePlan.Step unknownCount = ride(6, "示例线路", RoutePlan.Vehicle.BUS, "", -1, secondsKnown, List.of());
            NativePlaceResponse.Wire encoded = new NativePlaceResponse.Wire();
            NativeRouteTransit.write(encoded, unknownCount, 0x103450, false, Coordinates.Crs.WGS84);
            Class<?> groupType = host.loadClass("cjrz");
            Object group = message.getMethod("parseFrom", message, byte[].class)
                    .invoke(null, groupType.getField("a").get(null), encoded.toByteArray());
            Object ride = field(group, "f");
            equal(0, ((List<?>) field(ride, "k")).size());
            equal(0, (int) field(ride, "b") & 8); // Do not invent a reported count.
            Object block = ((List<?>) field(ride, "m")).get(0);
            List<?> components = (List<?>) field(field(block, "c"), "c");
            equal("中间站未知，仅计下车站", host.loadClass("yka").getMethod("p", Iterable.class).invoke(null, components));
            Object onlyDuration = host.loadClass("aaoj").getMethod("bB", ride.getClass(), int.class,
                    Resources.class, host.loadClass("chdf")).invoke(null, ride, 0, resources, null);
            if (secondsKnown >= 0 ? onlyDuration == null || !onlyDuration.toString().contains("5")
                    : onlyDuration != null) throw new AssertionError("Unknown count lost its duration");
        }
    }

    private static Object field(Object source, String name) throws ReflectiveOperationException {
        return source.getClass().getField(name).get(source);
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + " got " + actual);
    }

    private static Coordinates at(double n) { return Coordinates.gcj02(39.91, 116.39 + n * .001); }

    private static RoutePlan.Step walk(int index, int contribution) {
        return new RoutePlan.Step(RoutePlan.Mode.WALKING, "经过路口", List.of(at(index), at(index + 1)),
                "", "", "", 80, -1, RoutePlan.Vehicle.UNKNOWN, -1, "", -1, contribution, List.of());
    }

    private static RoutePlan.Step ride(int i, String line, RoutePlan.Vehicle vehicle, String direction,
                                       int stops, int duration, List<RoutePlan.Stop> via) {
        return new RoutePlan.Step(RoutePlan.Mode.TRANSIT, line, List.of(at(i), at(i + 1)), line, "上车站", "下车站",
                600, duration, vehicle, -1, direction, stops, duration, via);
    }
}
