package com.ypemc.mapferry.hook;

import android.content.Context;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import com.ypemc.mapferry.core.Coordinates;

/** Exercises the transit-specific eligibility method used by Live Trips with a controlled clock. */
final class TransitEligibilityFixture {
    static Object model(ClassLoader host, Context context, Object routes, Coordinates origin,
                        Coordinates destination) throws Exception {
        return model(host, context, routes, origin, destination, 0);
    }

    static Object model(ClassLoader host, Context context, Object routes, Coordinates origin,
                        Coordinates destination, int index) throws Exception {
        Class<?> location = host.loadClass("bkas"), waypoint = host.loadClass("yjm");
        Object from = waypoint.getMethod("Y", String.class, location).invoke(null, "起点",
                location.getConstructor(double.class, double.class).newInstance(origin.latitude, origin.longitude));
        Object to = waypoint.getMethod("Y", String.class, location).invoke(null, "终点",
                location.getConstructor(double.class, double.class).newInstance(destination.latitude, destination.longitude));
        // yjm.Y always means My location, even when given a non-empty display name.
        Object builder = waypoint.getMethod("c").invoke(to);
        Class<?> kind = host.loadClass("cjun");
        host.loadClass("yjl").getMethod("d", kind).invoke(builder, kind.getField("e").get(null));
        Object destinationPlace = host.loadClass("yjl").getMethod("a").invoke(builder);
        Class<?> modelClass = host.loadClass("yij"), options = host.loadClass("cqzi");
        Object projection = modelClass.getMethod("q", host.loadClass("yho"), int.class, List.class, options)
                .invoke(null, routes, index, List.of(from, destinationPlace), options.getField("a").get(null));
        Object model = projection.getClass().getMethod("b", Context.class).invoke(projection, context);
        if (!Boolean.TRUE.equals(waypoint.getMethod("aF").invoke(modelClass.getMethod("u").invoke(model)))) {
            throw new AssertionError("Live Trips test requires a My location origin");
        }
        if (Boolean.TRUE.equals(waypoint.getMethod("aF").invoke(modelClass.getMethod("w").invoke(model)))) {
            throw new AssertionError("Live Trips test requires a selected destination");
        }
        return model;
    }

    static void verify(ClassLoader host, Object model, Object preview, long arrival) throws Exception {
        Class<?> modelClass = host.loadClass("yij");
        // This shell process has no Maps application location coordinator. Supply its
        // no-fix state without starting listeners or touching the device's location.
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field singleton = unsafeClass.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        Class<?> coordinator = host.loadClass("ajsa");
        Object noFix = unsafeClass.getMethod("allocateInstance", Class.class).invoke(singleton.get(null), coordinator);
        Field firstRequest = coordinator.getDeclaredField("ad");
        firstRequest.setAccessible(true);
        firstRequest.set(noFix, true);
        Field state = coordinator.getDeclaredField("B");
        state.setAccessible(true);
        state.set(noFix, host.loadClass("ajro").getConstructor().newInstance());

        long[] now = {arrival - 30};
        Class<?> instant = host.loadClass("j$.time.Instant");
        Method epoch = instant.getMethod("ofEpochSecond", long.class);
        Object clock = Proxy.newProxyInstance(host, new Class<?>[]{host.loadClass("bzxt")},
                (p, m, a) -> epoch.invoke(null, now[0]));
        Object prefs = Proxy.newProxyInstance(host, new Class<?>[]{host.loadClass("bagn")}, (p, m, a) -> {
            if (m.getName().equals("v")) return a[1];
            if (m.getName().equals("ac")) return a[2];
            throw new AssertionError("Unexpected preference access: " + m.getName());
        });
        Class<?> gateType = host.loadClass("xun");
        Object gate = gateType.getConstructors()[0].newInstance(noFix, null, null, clock, prefs,
                RouteResponseArt.defaultFlags(host, "cgio"), RouteResponseArt.defaultFlags(host, "cqmc"), null);
        Method eligible = gateType.getMethod("m", modelClass);
        if (!Boolean.TRUE.equals(eligible.invoke(gate, model))) {
            Object trip = modelClass.getField("ac").get(model);
            Object summary = trip.getClass().getMethod("x").invoke(trip);
            Object times = summary.getClass().getField("g").get(summary);
            Object time = times == null ? null : times.getClass().getField("f").get(times);
            boolean position = (boolean) host.loadClass("zqv").getMethod("e", modelClass, coordinator, host.loadClass("bagn"), int.class)
                    .invoke(null, model, noFix, prefs, 200);
            throw new AssertionError("Live Trips rejected fresh trip. position=" + position
                    + " travel=" + modelClass.getField("g").get(model)
                    + " eta=" + (time == null ? "absent" : time.getClass().getField("c").get(time))
                    + " requestedETA=" + arrival);
        }
        if (!Boolean.FALSE.equals(eligible.invoke(gate, preview))) {
            throw new AssertionError("Live Trips accepted a preview without an itinerary arrival time");
        }
        now[0] = arrival + 7 * 86400;
        if (!Boolean.FALSE.equals(eligible.invoke(gate, model))) throw new AssertionError("Live Trips accepted expired trip");
        System.out.println("Live Trips xun.m: fresh=true noEta=false expired=false");
    }
    /** Reproduce the boarding-row formatter, including the zone selected from its departure template. */
    static void verifyClock(ClassLoader host, Object boardingClock) throws Exception {
        Context baseContext = TransitSeparatorFixture.mapsContext();
        // app_process is not an Android UI process. Provide only the local 24-hour
        // preference needed by android.text.format.DateFormat; never query system settings.
        ClassLoader testApi = new dalvik.system.PathClassLoader("/system/framework/android.test.mock.jar", host);
        Class<?> mockType = testApi.loadClass("android.test.mock.MockContentResolver");
        android.content.ContentResolver resolver = (android.content.ContentResolver)
                mockType.getConstructor(Context.class).newInstance(baseContext);
        android.content.ContentProvider settings = new android.content.ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public android.os.Bundle call(String method, String key, android.os.Bundle extras) {
                if (!"time_12_24".equals(key)) throw new AssertionError("Unexpected clock setting: " + key);
                android.os.Bundle result = new android.os.Bundle();
                result.putString("value", "24");
                return result;
            }
            @Override public android.database.Cursor query(android.net.Uri u,String[] p,String s,String[] a,String o) {
                throw new UnsupportedOperationException();
            }
            @Override public String getType(android.net.Uri u) { throw new UnsupportedOperationException(); }
            @Override public android.net.Uri insert(android.net.Uri u,android.content.ContentValues v) {
                throw new UnsupportedOperationException();
            }
            @Override public int delete(android.net.Uri u,String s,String[] a) { throw new UnsupportedOperationException(); }
            @Override public int update(android.net.Uri u,android.content.ContentValues v,String s,String[] a) {
                throw new UnsupportedOperationException();
            }
        };
        android.content.pm.ProviderInfo info = new android.content.pm.ProviderInfo();
        info.authority = "settings";
        settings.attachInfo(baseContext, info);
        mockType.getMethod("addProvider", String.class, android.content.ContentProvider.class)
                .invoke(resolver, "settings", settings);
        Context context = new android.content.ContextWrapper(baseContext) {
            @Override public android.content.ContentResolver getContentResolver() { return resolver; }
        };
        Class<?> clock = host.loadClass("ccbs"), base = host.loadClass("cnrh");
        Method parse = base.getMethod("parseFrom", base, byte[].class);
        Object empty = clock.getField("a").get(null);
        Method zoneForTemplate = host.loadClass("yzq").getMethod("O", clock);
        Method observedClock = host.loadClass("zhe").getDeclaredMethod("a", long.class, String.class);
        observedClock.setAccessible(true);
        Method format = host.loadClass("axpr").getMethod("c", Context.class, clock);

        // Use a fixed observed instant, on different dates in UTC and in China.
        long event = java.time.Instant.parse("2024-01-01T17:02:00Z").getEpochSecond();
        NativePlaceResponse.Wire missingZone = new NativePlaceResponse.Wire();
        missingZone.integer64(1, event);
        Object withoutZone = parse.invoke(null, empty, missingZone.toByteArray());
        String[] displays = new String[2];
        String[] zones = new String[2];
        Object[] templates = {withoutZone, boardingClock};
        Class<?> zone = host.loadClass("j$.time.ZoneId");
        for (int i = 0; i < templates.length; i++) {
            zones[i] = (String) zone.getMethod("getId").invoke(zoneForTemplate.invoke(null, templates[i]));
            Object atBoarding = observedClock.invoke(null, event, zones[i]);
            displays[i] = (String) format.invoke(null, context, atBoarding);
        }
        if (!zones[1].equals("Asia/Shanghai") || !"17:02".equals(displays[0]) || !"01:02".equals(displays[1]))
            throw new AssertionError("Boarding clock zone mismatch: " + java.util.Arrays.toString(zones)
                    + " " + java.util.Arrays.toString(displays));
        System.err.println("Live Trips boarding time before=" + displays[0] + " corrected=" + displays[1]);
    }

}
