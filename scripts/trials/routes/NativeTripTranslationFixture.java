package com.ypemc.mapferry.hook;

import android.content.Context;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Exercise just the installed 26.49 native trip translator on two fixed alternatives. */
public final class NativeTripTranslationFixture {
    private final ClassLoader host;
    private final Method translate;
    private final Field builderInstance;

    private NativeTripTranslationFixture(ClassLoader host) throws Exception {
        this.host = host;
        Class<?> jni = Class.forName("com.google.android.libraries.geo.shared.client.guidance."
                + "modelstranslator.jni.NativeTripTranslatorJni", true, host);
        translate = jni.getMethod("nativeRouteResultFromTactileTrip", byte[].class, byte[].class,
                byte[].class, byte[].class, boolean.class, String.class, long.class, byte[].class,
                long.class, int.class);
        builderInstance = host.loadClass("cnqz").getDeclaredField("instance");
        builderInstance.setAccessible(true);
    }

    static void verify(ClassLoader host, Context context) throws Exception {
        NativeTripTranslationFixture trial = new NativeTripTranslationFixture(host);
        // Both alternatives share endpoints, distances rounded to metres, and duration.
        for (int direction : new int[]{1, -1}) trial.checkAlternative(context, direction);
        System.out.println("OK native-navigation-translation");
    }

    private void checkAlternative(Context context, int direction) throws Exception {
        double detour = 39.910 + direction * 0.001;
        Coordinates[] points = {Coordinates.wgs84(39.910, 116.401), Coordinates.wgs84(detour, 116.401),
                Coordinates.wgs84(detour, 116.405), Coordinates.wgs84(39.910, 116.405)};
        List<String> cues = direction > 0 ? Arrays.asList("向北出发", "右转向东", "右转向南", "到达终点")
                : Arrays.asList("向南出发", "左转向东", "左转向北", "到达终点");
        List<RoutePlan.Step> steps = new ArrayList<>();
        int distance = 0;
        for (int i = 0; i < points.length - 1; i++) {
            int metres = (int) Math.round(points[i].distanceMetersTo(points[i + 1]));
            RoutePlan.Step step = new RoutePlan.Step(RoutePlan.Mode.DRIVING, cues.get(i),
                    Arrays.asList(points[i].toGcj02(), points[i + 1].toGcj02()), metres);
            steps.add(i == 0 ? step : step.withTurn(direction > 0 ? RoutePlan.Turn.RIGHT : RoutePlan.Turn.LEFT));
            distance += metres;
        }
        RoutePlan plan = new RoutePlan(Provider.AMAP, RoutePlan.Mode.DRIVING, distance, 100, steps);
        byte[] raw = NativeRouteResponse.build(Collections.singletonList(plan),
                RouteResponseArt.waypoint(points[0]), points[0], RouteResponseArt.waypoint(points[3]), points[3],
                Collections.emptyList(), -1);
        byte[] enriched = NativeGuidanceDataFixture.withActionCues(raw, cues, Arrays.asList(0, 15, 15, 0));
        byte[] originalLeg = null;
        for (byte[] response : new byte[][]{raw, enriched}) {
            Object routes = RouteResponseArt.parseRoutes(host, response);
            Object description = RouteResponseArt.describe(host, context, routes, 0, points[0], points[3]);
            Object trip = routes.getClass().getMethod("x", int.class).invoke(routes, 0);
            Object directions = field(routes, "b");
            if ((boolean) trip.getClass().getMethod("aa").invoke(trip)) throw new AssertionError("Unexpected upgrade data");
            if (!((Enum<?>) trip.getClass().getMethod("w").invoke(trip)).name().equals("TURN_BY_TURN")) {
                throw new AssertionError("Unexpected trip level");
            }

            byte[] leg = translateLeg(trip, directions, description, distance, true);
            byte[] alternate = translateLeg(trip, directions, description, distance, false);
            if (originalLeg != null && !Arrays.equals(originalLeg, leg)) {
                throw new AssertionError("Adding cues changed the native geometric leg");
            }
            originalLeg = leg;
            // The C++ leg keeps E5 geometry in field 4. Its Java lite wrapper
            // retains field 4 as an unknown field when it parses and reserializes the route.
            for (byte[] encodedLeg : Arrays.asList(leg, alternate)) {
                String geometry = new String(bytesField(bytesField(encodedLeg, 4), 1), StandardCharsets.US_ASCII);
                if (!geometry.equals(encodeE5(points))) throw new AssertionError("Different native route geometry");
            }
        }
        System.out.println("detour=" + (direction > 0 ? "north" : "south")
                + " nativeShapeVertices=4 selectedAndAlternateShapeMatched=true addingStepCuesChangedLeg=false");
    }

    private byte[] translateLeg(Object trip, Object directions, Object description, int distance, boolean selected) throws Exception {
        // Reproduce bnoc.b's input preparation. The native geometric translator
        // receives legs without their step groups. Java translates guidance events separately.
        Object model = field(trip, "c");
        Object builder = model.getClass().getMethod("toBuilder").invoke(model);
        List<Object> cleared = new ArrayList<>();
        for (Object leg : (List<?>) field(model, "i")) {
            Object copy = leg.getClass().getMethod("toBuilder").invoke(leg);
            Object mutable = builderInstance.get(copy);
            mutable.getClass().getField("e").set(mutable, field(defaultModel("cjqy"), "e"));
            cleared.add(copy.getClass().getMethod("build").invoke(copy));
        }
        Object mutable = builderInstance.get(builder);
        mutable.getClass().getField("i").set(mutable, field(defaultModel("cjty"), "i"));
        mutable.getClass().getMethod("a").invoke(mutable);
        @SuppressWarnings("unchecked")
        List<Object> legs = (List<Object>) field(mutable, "i");
        legs.addAll(cleared);
        Object tripForNative = builder.getClass().getMethod("build").invoke(builder);

        Object shape = ((List<?>) field(directions, "n")).get(0);
        Object waypoints = defaultModel("bnod").getClass().getMethod("toBuilder").invoke(defaultModel("bnod"));
        waypoints.getClass().getMethod("dF", Iterable.class).invoke(waypoints, field(directions, "c"));
        Object waypointList = waypoints.getClass().getMethod("build").invoke(waypoints);
        Object flags = host.loadClass("bmpa").getMethod("t", host.loadClass("cifu")).invoke(null, defaultModel("cifu"));
        Object extra = field(description, "o");
        byte[] result = (byte[]) translate.invoke(null, bytes(tripForNative), bytes(shape),
                bytes(extra == null ? defaultModel("cjsk") : extra), bytes(flags), selected,
                field(description, "aa"), field(description, "Z"), bytes(waypointList), 0L, 1);
        Class<?> base = host.loadClass("cnrh");
        Object parsed = base.getMethod("parseFrom", base, byte[].class).invoke(null, defaultModel("ciga"), result);
        List<?> nativeLegs = (List<?>) field(field(parsed, "b"), "c");
        if (nativeLegs.size() != 1) throw new AssertionError("No single native leg");
        Object leg = nativeLegs.get(0);
        if (!field(leg, "c").equals(distance) || !field(leg, "b").equals(100)) {
            throw new AssertionError("Native leg totals differ");
        }
        return bytes(leg);
    }

    private Object defaultModel(String name) throws Exception {
        return host.loadClass(name).getField("a").get(null);
    }

    private static Object field(Object o, String name) throws Exception {
        return o.getClass().getField(name).get(o);
    }

    private static byte[] bytes(Object proto) throws Exception {
        return (byte[]) proto.getClass().getMethod("toByteArray").invoke(proto);
    }

    private static byte[] bytesField(byte[] proto, int number) {
        ByteBuffer data = ByteBuffer.wrap(proto);
        while (data.hasRemaining()) {
            int key = varint(data);
            switch (key & 7) {
                case 0 -> varint(data);
                case 1 -> data.position(data.position() + 8);
                case 5 -> data.position(data.position() + 4);
                case 2 -> {
                    int n = varint(data);
                    if ((key >>> 3) == number) {
                        byte[] value = new byte[n];
                        data.get(value);
                        return value;
                    }
                    data.position(data.position() + n);
                }
                default -> throw new AssertionError("Unexpected wire type");
            }
        }
        throw new AssertionError("Missing geometry field " + number);
    }

    private static int varint(ByteBuffer data) {
        int n = 0;
        for (int shift = 0; shift < 32; shift += 7) {
            int b = data.get() & 255;
            n |= (b & 127) << shift;
            if (b < 128) return n;
        }
        throw new AssertionError("Oversized fixture value");
    }

    private static String encodeE5(Coordinates[] points) {
        StringBuilder encoded = new StringBuilder();
        int lastLat = 0, lastLon = 0;
        for (Coordinates p : points) {
            int lat = (int) Math.round(p.latitude * 1e5), lon = (int) Math.round(p.longitude * 1e5);
            writeDelta(encoded, lat - lastLat);
            writeDelta(encoded, lon - lastLon);
            lastLat = lat;
            lastLon = lon;
        }
        return encoded.toString();
    }

    private static void writeDelta(StringBuilder encoded, int delta) {
        int v = (delta << 1) ^ (delta >> 31);
        while (v >= 32) {
            encoded.append((char) (63 + 32 + (v & 31)));
            v >>>= 5;
        }
        encoded.append((char) (63 + v));
    }
}
