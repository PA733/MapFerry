package cn.mapsbridge.hook;

import android.content.Context;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Iterator;

import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.RoutePlan;

/** Exercise the boarding-header path used when the first transit alternative is opened. */
final class TransitBoardingFixture {
    private TransitBoardingFixture() {}

    // End the shell fixture at the UI factory boundary. No live Maps Activity is present.
    private static final class HeaderCaptured extends RuntimeException {}

    static void verify(ClassLoader host, Context context, Object description, RoutePlan plan)
            throws ReflectiveOperationException {
        Class<?> assembler = host.loadClass("aenh");
        Class<?> icons = host.loadClass("ygh"), style = host.loadClass("ahti"), header = host.loadClass("yuk");
        Object noIcons = Proxy.newProxyInstance(host, new Class<?>[]{icons}, (proxy, method, args) -> null);
        Object plainStyle = Proxy.newProxyInstance(host, new Class<?>[]{style}, (proxy, method, args) -> false);
        Method openHeader = assembler.getMethod("V", host.loadClass("yij"), int.class, host.loadClass("zaj"), Long.class);
        Object trip = description.getClass().getField("ac").get(description);
        Object leg = trip.getClass().getMethod("s", int.class).invoke(trip, 0);
        Object[] groups = (Object[]) leg.getClass().getMethod("i").invoke(leg);
        Iterator<RoutePlan.Step> rides = plan.steps.stream().filter(s -> s.mode == RoutePlan.Mode.TRANSIT).iterator();
        for (int i = 0; i < groups.length; i++) {
            if (!(Boolean) groups[i].getClass().getMethod("u").invoke(groups[i])) continue;
            RoutePlan.Step ride = rides.next();
            HeaderCaptured captured = new HeaderCaptured();
            Object receiver = Proxy.newProxyInstance(host, new Class<?>[]{header}, (proxy, method, args) -> {
                if (!method.getName().equals("a") || args.length != 21) throw new AssertionError("Unexpected UI factory");
                Class<?> feature = host.loadClass("bkal");
                Object station = args[0];
                if (station == null || (Boolean) feature.getMethod("s", feature).invoke(null, station)
                        || feature.getField("b").getLong(station) != 0 || feature.getField("c").getLong(station) != 0) {
                    throw new AssertionError("Boarding station acquired a Google feature ID");
                }
                // The native stop-action getter yul.z tests this line model field for null.
                if (args[5].getClass().getField("h").get(args[5]) != null) {
                    throw new AssertionError("Unmatched line gained Google stop actions");
                }
                if (!ride.departureStop.equals(args[1])) throw new AssertionError("Wrong boarding station label");
                Coordinates expected = ride.geometry.get(0).toWgs84();
                Object point = args[2];
                if (Math.abs(point.getClass().getField("c").getDouble(point) - expected.latitude) > 1e-6
                        || Math.abs(point.getClass().getField("d").getDouble(point) - expected.longitude) > 1e-6) {
                    throw new AssertionError("Wrong boarding station coordinate");
                }
                throw captured;
            });
            Object consumer = assembler.getConstructor(Context.class, icons, style, header, host.loadClass("yto"))
                    .newInstance(context, noIcons, plainStyle, receiver, null);
            try {
                openHeader.invoke(consumer, description, i, null, null);
                throw new AssertionError("Transit boarding header was skipped");
            } catch (InvocationTargetException result) {
                if (result.getCause() != captured) throw result;
            }
        }
        if (rides.hasNext()) throw new AssertionError("Missing ride on the details sheet");
    }
}
