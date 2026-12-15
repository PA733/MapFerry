package com.ypemc.mapferry.hook;

import android.os.SystemClock;
import android.util.Log;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Test APK only. Stores at most one recently drawn marker for each fixed public POI. */
final class SelectedPinProbe {
    private static final String TAG = "MapsBridgePinAB";
    static final boolean FIX = Log.isLoggable("MBPinABFix", Log.VERBOSE);
    private static final String MODE = FIX ? "B" : "A";
    private static final String[] LABELS = {"tower", "place-a", "place-b"};
    private static final String[] TITLES = {"广州塔", ProbeTitles.A, ProbeTitles.B};
    private static final long TTL = 180_000L;
    private static final double METRES = Math.PI * 6_371_010.0 / 180.0;
    private static SelectedPinProbe installed;
    private static final ThreadLocal<Map<Object, Object>> submitted = new ThreadLocal<>();
    private final Sample[] latest = new Sample[TITLES.length];
    private final ThreadLocal<Selection> current = new ThreadLocal<>();
    private final Method selected, row, position, title, serialize;
    private final Field location, lat, lon, featureGeometry, featureAnchor, sheetAnchor, controls, renderer, map;
    private final NativeMapCoordinates geometry;

    static final class Sample {
        final int index;
        final WeakReference<Object> engine, immutable, wgs;
        final double latitude, longitude;
        final boolean road, listArgOriginal;
        final long time = SystemClock.elapsedRealtime();
        double listLat, listLon;
        boolean packed;
        Sample(int index, Object engine, Object immutable, Object wgs, double lat, double lon,
               Object listPoint, boolean road) {
            this.index = index;
            this.engine = new WeakReference<>(engine);
            this.immutable = new WeakReference<>(immutable);
            this.wgs = new WeakReference<>(wgs);
            this.latitude = lat;
            this.longitude = lon;
            this.road = road;
            this.listArgOriginal = wgs == listPoint;
        }
    }

    private static final class Selection {
        final Sample sample;
        final Object model, point;
        final boolean sameImmutable, road;
        Selection(Sample sample, Object model, Object point, boolean sameImmutable, boolean road) {
            this.sample = sample; this.model = model; this.point = point;
            this.sameImmutable = sameImmutable; this.road = road;
        }
    }

    private SelectedPinProbe(HostSymbols s, NativeMapCoordinates geometry) throws ReflectiveOperationException {
        this.geometry = geometry;
        Class<?> sheet = s.type("asnx"), place = s.type("ooi");
        selected = s.method(sheet, "h");
        row = s.method(place, "ay");
        position = s.method(place, "u");
        title = s.method(place, "aQ");
        location = s.field(s.type("cqyu"), "g");
        lat = s.field(s.type("bkas"), "a");
        lon = s.field(s.type("bkas"), "b");
        featureGeometry = s.field(s.type("cikj"), "h");
        featureAnchor = s.field(s.type("cigs"), "c");
        serialize = s.method(s.type("cnrh"), "toByteArray");
        sheetAnchor = s.declaredField(sheet, "dq");
        sheetAnchor.setAccessible(true);
        controls = s.field(sheet, "bx");
        renderer = s.field(s.type("asnd"), "c");
        map = s.declaredField(s.type("asnf"), "h");
        map.setAccessible(true);
    }

    static void install(HostHooks hooks, HostSymbols s, NativeMapCoordinates geometry) throws ReflectiveOperationException {
        if (!s.isReferenceBuild()) return;
        SelectedPinProbe probe = new SelectedPinProbe(s, geometry);
        // Capture actual marker geometry only within a verified module batch.
        Field feature = s.field(s.type("blrh"), "b");
        Field instance = s.declaredField(s.type("cnqz"), "instance");
        instance.setAccessible(true);
        hooks.add(s.method(s.type("blrh"), "e"), "trial-list-feature", chain -> {
            Object handle = chain.proceed();
            Map<Object, Object> batch = submitted.get();
            if (batch != null && handle != null) {
                try { batch.put(handle, instance.get(feature.get(chain.getThisObject()))); }
                catch (ReflectiveOperationException | RuntimeException ignored) {}
            }
            return handle;
        });
        Method activate = s.method(s.type("asnx"), "bE", boolean.class);
        Method overlay = s.method(s.type("asnf"), "b", s.type("ooi"), s.type("bkas"), boolean.class);
        Method setter = s.method(s.type("bkaa"), "o", s.type("bkas"));
        hooks.add(activate, "trial-pin-scope", chain -> {
            Selection previous = probe.current.get();
            Selection selected = probe.match(chain.getThisObject());
            probe.current.set(selected);
            try {
                return chain.proceed();
            } finally {
                if (selected != null) {
                    try { probe.measure(selected, probe.sheetAnchor.get(chain.getThisObject()), "sheet-cache"); }
                    catch (ReflectiveOperationException | RuntimeException ignored) {}
                }
                if (previous == null) probe.current.remove(); else probe.current.set(previous);
            }
        });
        hooks.add(overlay, "trial-selected-overlay", chain -> {
            Selection selection = probe.current.get();
            if (selection != null && selection.model == chain.getArg(0)) {
                probe.measure(selection, chain.getArg(1), "asnf.b");
            }
            return chain.proceed();
        });
        hooks.add(setter, "trial-selected-setter", chain -> {
            Selection selection = probe.current.get();
            if (selection != null) probe.measure(selection, chain.getArg(0), "bkaa.o");
            return chain.proceed();
        });
        installed = probe;
        Log.i(TAG, "ready mode=" + MODE);
    }

    private static int index(Object value) {
        if (!(value instanceof String)) return -1;
        String name = ((String) value).replace('（', '(').replace('）', ')').trim();
        for (int i = 0; i < TITLES.length; i++) if (TITLES[i].equals(name)) return i;
        return -1;
    }

    static Map<Object, Object> begin() {
        Map<Object, Object> previous = submitted.get();
        submitted.set(new IdentityHashMap<>());
        return previous;
    }

    static Map<Object, Object> end(Map<Object, Object> previous) {
        Map<Object, Object> captured = submitted.get();
        if (previous == null) submitted.remove(); else submitted.set(previous);
        return captured;
    }

    static void shown(Map<Object, Object> captured, Object engine, Field model, List<?> original, List<?> projected,
                      List<?> handles) throws ReflectiveOperationException {
        SelectedPinProbe p = installed;
        if (p == null || captured == null || original.size() != projected.size()) return;
        boolean road = p.geometry.usesRoadCoordinates(engine);
        for (int i = 0; i < original.size(); i++) {
            Object place = model.get(original.get(i));
            int id = index(p.title.invoke(place));
            if (id < 0) continue;
            Object wgs = p.position.invoke(place), display = p.position.invoke(model.get(projected.get(i)));
            Object immutable = p.location.get(p.row.invoke(place));
            if (wgs == null || display == null || immutable == null) continue;
            double latitude = p.lat.getDouble(wgs), longitude = p.lon.getDouble(wgs);
            if (!(latitude >= -90 && latitude <= 90 && longitude >= -180 && longitude <= 180)) continue;
            for (Object handle : handles) {
                Object feature = captured.get(handle);
                if (feature == null) continue;
                Sample sample = new Sample(id, engine, immutable, wgs, latitude, longitude, display, road);
                packed(sample, feature);
                if (!sample.packed || !near(p.lat.getDouble(display), p.lon.getDouble(display), sample.listLat, sample.listLon)) {
                    continue;
                }
                shown(sample);
                break;
            }
        }
    }

    private static void packed(Sample sample, Object feature) {
        if (sample == null) return;
        try {
            SelectedPinProbe p = installed;
            Object anchor = p.featureAnchor.get(p.featureGeometry.get(feature));
            // a.v(bkaz) serializes bkaz.q()/s() as two little-endian E7 integers in cigt field 1.
            byte[] bytes = (byte[]) p.serialize.invoke(anchor);
            if (bytes.length != 10 || bytes[0] != 10 || bytes[1] != 8) {
                Log.i(TAG, "list-anchor-format mode=" + MODE + " poi=" + LABELS[sample.index]);
                return;
            }
            ByteBuffer b = ByteBuffer.wrap(bytes, 2, 8).order(ByteOrder.LITTLE_ENDIAN);
            sample.listLat = b.getInt() / 1e7;
            sample.listLon = b.getInt() / 1e7;
            if (Math.abs(sample.listLat - sample.latitude) < 0.03
                    && Math.abs(sample.listLon - sample.longitude) < 0.03) sample.packed = true;
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
    }

    private static void shown(Sample sample) {
        if (sample == null || !sample.packed) return;
        SelectedPinProbe p = installed;
        synchronized (p.latest) { p.latest[sample.index] = sample; }
        Log.i(TAG, String.format(Locale.ROOT, "list mode=%s poi=%s road=%b listArgOriginal=%b listFromWgsE=%.2f listFromWgsN=%.2f",
                MODE, LABELS[sample.index], sample.road, sample.listArgOriginal,
                east(sample.latitude, sample.longitude, sample.listLon),
                METRES * (sample.listLat - sample.latitude)));
    }

    private Selection match(Object sheet) {
        try {
            Object place = selected.invoke(sheet);
            if (place == null) return null;
            Object point = position.invoke(place);
            if (point == null) return null;
            Object engine = map.get(renderer.get(controls.get(sheet)));
            Object immutable = location.get(row.invoke(place));
            long now = SystemClock.elapsedRealtime();
            synchronized (latest) {
                for (Sample sample : latest) {
                    if (sample == null || sample.engine.get() != engine || now - sample.time > TTL) continue;
                    boolean same = sample.immutable.get() == immutable && immutable != null;
                    if (!same && (index(title.invoke(place)) != sample.index
                            || Math.abs(lat.getDouble(point) - sample.latitude) > 0.00001
                            || Math.abs(lon.getDouble(point) - sample.longitude) > 0.00001)) continue;
                    return new Selection(sample, place, point, same, geometry.usesRoadCoordinates(engine));
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
        return null;
    }

    private static double east(double lat, double from, double to) {
        return METRES * Math.cos(Math.toRadians(lat)) * (to - from);
    }

    private static boolean near(double a, double b, double lat, double lon) {
        return Math.hypot(east(lat, lon, b), METRES * (a - lat)) <= 2;
    }

    private void measure(Selection s, Object target, String path) {
        if (target == null) return;
        try {
            Sample ref = s.sample;
            double a = lat.getDouble(target), b = lon.getDouble(target);
            double modelLat = lat.getDouble(s.point), modelLon = lon.getDouble(s.point);
            // A nested renderer may handle a different map object. Emit no position-derived
            // value unless its anchor is within two metres of this fixture's WGS or list marker.
            if (!near(a, b, ref.latitude, ref.longitude) && !near(a, b, ref.listLat, ref.listLon)) {
                Log.i(TAG, "other-anchor mode=" + MODE + " poi=" + LABELS[ref.index] + " path=" + path);
                return;
            }
            Log.i(TAG, String.format(Locale.ROOT,
                    "select mode=%s poi=%s path=%s listRoad=%b selectedRoad=%b immutableSame=%b modelPointSame=%b argIsModelPoint=%b selMinusListE=%.2f selMinusListN=%.2f wgsE=%.2f wgsN=%.2f",
                    MODE, LABELS[ref.index], path, ref.road, s.road, s.sameImmutable, s.point == ref.wgs.get(), target == s.point,
                    east(ref.listLat, ref.listLon, b), METRES * (a-ref.listLat),
                    east(ref.latitude, ref.longitude, modelLon), METRES * (modelLat-ref.latitude)));
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
    }
}
