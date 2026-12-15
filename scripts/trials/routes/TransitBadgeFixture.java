package com.ypemc.mapferry.hook;

import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Paint;

import java.lang.reflect.Method;
import java.util.List;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Inspect the same component groups and colour readers as the 26.49 route card and ride details. */
public final class TransitBadgeFixture {
    private TransitBadgeFixture() {}

    public static void verify(ClassLoader host, Resources res) throws ReflectiveOperationException {
        NativeTransitIconFixture.verify(host, res);
        Coordinates start = Coordinates.wgs84(39.9, 116.4), end = Coordinates.wgs84(39.93, 116.43);
        List<Coordinates> path = List.of(start.toGcj02(), end.toGcj02());
        RoutePlan.Step walk = new RoutePlan.Step(RoutePlan.Mode.WALKING, "步行至站台", path, 120);
        RoutePlan.Step metro = ride("示例地铁", RoutePlan.Vehicle.METRO, 0xFFD900, path);
        RoutePlan.Step bus = ride("Aa", RoutePlan.Vehicle.BUS, -1, path);
        RoutePlan.Step connection = ride("BB", RoutePlan.Vehicle.BUS, -1, path);
        RoutePlan plan = new RoutePlan(Provider.BAIDU, RoutePlan.Mode.TRANSIT, 10000, 3000,
                List.of(walk, walk, metro, walk, bus, connection));
        NativeRouteColors colors = new NativeRouteColors(List.of(plan));
        if (colors.rgb(metro) != metro.lineColorRgb || colors.rgb(bus) == colors.rgb(connection)) {
            throw new AssertionError("Known colour or fallback collision");
        }
        byte[] bytes = NativeRouteResponse.build(List.of(plan), RouteResponseArt.waypoint(start), start,
                RouteResponseArt.waypoint(end), end, List.of(), -1);
        Object routes = RouteResponseArt.parseRoutes(host, bytes);
        Object trip = routes.getClass().getMethod("x", int.class).invoke(routes, 0);
        Object summary = trip.getClass().getMethod("x").invoke(trip);
        Class<?> appearance = host.loadClass("ygd");
        List<?> cards = (List<?>) host.loadClass("aail").getMethod("ap", List.class, appearance)
                .invoke(null, summary.getClass().getField("r").get(summary), appearance.getField("a").get(null));
        List<RoutePlan.Step> expected = List.of(walk, metro, walk, bus, connection);
        if (cards.size() != expected.size()) throw new AssertionError("Wrong number of summary segments");
        Class<?> badge = host.loadClass("ykd");
        Method background = badge.getMethod("a", host.loadClass("cjrc"), int.class);
        Method foreground = badge.getMethod("b", host.loadClass("cjrc"), int.class);
        for (int i = 0; i < cards.size(); i++) {
            Object card = cards.get(i);
            RoutePlan.Step step = expected.get(i);
            if (host.loadClass("zty").getMethod("a").invoke(card) == null) {
                throw new AssertionError("Missing walk or vehicle icon");
            }
            if (step.mode == RoutePlan.Mode.WALKING) continue;
            Object text = host.loadClass("zty").getMethod("b").invoke(card);
            List<?> parts = (List<?>) text.getClass().getMethod("a").invoke(text);
            if (parts.size() != 1) throw new AssertionError("Expected one line label");
            int rgb = colors.rgb(step);
            if (!Integer.valueOf(0xFF000000 | rgb).equals(background.invoke(null, parts.get(0), 0))) {
                throw new AssertionError("Native line badge lost its background");
            }
            if (!Integer.valueOf(Color.parseColor(NativeRouteColors.foreground(rgb)))
                    .equals(foreground.invoke(null, parts.get(0), 0))) {
                throw new AssertionError("Native line badge lost its foreground");
            }
            Object span = badge.getConstructor(host.loadClass("cjrc"), boolean.class,
                    boolean.class, Resources.class, host.loadClass("ygh"), boolean.class, int.class, int.class)
                    .newInstance(parts.get(0), false, false, res, null, false, 16, Color.GRAY);
            // The Maps span uses this Paint for its rounded line badge on Canvas.
            var fill = badge.getDeclaredField("v");
            fill.setAccessible(true);
            if (((Paint) fill.get(span)).getColor() != (0xFF000000 | rgb)) {
                throw new AssertionError("Host span lost its badge fill");
            }
        }
    }

    private static RoutePlan.Step ride(String name, RoutePlan.Vehicle type, int color, List<Coordinates> path) {
        return new RoutePlan.Step(RoutePlan.Mode.TRANSIT, "乘车", path, name, "甲站", "乙站",
                4000, 600, type, color, "乙站方向", 5);
    }
}
