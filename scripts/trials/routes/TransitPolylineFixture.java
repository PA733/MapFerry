package cn.mapsbridge.hook;

import android.content.Context;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;

import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;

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
    }

    private static void verify(ClassLoader host, Context context, RoutePlan plan, Coordinates origin,
                               Coordinates destination, boolean finalWalk) throws ReflectiveOperationException {
        byte[] bytes = NativeRouteResponse.build(List.of(plan), RouteResponseArt.waypoint(origin), origin,
                RouteResponseArt.waypoint(destination), destination, List.of(), -1);
        Object data = RouteResponseArt.parseRoutes(host, bytes);
        Object trip = RouteResponseArt.describe(host, context, data, 0, origin, destination);

        Class<?> configuration = host.loadClass("axlv");
        Object flags = Proxy.newProxyInstance(host, new Class<?>[]{configuration}, (proxy, method, args) ->
                method.getReturnType().getField("a").get(null));
        Class<?> factory = host.loadClass("ahvv");
        Object builder = factory.getConstructor(host.loadClass("yij"), configuration).newInstance(trip, flags);
        Object geometry = factory.getMethod("a").invoke(builder);
        List<?> lines = (List<?>) field(geometry, "a");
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
