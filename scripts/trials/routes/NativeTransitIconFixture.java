package com.ypemc.mapferry.hook;

import android.app.Application;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;

/** Read the same mode component through the 26.49 trip-card and boarding-detail binders. */
public final class NativeTransitIconFixture {
    private NativeTransitIconFixture() {}

    public static void verify(ClassLoader host, Resources res) throws ReflectiveOperationException {
        Application application = new Application() {
            @Override public Resources getResources() { return res; }
        };
        Object renderer = svgRenderer(host, application);
        Class<?> appearance = host.loadClass("ygd");
        Object auto = appearance.getField("a").get(null);
        Class<?> managerType = host.loadClass("ydz");
        Method register = managerType.getMethod("h", Collection.class);
        Method resolve = managerType.getMethod("g", String.class, appearance, boolean.class);
        Method create = managerType.getMethod("a", String.class, appearance, boolean.class, host.loadClass("ygf"));
        Method localResource = host.loadClass("annb").getDeclaredMethod("bl", String.class);
        localResource.setAccessible(true);
        Method split = host.loadClass("aail").getMethod("ap", List.class, appearance);
        Method cardIcon = host.loadClass("zty").getMethod("a");
        Method rideIcon = host.loadClass("ylv").getMethod("b", host.loadClass("cjtj"), appearance);
        Coordinates start = Coordinates.wgs84(39.9, 116.4), board = Coordinates.wgs84(39.901, 116.4);
        Coordinates end = Coordinates.wgs84(39.91, 116.41);
        RoutePlan.Step walk = new RoutePlan.Step(RoutePlan.Mode.WALKING, "步行",
                List.of(start.toGcj02(), board.toGcj02()), 100, 90);
        List<Coordinates> ridePath = List.of(board.toGcj02(), end.toGcj02());
        Set<BitSet> shapes = new HashSet<>();
        for (RoutePlan.Vehicle kind : RoutePlan.Vehicle.values()) {
            RoutePlan.Step ride = new RoutePlan.Step(RoutePlan.Mode.TRANSIT, "乘车", ridePath,
                    "示例线路", "甲站", "乙站", 1000, 90, kind, -1, "", -1);
            if (kind == RoutePlan.Vehicle.UNKNOWN || kind == RoutePlan.Vehicle.PLANE) {
                if (NativeTransitIcons.component(ride) != null) {
                    throw new AssertionError("Unsupported vehicle was assigned another mode's icon");
                }
                continue;
            }
            RoutePlan plan = new RoutePlan(Provider.AMAP, RoutePlan.Mode.TRANSIT, 1100, 180, List.of(walk, ride));
            byte[] bytes = NativeRouteResponse.build(List.of(plan), RouteResponseArt.waypoint(start), start,
                    RouteResponseArt.waypoint(end), end, List.of(), -1);
            Object routes = RouteResponseArt.parseRoutes(host, bytes);
            Object response = routes.getClass().getField("a").get(routes);
            Object trip = routes.getClass().getMethod("x", int.class).invoke(routes, 0);
            Object summary = trip.getClass().getMethod("x").invoke(trip);
            List<?> cards = (List<?>) split.invoke(null, summary.getClass().getField("r").get(summary), auto);
            if (cards.size() != 2) throw new AssertionError("Missing walking or transit card segment");
            String walkingKey = iconKey(cardIcon.invoke(cards.get(0)));
            String vehicleKey = iconKey(cardIcon.invoke(cards.get(1)));
            Object leg = trip.getClass().getMethod("s", int.class).invoke(trip, 0);
            Object group = leg.getClass().getMethod("h", int.class).invoke(leg, 1);
            Object details = group.getClass().getMethod("r").invoke(group);
            if (!vehicleKey.equals(iconKey(rideIcon.invoke(null, details, auto)))) {
                throw new AssertionError("Card and boarding details use different vehicle icons: " + kind);
            }

            // A new manager has no previously warmed route. Replay the outer response entries
            // delivered by weo to the native DirectionsIconManager, first omitting the dark ones.
            Object manager = iconManager(host, application, renderer);
            if (resolve.invoke(manager, vehicleKey, auto, false) != null)
                throw new AssertionError("Cold manager unexpectedly resolved unregistered vehicle");
            List<?> entries = (List<?>) response.getClass().getField("d").get(response);
            List<Object> light = new ArrayList<>();
            for (Object entry : entries) {
                if (entry.getClass().getField("d").getInt(entry) == 12) light.add(entry);
            }
            register.invoke(manager, light);
            if (resolve.invoke(manager, vehicleKey, auto, false) == null
                    || resolve.invoke(manager, vehicleKey, auto, true) != null)
                throw new AssertionError("Unexpected result with dark registration omitted: " + kind);
            register.invoke(manager, entries);
            if (shapes.isEmpty())
                shapes.add(verifyPixels(manager, create, resolve, localResource, auto, walkingKey));
            if (!shapes.add(verifyPixels(manager, create, resolve, localResource, auto, vehicleKey)))
                throw new AssertionError("Vehicle rendered the same silhouette as another mode: " + kind);
        }
        TransitSeparatorFixture.verify(host, application, renderer);
    }

    private static String iconKey(Object icon) throws ReflectiveOperationException {
        if (icon == null) throw new AssertionError("Missing walk or vehicle icon");
        return (String) icon.getClass().getField("a").get(icon);
    }

    // Construct the packaged SVG picture and bitmap caches used by Maps' drawable renderer.
    private static Object svgRenderer(ClassLoader host, Application application) throws ReflectiveOperationException {
        Class<?> cache = host.loadClass("bjvv"), cacheTracker = host.loadClass("axjj");
        Object pictures = cache.getConstructor(cacheTracker).newInstance((Object) null);
        Class<?> holder = host.loadClass("bfoz"), provider = host.loadClass("cuks");
        Object pictureCache = holder.getConstructor(Object.class).newInstance(pictures);
        Object bitmapCache = holder.getConstructor(provider, char[].class)
                .newInstance(Proxy.newProxyInstance(host, new Class<?>[]{provider}, (p, m, a) -> pictures), null);
        return host.loadClass("blpq").getConstructor(Application.class, holder, holder)
                .newInstance(application, pictureCache, bitmapCache);
    }

    private static Object iconManager(ClassLoader host, Application application, Object renderer)
            throws ReflectiveOperationException {
        Class<?> cacheTracker = host.loadClass("axjj");
        Class<?> enabled = host.loadClass("crko"), dictionary = host.loadClass("annb");
        Object packagedIcons = dictionary.getConstructor(Object.class, Object.class).newInstance(renderer,
                Proxy.newProxyInstance(host, new Class<?>[]{enabled}, (p, m, a) -> true));
        return host.loadClass("ydz").getConstructor(Application.class, Executor.class, host.loadClass("bkes"),
                cacheTracker, dictionary).newInstance(application, (Executor) Runnable::run, null, null, packagedIcons);
    }

    private static BitSet verifyPixels(Object manager, Method create, Method resolve, Method localResource,
                                       Object appearance, String key) throws ReflectiveOperationException {
        int dayResource = 0;
        BitSet dayShape = new BitSet(48 * 48);
        for (boolean night : new boolean[]{false, true}) {
            String url = (String) resolve.invoke(manager, key, appearance, night);
            int resource = url == null ? 0 : (Integer) localResource.invoke(null, url);
            if (resource == 0 || night && resource == dayResource)
                throw new AssertionError("Missing theme-specific packaged resource for " + key);
            if (!night) dayResource = resource;
            Drawable drawable = (Drawable) create.invoke(manager, key, appearance, night, null);
            if (drawable == null) throw new AssertionError("Missing drawable for " + key);
            Bitmap pixels = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
            drawable.setBounds(0, 0, pixels.getWidth(), pixels.getHeight());
            drawable.draw(new Canvas(pixels));
            int visible = 0;
            for (int y = 0; y < pixels.getHeight(); y++) {
                for (int x = 0; x < pixels.getWidth(); x++) {
                    int argb = pixels.getPixel(x, y);
                    int luminance = (3 * Color.red(argb) + 6 * Color.green(argb) + Color.blue(argb)) / 10;
                    if (Color.alpha(argb) >= 128 && (night ? luminance > 110 : luminance < 180)) {
                        visible++;
                        if (!night) dayShape.set(y * 48 + x);
                    }
                }
            }
            if (visible < 25 || visible > 1900)
                throw new AssertionError("Empty/illegible glyph " + key + ", night=" + night + ", pixels=" + visible);
        }
        return dayShape;
    }
}
