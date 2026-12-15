package com.ypemc.mapferry.hook;

import android.content.Context;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.List;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Exercise the polyline builder used by DirectionsOverlayManager.createAndRenderLine, on Maps 26.49. */
final class TransitPolylineFixture {
    private TransitPolylineFixture() {}

    static void verify(ClassLoader host, Context context) throws ReflectiveOperationException {
        Coordinates[] vertices = {
                Coordinates.wgs84(39.9090, 116.4000), Coordinates.wgs84(39.9092, 116.4001),
                Coordinates.wgs84(39.9098, 116.4004), Coordinates.wgs84(39.9102, 116.4002),
                Coordinates.wgs84(39.9104, 116.4005)
        };
        RoutePlan plan = new RoutePlan(Provider.AMAP, RoutePlan.Mode.TRANSIT, 150, 180, List.of(
                new RoutePlan.Step(RoutePlan.Mode.WALKING, "步行到起点站", edge(vertices, 0)),
                new RoutePlan.Step(RoutePlan.Mode.TRANSIT, "乘车", edge(vertices, 1),
                        "甲线", "甲站", "乙站", 50, 60, RoutePlan.Vehicle.BUS, 0x23864c, "", -1),
                new RoutePlan.Step(RoutePlan.Mode.TRANSIT, "换乘", edge(vertices, 2),
                        "乙线", "乙站", "丙站", 60, 60, RoutePlan.Vehicle.METRO, 0xad2468, "", -1),
                new RoutePlan.Step(RoutePlan.Mode.WALKING, "步行到终点", edge(vertices, 3))));
        verify(host, context, plan, vertices[0], vertices[4], true);
        RoutePlan stationArrival = new RoutePlan(Provider.AMAP, RoutePlan.Mode.TRANSIT, 130, 150,
                plan.steps.subList(0, 3));
        verify(host, context, stationArrival, vertices[0], vertices[3], false);
        verifyPointTransfers(host, context, vertices);
    }

    private static void verify(ClassLoader host, Context context, RoutePlan plan, Coordinates origin,
                               Coordinates destination, boolean finalWalk) throws ReflectiveOperationException {
        byte[] bytes = NativeRouteResponse.build(List.of(plan), RouteResponseArt.waypoint(origin), origin,
                RouteResponseArt.waypoint(destination), destination, List.of(), -1);
        Object data = RouteResponseArt.parseRoutes(host, bytes);
        Object trip = RouteResponseArt.describe(host, context, data, 0, origin, destination);

        List<?> lines = polylines(host, trip);
        List<?> fullShape = (List<?>) trip.getClass().getMethod("ai").invoke(trip);

        // Adjacent transit rides share one mode polyline; color switches at the exact transfer vertex.
        if (lines.size() < 2 || finalWalk && lines.size() != 3 || fullShape.size() != (finalWalk ? 5 : 4)) {
            throw new AssertionError("Wrong transit polyline count " + lines.size() + " or shape size " + fullShape.size());
        }
        verifyLine(lines.get(0), "WALK", fullShape.subList(0, 2), new int[]{0}, new int[]{0});
        verifyLine(lines.get(1), "TRANSIT", fullShape.subList(1, 4),
                new int[]{0, 1}, new int[]{0xff23864c, 0xffad2468});
        if (finalWalk) verifyLine(lines.get(2), "WALK", fullShape.subList(3, 5), new int[0], new int[0]);
    }

    private static List<?> polylines(ClassLoader host, Object trip) throws ReflectiveOperationException {
        Class<?> configuration = host.loadClass("axlv");
        Object flags = Proxy.newProxyInstance(host, new Class<?>[]{configuration}, (proxy, method, args) ->
                method.getReturnType().getField("a").get(null));
        Class<?> factory = host.loadClass("ahvv");
        Object builder = factory.getConstructor(host.loadClass("yij"), configuration).newInstance(trip, flags);
        Object geometry = factory.getMethod("a").invoke(builder);
        return (List<?>) field(geometry, "a");
    }

    private static void verifyPointTransfers(ClassLoader host, Context context, Coordinates[] vertices)
            throws ReflectiveOperationException {
        // The annotation is off the ride shapes. The two rides also have distinct interchange vertices.
        RoutePlan.Step note = new RoutePlan.Step(RoutePlan.Mode.WALKING, "前往站台",
                List.of(vertices[4].toGcj02()), 1, 3).withDistanceContribution(52);
        RoutePlan.Step first = new RoutePlan.Step(RoutePlan.Mode.TRANSIT, "乘甲线", edge(vertices, 0),
                "甲线", "甲站", "乙站", 50, 60, RoutePlan.Vehicle.BUS, 0x23864c, "", -1);
        RoutePlan.Step second = new RoutePlan.Step(RoutePlan.Mode.TRANSIT, "乘乙线", edge(vertices, 2),
                "乙线", "乙站", "丙站", 60, 60, RoutePlan.Vehicle.BUS, 0xad2468, "", -1);
        RoutePlan plan = new RoutePlan(Provider.AMAP, RoutePlan.Mode.TRANSIT, 266, 129,
                List.of(note, first, note, second, note), false, 1800000000L);
        int[] anchors = {0, 2, 3};
        for (boolean guided : new boolean[]{false, true}) {
            byte[] bytes = NativeRouteResponse.build(List.of(plan), RouteResponseArt.waypoint(vertices[0]), vertices[0],
                    RouteResponseArt.waypoint(vertices[3]), vertices[3], List.of(), -1,
                    guided ? Set.of(RoutePlan.Mode.TRANSIT) : Set.of(), null);
            Object data = RouteResponseArt.parseRoutes(host, bytes);
            Object descriptor = RouteResponseArt.describe(host, context, data, 0, vertices[0], vertices[3]);
            List<?> fullShape = (List<?>) descriptor.getClass().getMethod("ai").invoke(descriptor);
            if (fullShape.size() != 4) throw new AssertionError("Point-only transfer added a map vertex");
            for (Object line : polylines(host, descriptor)) {
                if (((Enum<?>) field(line, "a")).name().equals("WALK")
                        && new HashSet<>((List<?>) field(line, "p")).size() > 1) {
                    throw new AssertionError("A point-only transfer drew a walking edge");
                }
            }
            Object trip = data.getClass().getMethod("x", int.class).invoke(data, 0);
            Object leg = trip.getClass().getMethod("s", int.class).invoke(trip, 0);
            Object[] groups = (Object[]) leg.getClass().getMethod("i").invoke(leg);
            if (groups.length != 5) throw new AssertionError("Missing transfer between rides");
            for (int i = 0; i < anchors.length; i++) {
                Object group = groups[2 * i];
                Object summary = group.getClass().getMethod("q").invoke(group);
                Object step = group.getClass().getMethod("m", int.class, int.class, int.class).invoke(group, 0, 0, 0);
                if (!field(field(summary, "e"), "c").equals(52) || !field(step, "k").equals(1)
                        || !field(field(summary, "f"), "c").equals(3)
                        || !field(step, "q").toString().equals(note.instruction)
                        || !field(step, "j").equals(anchors[i])) {
                    throw new AssertionError("Point-only transfer lost distance, duration, instruction or vertex");
                }
                if (guided) {
                    Object arrival = group.getClass().getMethod("m", int.class, int.class, int.class).invoke(group, 1, 0, 1);
                    if (!field(arrival, "j").equals(anchors[i])) throw new AssertionError("Live Trips walk endpoint");
                }
            }
        }
    }

    private static List<Coordinates> edge(Coordinates[] points, int start) {
        return Arrays.asList(points[start].toGcj02(), points[start + 1].toGcj02());
    }

    private static void verifyLine(Object line, String expectedMode, List<?> vertices, int[] indexes, int[] colors)
            throws ReflectiveOperationException {
        String mode = ((Enum<?>) field(line, "a")).name();
        List<?> actualVertices = (List<?>) field(line, "p");
        List<?> breaks = (List<?>) field(line, "g");
        if (!expectedMode.equals(mode) || !vertices.equals(actualVertices) || breaks.size() != colors.length) {
            throw new AssertionError("Wrong " + expectedMode + " line: " + mode + ", vertices="
                    + actualVertices.size() + ", style breaks=" + breaks.size());
        }
        for (int i = 0; i < breaks.size(); i++) {
            Object style = breaks.get(i);
            if ((Integer) field(style, "a") != indexes[i] || (Integer) field(style, "b") != colors[i]) {
                throw new AssertionError("Wrong " + mode + " vertex break " + style);
            }
        }
    }

    private static Object field(Object source, String name) throws ReflectiveOperationException {
        return source.getClass().getField(name).get(source);
    }
}
