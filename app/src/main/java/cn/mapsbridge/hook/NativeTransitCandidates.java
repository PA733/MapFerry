package cn.mapsbridge.hook;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;

/** Live Trips parses all alternatives atomically. A preview-only sibling must stay out of its session. */
final class NativeTransitCandidates {
    private final Predicate<String> issued;
    private final Method selected, alternatives, makeGroup, tripId;
    private final Field response, trip, current, startGroup, options, storage, flag;
    private final Constructor<?> startRequest;

    private NativeTransitCandidates(HostSymbols s, Predicate<String> issued) throws ReflectiveOperationException {
        this.issued = issued;
        Class<?> group = s.type("yiq"), model = s.type("yij"), request = s.type("xuu");
        selected = s.method(group, "f");
        alternatives = s.method(group, "b");
        makeGroup = s.method(group, "h", int.class, List.class);
        response = s.field(model, "c");
        trip = s.field(model, "ac");
        tripId = s.method(s.type("crhu"), "M");
        current = s.field(s.type("yat"), "m");
        startGroup = s.field(request, "a");
        storage = s.field(request, "b");
        flag = s.field(request, "c");
        options = s.field(request, "d");
        startRequest = request.getConstructor(group, s.type("cnqz"), s.type("yhs"), boolean.class);
    }

    static NativeTransitCandidates install(HostHooks hooks, HostSymbols s, Predicate<String> issued)
            throws ReflectiveOperationException {
        NativeTransitCandidates adapter = new NativeTransitCandidates(s, issued);
        Class<?> controller = s.type("yat");
        hooks.add(s.method(controller, "i", s.type("xuu")), "transit-start-candidates", chain -> {
            Object request = chain.getArg(0), replacement = request;
            try {
                Object group = adapter.startGroup.get(request);
                Object filtered = adapter.filter(group);
                if (filtered != group) replacement = adapter.startRequest.newInstance(filtered,
                        adapter.options.get(request), adapter.storage.get(request), adapter.flag.getBoolean(request));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { }
            return replacement == request ? chain.proceed() : chain.proceed(new Object[]{replacement});
        });
        hooks.add(s.declaredMethod(controller, "w", s.type("ajua"), s.type("yiq"), s.type("yhs"), int.class),
                "transit-update-candidates", chain -> {
                    Object group = chain.getArg(1), replacement = group;
                    try { replacement = adapter.filter(group); }
                    catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { }
                    return replacement == group ? chain.proceed() : chain.proceed(new Object[]{
                            chain.getArg(0), replacement, chain.getArg(2), chain.getArg(3)});
                });
        hooks.add(s.method(controller, "k", int.class), "transit-select-candidate", chain -> {
            int index = (Integer) chain.getArg(0), mapped = index;
            try { mapped = adapter.sessionIndex(adapter.current.get(chain.getThisObject()), index); }
            catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { }
            // The selected preview stays in Directions. A running Live Trips session cannot adopt it.
            if (mapped == -1 && index >= 0) return null;
            return mapped == index ? chain.proceed() : chain.proceed(new Object[]{mapped});
        });
        return adapter;
    }

    NativeTransitCandidates(ClassLoader host, Predicate<String> issued) throws ReflectiveOperationException {
        this(new HostSymbols(host), issued);
    }

    private record Mapping(WeakReference<List<?>> filtered, int[] indices, String id) {}
    private final List<Mapping> mappings = new ArrayList<>();

    synchronized Object filter(Object group) throws ReflectiveOperationException {
        if (group == null) return null;
        Object active = selected.invoke(group);
        if (active == null) return group;
        String id = (String) tripId.invoke(trip.get(active));
        if (NativeRouteResponse.navigationTripMode(id) != RoutePlan.Mode.TRANSIT || !issued.test(id)) return group;
        Provider source = NativeRouteResponse.navigationTripProvider(id);
        Object packet = response.get(active);
        if (packet == null) return group;
        List<?> candidates = (List<?>) alternatives.invoke(group);
        if (candidates.size() < 2) return group;

        List<Object> navigable = new ArrayList<>();
        int[] indices = new int[candidates.size()];
        int selectedIndex = -1;
        for (int i = 0; i < candidates.size(); i++) {
            Object candidate = candidates.get(i);
            if (response.get(candidate) != packet) return group;
            String sibling = (String) tripId.invoke(trip.get(candidate));
            if (NativeRouteResponse.navigationTripMode(sibling) == RoutePlan.Mode.TRANSIT
                    && NativeRouteResponse.navigationTripProvider(sibling) == source && issued.test(sibling)) {
                indices[i] = navigable.size();
                if (candidate == active) selectedIndex = indices[i];
                navigable.add(candidate);
            } else {
                indices[i] = -1;
            }
        }
        if (navigable.size() == candidates.size() || selectedIndex < 0) return group;
        Object result = makeGroup.invoke(null, selectedIndex, navigable);
        mappings.removeIf(m -> m.filtered.get() == null);
        if (mappings.size() >= 8) mappings.remove(0);
        mappings.add(new Mapping(new WeakReference<>((List<?>) alternatives.invoke(result)), indices, id));
        return result;
    }

    synchronized int sessionIndex(Object current, int index) throws ReflectiveOperationException {
        if (current == null) return index;
        Object members = alternatives.invoke(current);
        for (Mapping mapping : mappings) {
            if (mapping.filtered.get() == members && index >= 0 && index < mapping.indices.length
                    && issued.test(mapping.id)) return mapping.indices[index];
        }
        return index;
    }
}
