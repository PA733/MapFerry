package com.ypemc.mapferry.hook;

import com.ypemc.mapferry.core.RoutePlan;
import com.ypemc.mapferry.core.Coordinates;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Executor;

/** Read the projected stops and line label through the 26.49 Maps model on ART. */
public final class TransitProjectionFixture {
    private TransitProjectionFixture() {}

    public static void verify(Object trip, RoutePlan plan) throws ReflectiveOperationException {
        List<?> paths = (List<?>) field(trip, "i");
        if (paths.size() != 1) throw new AssertionError("Transit path count");
        Object path = paths.get(0);
        ClassLoader host = trip.getClass().getClassLoader();
        verifySummary(host, trip, plan);
        verifyStopIdentityConsumer(host, trip, plan, Coordinates.Crs.WGS84);
        Class<?> legType = host.loadClass("yhz");
        Object leg = legType.getConstructor(path.getClass()).newInstance(path);
        Object[] groups = (Object[]) legType.getMethod("i").invoke(leg);
        Iterator<RoutePlan.Step> rides = plan.steps.stream().filter(step -> step.mode == RoutePlan.Mode.TRANSIT)
                .iterator();
        for (Object group : groups) {
            Class<?> type = group.getClass();
            if (!(Boolean) type.getMethod("u").invoke(group)) continue;
            if (!rides.hasNext()) throw new AssertionError("Unexpected transit step group");
            RoutePlan.Step ride = rides.next();
            if ((Integer) type.getMethod("l").invoke(group) < 1) throw new AssertionError("Missing transit step");
            Object details = type.getMethod("r").invoke(group);
            List<?> blocks = (List<?>) field(details, "m");
            if (blocks.size() != 1) throw new AssertionError("Single ride block");
            List<?> components = (List<?>) field(field(blocks.get(0), "c"), "c");
            Object name = host.loadClass("yib").getMethod("c", Iterable.class).invoke(null, components);
            if (!ride.lineName.equals(name == null ? "" : name)) throw new AssertionError("Transit line name");
            StringBuilder detailsText = new StringBuilder();
            for (Object component : components) {
                Object text = field(component, "d");
                if (text != null) detailsText.append(field(text, "c"));
            }
            if (detailsText.indexOf(ride.departureStop) < 0 || detailsText.indexOf(ride.arrivalStop) < 0) {
                throw new AssertionError("Missing boarding or alighting stop label");
            }
        }
        if (rides.hasNext()) throw new AssertionError("Missing transit step group");
    }

    private static void verifySummary(ClassLoader host, Object trip, RoutePlan plan)
            throws ReflectiveOperationException {
        // xgl constructs the transit card's grouped line labels with aail.ap().
        Class<?> appearance = host.loadClass("ygd");
        List<?> components = (List<?>) field(field(trip, "h"), "r");
        List<?> groups = (List<?>) host.loadClass("aail").getMethod("ap", List.class, appearance)
                .invoke(null, components, appearance.getField("a").get(null));
        Iterator<?> labels = groups.iterator();
        RoutePlan.Mode previous = null;
        for (RoutePlan.Step step : plan.steps) {
            if (step.mode != RoutePlan.Mode.TRANSIT && step.mode == previous) continue;
            previous = step.mode;
            if (step.mode == RoutePlan.Mode.TRANSIT && step.lineName.isEmpty()
                    && NativeTransitIcons.component(step) == null) continue;
            if (!labels.hasNext()) throw new AssertionError("Missing segment on transit alternatives card");
            Object card = labels.next();
            if (step.mode != RoutePlan.Mode.TRANSIT) {
                if (host.loadClass("zty").getMethod("a").invoke(card) == null) throw new AssertionError("Missing transfer icon");
                continue;
            }
            Object label = host.loadClass("zty").getMethod("b").invoke(card);
            List<?> parts = (List<?>) label.getClass().getMethod("a").invoke(label);
            Object name = host.loadClass("yib").getMethod("c", Iterable.class).invoke(null, parts);
            if (!step.lineName.equals(name)) throw new AssertionError("Wrong line on transit alternatives card");
        }
        if (labels.hasNext()) throw new AssertionError("Extra line on transit alternatives card");
    }

    // Exercise the actual observer that parses both endpoint feature IDs upon selecting a transit route.
    static void verifyStopIdentityConsumer(ClassLoader host, Object trip, RoutePlan plan, Coordinates.Crs crs)
            throws ReflectiveOperationException {
        Class<?> config = host.loadClass("cgkl");
        var constructor = config.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object enabled = constructor.newInstance();
        config.getField("v").setBoolean(enabled, true);
        config.getField("w").setBoolean(enabled, true);
        Class<?> flagType = host.loadClass("azce");
        Object flags = flagType.getConstructors()[0].newInstance(null, null, null);
        var cache = flagType.getDeclaredField("f");
        cache.setAccessible(true);
        cache.set(flags, enabled);

        Class<?> stateType = host.loadClass("allc");
        Object state = stateType.getConstructor(host.loadClass("algq"), host.loadClass("anhp"), flagType,
                Executor.class).newInstance(null, null, flags, (Executor) Runnable::run);
        Class<?> routeType = host.loadClass("crhu");
        Object route = routeType.getConstructor(trip.getClass(), boolean.class).newInstance(trip, false);
        Class<?> list = host.loadClass("com.google.common.collect.ImmutableList");
        Object empty = list.getMethod("of").invoke(null);
        Object selected = host.loadClass("anfc").getConstructor(routeType, host.loadClass("bkbe"), boolean.class, list)
                .newInstance(route, null, true, empty);
        Class<?> optional = host.loadClass("bwsl");
        var nullable = optional.getMethod("k", Object.class);
        Object update = host.loadClass("anfd").getConstructor(optional, optional, list)
                .newInstance(nullable.invoke(null, (Object) null), nullable.invoke(null, selected), empty);
        Object signal = host.loadClass("bntq").getConstructor(Object.class).newInstance(update);
        Class<?> observerType = host.loadClass("allb");
        Object observer = observerType.getConstructor(stateType).newInstance(state);
        observerType.getMethod("L", host.loadClass("bntn")).invoke(observer, field(signal, "a"));
        Object output = field(state, "a");
        List<?> groups = (List<?>) field(output.getClass().getMethod("sP").invoke(output), "c");
        var rides = plan.steps.stream().filter(step -> step.mode == RoutePlan.Mode.TRANSIT).iterator();
        Class<?> featureType = host.loadClass("bkal");
        for (Object group : groups) {
            List<?> stations = (List<?>) field(group, "c");
            if (stations.isEmpty()) continue;
            if (!rides.hasNext()) throw new AssertionError("Unexpected ride markers");
            RoutePlan.Step ride = rides.next();
            List<RoutePlan.Stop> projected = TransitStopPositions.project(ride);
            if (stations.size() != projected.size() + 2) throw new AssertionError("Unexpected stop count");
            for (int i = 0; i < stations.size(); i++) {
                Object feature = field(stations.get(i), "a");
                if (!featureType.getField("a").get(null).equals(feature)
                        || (Boolean) featureType.getMethod("s", featureType).invoke(null, feature)) {
                    throw new AssertionError("Unmatched station acquired a Google identity");
                }
                Object point = field(stations.get(i), "b");
                Coordinates expected;
                if (i == 0) expected = ride.geometry.get(0);
                else if (i == stations.size() - 1) expected = ride.geometry.get(ride.geometry.size() - 1);
                else expected = projected.get(i - 1).location;
                expected = expected.to(crs);
                if (Math.abs((Double) field(point, "a") - expected.latitude) > 1e-7
                        || Math.abs((Double) field(point, "b") - expected.longitude) > 1e-7) {
                    throw new AssertionError("Station markers must retain their own positions");
                }
            }
        }
        if (rides.hasNext()) throw new AssertionError("Transit observer omitted a ride");
    }

    private static Object field(Object source, String name) throws ReflectiveOperationException {
        return source.getClass().getField(name).get(source);
    }
}
