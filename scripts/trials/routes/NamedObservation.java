package com.ypemc.mapferry.hook;

import android.content.Context;
import android.content.res.Resources;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import io.github.libxposed.api.XposedModule;

/** Title classifications for navigation from three explicitly selected public place cards on Maps 26.49. */
final class NamedObservation {
    private static final String TAG = "MapsBridgeArrival";
    private static final int POINT_ON_MAP = 0x7f14091c;
    private record Site(String name, Provider provider, Coordinates from, Coordinates poi, Coordinates roadEnd) {}
    private static final Site[] SITES = {
            new Site("天河体育中心口袋公园", Provider.BAIDU, Coordinates.wgs84(23.1366851, 113.3162636),
                    Coordinates.wgs84(23.1435371, 113.3223606), Coordinates.wgs84(23.1439709, 113.3222708)),
            new Site("天河体育场副场", Provider.AMAP, NavigationTrialArea.STADIUM_APPROACH,
                    Coordinates.wgs84(23.1426859, 113.3204437), Coordinates.wgs84(23.1427228, 113.3194427)),
            new Site("广州天河体育中心", Provider.AMAP, NavigationTrialArea.STADIUM_APPROACH,
                    Coordinates.wgs84(23.1400524, 113.3196505), Coordinates.wgs84(23.1394767, 113.3201425))
    };
    private static volatile String hostPlaceholder;
    private static volatile Resources resources;
    private static final Object UNAVAILABLE = new Object();

    private WeakReference<Object> lastActive = new WeakReference<>(null);
    private volatile Site activeSite;
    private final ThreadLocal<Site> publishing = new ThreadLocal<>();
    private volatile WeakReference<Object> published = new WeakReference<>(null);
    private volatile WeakReference<Object> legacyCard = new WeakReference<>(null);
    private final ThreadLocal<String> compose = new ThreadLocal<>();
    private String lastRow = "";

    private static Site site(Coordinates point, boolean allowRoadEnd) {
        if (point != null) for (Site s : SITES) {
            if (representation(point, s.poi, 12) != null
                    || (allowRoadEnd && representation(point, s.roadEnd, 12) != null)) return s;
        }
        return null;
    }

    static String goal(Coordinates point) {
        Site s = site(point, false);
        return s == null ? null : s.name;
    }

    static boolean start(Coordinates from, Coordinates to) {
        Site s = site(to, false);
        return s != null && representation(from, s.from, 90) != null;
    }

    // Fake Location sends inverse-calibrated WGS84 input. Maps may also carry the road layer's GCJ02 display position.
    // Compare only the three explicit representations of a fixed public landmark; never transform a navigation request.
    private static String representation(Coordinates point, Coordinates landmark, int limit) {
        if (point == null) return null;
        if (point.distanceMetersTo(landmark) <= limit) return "WGS";
        Coordinates displayed = landmark.toGcj02();
        if (point.distanceMetersTo(Coordinates.wgs84(displayed.latitude, displayed.longitude)) <= limit) return "ROAD";
        Coordinates mockInput = Coordinates.gcj02(landmark.latitude, landmark.longitude).toWgs84();
        return point.distanceMetersTo(mockInput) <= limit ? "MOCK" : null;
    }

    static void eligibility(Coordinates from, Coordinates to, boolean enabled, boolean accepted) {
        Site s = site(to, false);
        if (s == null) return;
        String input = representation(from, s.from, 90);
        emit("public-name-gate source=" + s.provider + " origin=" + (input == null ? "OUTSIDE" : input)
                + " destination=" + representation(to, s.poi, 12) + " switch=" + enabled + " guided=" + accepted);
    }

    static boolean reroute(Coordinates fix, Coordinates to) {
        Site s = site(to, false);
        return s != null && fix != null && fix.distanceMetersTo(s.from) <= 1600 && fix.distanceMetersTo(s.poi) <= 1600;
    }

    static String kind(Object value, String expected) {
        if (value == UNAVAILABLE) return "UNAVAILABLE";
        if (value == null || value.toString().isBlank()) return "EMPTY";
        String text = value.toString().trim();
        if (text.equals(expected)) return "EXPECTED";
        if (expected != null && text.contains(expected)) return "CONTAINS_EXPECTED";
        if (text.equals(hostPlaceholder) || text.equalsIgnoreCase("Point on map") || text.equals("地图上的点"))
            return "POINT_ON_MAP";
        if (text.length() <= 256 && text.chars().anyMatch(Character::isDigit) &&
                (NativeRouteRequest.displayName(text) == null || text.matches(".*[0-9]°.*[0-9]°.*"))) return "COORD";
        return "OTHER";
    }

    static String waypoint(Object cjur, int number) {
        if (cjur == null || (number != 1 && number != 4)) return null;
        try { return (String) field(cjur, number == 1 ? "d" : "k"); }
        catch (ReflectiveOperationException ignored) { return null; }
    }

    static void emit(String message) { if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, message); }

    static void install(XposedModule module, HostSymbols symbols) {
        NamedRequestObservation.install(module, symbols);
        HostHooks hooks = new HostHooks(module);
        NamedObservation probe = new NamedObservation();
        try {
            hooks.add(symbols.method(symbols.type("yif"), "b", Context.class), "public-name-model", chain -> {
                Object result = chain.proceed();
                if (Log.isLoggable(TAG, Log.DEBUG)) try {
                    resources = ((Context) chain.getArg(0)).getResources();
                    hostPlaceholder = resources.getString(POINT_ON_MAP);
                    Site site = owned(result);
                    if (site != null) observeModel("built", site, result);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
                return result;
            });
            hooks.add(symbols.declaredMethod(symbols.type("bmag"), "call"), "public-name-active", chain -> {
                Object result = chain.proceed();
                if (Log.isLoggable(TAG, Log.DEBUG)) try {
                    Object engine = field(field(chain.getThisObject(), "b"), "a");
                    Object controller = read(field(engine, "D"), "h");
                    probe.active(controller == null ? null : field(controller, "d"));
                } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
                return result;
            });
            // Only observe the actual placemark returned inside the owned arrival publication call.
            hooks.add(symbols.declaredMethod(symbols.type("anzh"), "b", symbols.type("yij")), "public-name-arrival", chain -> {
                Site previous = probe.publishing.get();
                try {
                    Site value = null;
                    if (Log.isLoggable(TAG, Log.DEBUG)) try { value = owned(chain.getArg(0)); }
                    catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
                    if (value == null) probe.publishing.remove(); else probe.publishing.set(value);
                    return chain.proceed();
                } finally {
                    if (previous == null) probe.publishing.remove(); else probe.publishing.set(previous);
                }
            });
            hooks.add(symbols.declaredMethod(symbols.type("ool"), "a"), "public-name-published-place", chain -> {
                Object result = chain.proceed();
                Site s = probe.publishing.get();
                if (s != null) try {
                    probe.published = new WeakReference<>(result);
                    emit("public-name-placemark source=" + s.provider + " name=" + kind(title(read(result, "a")), s.name)
                            + " display=" + kind(optional(result, "aP"), s.name)
                            + " primary=" + kind(optional(result, "bA"), s.name));
                } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
                return result;
            });
            for (String frame : new String[]{"aogm", "ahpt"}) {
                hooks.add(symbols.declaredMethod(symbols.type(frame), "a", Object.class, Object.class),
                        "public-name-compose-" + frame, chain -> {
                    String previous = probe.compose.get();
                    try {
                        if (Log.isLoggable(TAG, Log.DEBUG) && probe.activeSite != null) try {
                            if (frame.equals("aogm") || ((Integer) field(chain.getThisObject(), "$cid")) == 20)
                                probe.compose.set(frame);
                        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
                        return chain.proceed();
                    } finally {
                        if (previous == null) probe.compose.remove(); else probe.compose.set(previous);
                    }
                });
            }
            hooks.add(symbols.declaredMethod(symbols.type("ooi"), "bA"), "public-name-compose-row", chain -> {
                Object value = chain.proceed();
                String frame = probe.compose.get();
                if (frame != null) try { probe.row(frame, chain.getThisObject(), value); }
                catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
                return value;
            });
            hooks.add(symbols.declaredMethod(symbols.type("aoes"), "J", symbols.type("ooi")), "public-name-card", chain -> {
                Object result = chain.proceed();
                if (Log.isLoggable(TAG, Log.DEBUG)) try {
                    probe.card(chain.getThisObject(), chain.getArg(0));
                } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
                return result;
            });
            hooks.activate();
            emit("public-name-ready");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            hooks.discard();
            emit("public-name-unavailable");
        }
    }

    private synchronized void active(Object model) throws ReflectiveOperationException {
        if (lastActive.get() == model) return;
        lastActive = new WeakReference<>(model);
        activeSite = owned(model);
        if (activeSite != null) observeModel("adopted", activeSite, model);
    }

    private static Site owned(Object model) throws ReflectiveOperationException {
        if (model == null) return null;
        String id = (String) read(field(model, "ac"), "M");
        Provider provider = NativeRouteResponse.navigationTripProvider(id);
        if (provider == null || !id.contains("/" + DrivingNavigationTrial.MARKER)) return null;
        Site s = site(position(read(model, "w")), true);
        return s != null && s.provider == provider ? s : null;
    }

    private static void observeModel(String stage, Site site, Object model) throws ReflectiveOperationException {
        String id = (String) read(field(model, "ac"), "M");
        Object point = read(model, "w");
        Object[] steps = (Object[]) field(model, "j");
        Object finalStep = steps.length == 0 ? null : steps[steps.length - 1];
        Object banner = finalStep != null && "DESTINATION".equals(((Enum<?>) field(finalStep,"c")).name())
                ? field(finalStep, "q") : UNAVAILABLE;
        emit("public-name-model stage=" + stage + " source=" + site.provider
                + " phase=" + (id.contains("/" + DrivingNavigationTrial.MARKER + "reroute/") ? "reroute" : "initial")
                + " title=" + kind(optional(point, "C"), site.name) + " label=" + kind(optional(point, "B"), site.name)
                + " nativeDisplay=" + kind(title(point), site.name) + " terminal=" + kind(banner, site.name));
    }

    private void card(Object card, Object placemark) throws ReflectiveOperationException {
        Object model = field(card, "j"), waypoint = field(card, "k");
        Site ownedSite = owned(model);
        Site s = ownedSite;
        if (s == null) {
            Site last = activeSite;
            if (last == null || site(position(waypoint), true) != last) return;
            s = last;
        }
        emit("public-name-card source=" + s.provider + " ownedModel=" + (ownedSite != null)
                + " sameWaypoint=" + (model != null && read(model,"w") == waypoint)
                + " waypoint=" + kind(title(waypoint), s.name)
                + " placemark=" + kind(optional(placemark, "aP"), s.name)
                + " placemarkWaypoint=" + kind(title(optional(placemark, "a")), s.name)
                + " displayed=" + kind(field(card, "o"), s.name));
        legacyCard = new WeakReference<>(placemark);
    }

    private synchronized void row(String frame, Object placemark, Object text) throws ReflectiveOperationException {
        Site s = activeSite;
        if (s == null) return;
        Object waypoint = read(placemark, "a");
        boolean same = published.get() == placemark, legacy = legacyCard.get() == placemark;
        if (!same && !legacy && site(position(waypoint), true) != s) return;
        String line = "public-name-primary source=" + s.provider + " frame=" + frame
                + " samePublished=" + same + " sameLegacy=" + legacy
                + " waypoint=" + kind(title(waypoint), s.name) + " displayed=" + kind(text, s.name);
        if (!line.equals(lastRow)) {
            emit(line);
            lastRow = line;
        }
    }

    private static Coordinates position(Object waypoint) throws ReflectiveOperationException {
        if (waypoint == null) return null;
        Object ll = read(waypoint, "m");
        return ll == null ? null : Coordinates.wgs84((Double) field(ll, "a"), (Double) field(ll, "b"));
    }

    private static Object title(Object waypoint) {
        if (waypoint == null || resources == null || waypoint == UNAVAILABLE) return UNAVAILABLE;
        try {
            Method display = waypoint.getClass().getMethod("aq", Resources.class, boolean.class);
            display.setAccessible(true);
            return display.invoke(waypoint, resources, true);
        } catch (ReflectiveOperationException | RuntimeException ignored) { return UNAVAILABLE; }
    }

    private static Object optional(Object from, String key) {
        if (from == null) return null;
        try { return read(from, key); }
        catch (ReflectiveOperationException | RuntimeException ignored) { return UNAVAILABLE; }
    }

    private static Object read(Object from, String key) throws ReflectiveOperationException {
        Method m = from.getClass().getMethod(key);
        m.setAccessible(true);
        return m.invoke(from);
    }

    private static Object field(Object from, String key) throws ReflectiveOperationException {
        for (Class<?> type = from.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field f = type.getDeclaredField(key);
                f.setAccessible(true);
                return f.get(from);
            } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(key);
    }
}
