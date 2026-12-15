package com.ypemc.mapferry.hook;

import android.content.Context;
import android.graphics.Paint;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Exercise the 26.49 step-group and marker APIs that threw for the 27/51-step live walks. */
public final class LongWalkFixture {
    private LongWalkFixture() {}

    public static void verify(ClassLoader host, Context context) throws ReflectiveOperationException {
        List<RoutePlan.Step> steps = new ArrayList<>();
        int count = 51;
        int[] starts = new int[count], ends = new int[count];
        for (int i = 0; i < count; i++) {
            starts[i] = i;
            ends[i] = i + 1;
            steps.add(new RoutePlan.Step(RoutePlan.Mode.WALKING, "步行 " + (i + 1),
                    List.of(point(i), point(i + 1))));
        }
        RoutePlan plan = new RoutePlan(Provider.BAIDU, RoutePlan.Mode.WALKING, 1500, 1100, steps);
        byte[] bytes = NativeRouteTrip.build(plan, starts, ends, 0, new NativeRouteColors(List.of(plan)), null, false, Coordinates.Crs.WGS84).toByteArray();
        Class<?> message = host.loadClass("cnrh"), type = host.loadClass("cjty");
        Object proto = message.getMethod("parseFrom", message, byte[].class)
                .invoke(null, type.getField("a").get(null), bytes);
        Object trip = host.loadClass("crhu").getConstructor(type, boolean.class).newInstance(proto, false);
        Object leg = trip.getClass().getMethod("s", int.class).invoke(trip, 0);
        Object[] groups = (Object[]) leg.getClass().getMethod("i").invoke(leg);
        if (groups.length != 1) throw new AssertionError("Expected one walking group");
        Object group = groups[0];
        if (!Integer.valueOf(count + 1).equals(group.getClass().getMethod("l").invoke(group))) {
            throw new AssertionError("Lost walking steps");
        }
        // yeq.a reads the first maneuver of each group and adds the final vertex. It
        // requests numbered icons for every marker after the first, including the end.
        Method firstStep = group.getClass().getMethod("m", int.class, int.class, int.class);
        Object first = firstStep.invoke(group, 0, 0, 0);
        if (first.getClass().getField("j").getInt(first) != 0) throw new AssertionError("Bad first vertex");
        Object icons = host.loadClass("ahuy").getConstructor(Context.class).newInstance(context);
        // app_process has no Maps theme/font services. Exercise the real bitmap and index
        // code with the label paint already initialized, just as after a first render.
        Field labelPaint = icons.getClass().getDeclaredField("c");
        labelPaint.setAccessible(true);
        labelPaint.set(icons, new Paint());
        Method icon = icons.getClass().getMethod("b", int.class);
        for (int i = 1; i <= groups.length; i++) icon.invoke(icons, i);
        try {
            icon.invoke(icons, 27);
            throw new AssertionError("Expected Maps' numbered marker upper bound");
        } catch (InvocationTargetException expected) {
            if (!(expected.getCause() instanceof IndexOutOfBoundsException)
                    || !"Measle index cannot be greater than 25".equals(expected.getCause().getMessage())) {
                throw expected;
            }
        }
    }

    private static Coordinates point(int index) {
        return Coordinates.wgs84(39.91, 116.4 + index * 0.0001).toGcj02();
    }
}
