package cn.mapsbridge.hook;

import android.content.Context;
import android.content.res.Resources;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Maps 26.49 normally caps its stop label at the number of geocoded stations in a ride.
 * Baidu may return a real station count without the intermediate stations' coordinates. */
final class NativeTransitStopCount {
    private final Method format, durationText, parse;
    private final Field groupId, vehicle, flags, stops;
    private final Object emptyOverride;

    NativeTransitStopCount(HostSymbols s) throws ReflectiveOperationException {
        Class<?> group = s.type("cjrz"), ride = s.type("cjtj"), override = s.type("chdf");
        Class<?> renderer = s.type("aaoj"), proto = s.type("cnrh");
        format = s.method(renderer, "bz", group, int.class, Context.class, boolean.class, s.type("ajjc"), override);
        durationText = s.method(renderer, "bB", ride, int.class, Resources.class, override);
        groupId = s.field(group, "c");
        vehicle = s.field(group, "f");
        flags = s.field(ride, "b");
        stops = s.field(ride, "f");
        parse = s.method(proto, "parseFrom", proto, byte[].class);
        emptyOverride = s.field(override, "a").get(null);
    }

    static void install(HostHooks hooks, HostSymbols symbols) {
        try {
            NativeTransitStopCount adapter = new NativeTransitStopCount(symbols);
            hooks.add(adapter.format, "mainland-transit-count", chain -> {
                Object group = chain.getArg(0);
                Object update = chain.getArg(5);
                Object[] args = null;
                try {
                    if (adapter.applies(group, update)) {
                        Object localCount = adapter.countOverride(group);
                        if (localCount == null) {
                            return adapter.durationOnly(group, (int) chain.getArg(1), (Context) chain.getArg(2));
                        }
                        // This argument belongs to the formatter. The live trip state is unchanged.
                        args = chain.getArgs().toArray();
                        args[5] = localCount;
                    }
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    return chain.proceed();
                }
                return args == null ? chain.proceed() : chain.proceed(args);
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            Log.w("MapsBridgeRoute", "Stop count formatter unavailable");
        }
    }

    boolean applies(Object group, Object update) throws IllegalAccessException {
        return update == null && ((String) groupId.get(group)).startsWith(NativeRouteTransit.COUNT_ONLY_PREFIX);
    }

    Object countOverride(Object group) throws ReflectiveOperationException {
        Object ride = vehicle.get(group);
        if ((flags.getInt(ride) & 8) == 0 || stops.getInt(ride) <= 0) return null;
        NativePlaceResponse.Wire counts = new NativePlaceResponse.Wire();
        counts.integer(3, stops.getInt(ride));
        return parse.invoke(null, emptyOverride, counts.toByteArray());
    }

    Object durationOnly(Object group, int block, Context context) throws ReflectiveOperationException {
        return durationText.invoke(null, vehicle.get(group), block, context.getResources(), null);
    }
}
