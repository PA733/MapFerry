package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.view.Window;

import com.ypemc.mapferry.ipc.PlaceAliasStore;
import com.ypemc.mapferry.ipc.SearchClient;
import dalvik.system.PathClassLoader;
import com.ypemc.mapferry.core.Coordinates;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.Serializable;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Feed the release adapter's before-hook preparation into Maps' real selected-pin builder. */
public final class SelectedPinArt {
    private static final double TOLERANCE = 0.02; // metres; the host anchor itself is double precision.
    private final ClassLoader host;
    private final Object unsafe, sheet, engine, sink;
    private final Method allocate, prepare, activate;
    private final NativeMapCoordinates geometry;
    private final NativeResultPins resultPins;
    private final NativeSelectedPin selected;
    private final NativePlaceResponse response;
    private final Field cache, source, sinkCall, captured;
    private final WindowOwner owner;
    private final Map<Activity, Boolean> modes;
    // Same synthetic point A used by the offline places trial, offset from the public tower.
    private final Coordinates raw = Coordinates.gcj02(23.10646 + 0.001, 113.32452 - 0.001);
    private final Coordinates geographic = raw.toWgs84();
    private final JSONArray cases = new JSONArray();

    // Only ownership of a shared root is needed. No Activity is attached or displayed.
    private static final class WindowOwner extends Activity {
        Window fixtureWindow;
        @Override public Window getWindow() { return fixtureWindow; }
    }
    private static final class VisibleView extends View {
        View fixtureRoot;
        VisibleView(Context context) { super(context); }
        @Override public boolean isShown() { return true; }
        @Override public boolean isAttachedToWindow() { return true; }
        @Override public View getRootView() { return fixtureRoot; }
    }

    private Class<?> type(String name) throws ClassNotFoundException { return host.loadClass(name); }

    private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private Object blank(Class<?> cls) throws ReflectiveOperationException {
        return allocate.invoke(unsafe, cls);
    }

    private static <T> T construct(Class<T> type, Class<?>[] params, Object... args) throws ReflectiveOperationException {
        Constructor<T> constructor = type.getDeclaredConstructor(params);
        constructor.setAccessible(true);
        return constructor.newInstance(args);
    }

    @SuppressWarnings("unchecked")
    private SelectedPinArt(ClassLoader host) throws ReflectiveOperationException {
        this.host = host;
        Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        unsafe = field(unsafeType, "theUnsafe").get(null);
        allocate = unsafeType.getMethod("allocateInstance", Class.class);
        owner = (WindowOwner) blank(WindowOwner.class);
        owner.fixtureWindow = (Window) blank(Class.forName("com.android.internal.policy.PhoneWindow"));
        Field decor = field(owner.fixtureWindow.getClass(), "mDecor");
        VisibleView fixtureView = (VisibleView) blank(VisibleView.class);
        fixtureView.fixtureRoot = (View) blank(decor.getType());
        decor.set(owner.fixtureWindow, fixtureView.fixtureRoot);
        engine = Proxy.newProxyInstance(host, new Class<?>[]{type("bkhv")}, (p, method, args) -> {
            if ("b".equals(method.getName()) && method.getParameterCount() == 0) return fixtureView;
            throw new AssertionError("Unexpected map operation " + method.getName());
        });
        HostSymbols symbols = new HostSymbols(host);
        geometry = construct(NativeMapCoordinates.class, new Class<?>[]{HostSymbols.class, Consumer.class},
                symbols, (Consumer<Activity>) unused -> {});
        resultPins = construct(NativeResultPins.class, new Class<?>[]{HostSymbols.class}, symbols);
        field(NativeResultPins.class, "geometry").set(resultPins, geometry);
        response = new NativePlaceResponse(symbols);
        selected = construct(NativeSelectedPin.class, new Class<?>[]{HostSymbols.class, NativeResultPins.class,
                NativeMapCoordinates.class}, symbols, resultPins, geometry);
        prepare = NativeSelectedPin.class.getDeclaredMethod("prepare", Object.class, Activity.class);
        prepare.setAccessible(true);
        modes = (Map<Activity, Boolean>) field(NativeMapCoordinates.class, "roadMaps").get(geometry);

        sheet = blank(type("asnx"));
        cache = field(type("asnx"), "dq");
        source = field(type("asnx"), "bG");
        activate = type("asnx").getMethod("bE", boolean.class);
        field(type("nzg"), "aO").setBoolean(sheet, true);
        field(type("ai"), "Q").set(sheet, fixtureView);
        Object holderStatus = blank(type("astf"));
        field(type("astf"), "aa").setBoolean(holderStatus, true);
        field(type("astf"), "E").setBoolean(holderStatus, true);
        field(type("asnx"), "by").set(sheet, holderStatus);
        Object controls = blank(type("asnd"));
        Object renderer = blank(type("asnf"));
        field(type("asnx"), "bx").set(sheet, controls);
        field(type("asnd"), "c").set(controls, renderer);
        field(type("asnf"), "h").set(renderer, engine);
        field(type("asnf"), "f").set(renderer, type("bkxy").getConstructor().newInstance());
        sink = type("omo").getConstructor().newInstance();
        field(type("asnf"), "e").set(renderer, sink);
        captured = field(type("omo"), "pin");
        sinkCall = field(type("omo"), "calls");
    }

    private Object place(boolean owned) throws ReflectiveOperationException {
        PlaceAliasStore.Alias alias = construct(PlaceAliasStore.Alias.class,
                new Class<?>[]{long.class, long.class}, 0xfff0000000000001L, -1L);
        SearchClient.Result row = construct(SearchClient.Result.class, new Class<?>[]{
                String.class, String.class, String.class, double.class, double.class, double.class,
                PlaceAliasStore.Alias.class}, "synthetic", "公开测试门店", "", geographic.latitude,
                geographic.longitude, Double.NaN, alias);
        Object payload = response.build(row.name, Collections.singletonList(row), 0, 0, false);
        if (owned) {
            resultPins.remember(payload);
            SearchClient.Result anonymous = new SearchClient.Result("test", "坐标样例", "",
                    geographic.latitude, geographic.longitude, Double.NaN);
            List<SearchClient.Result> samePoint = java.util.Arrays.asList(row, anonymous);
            Object mixed = response.build(row.name, samePoint, 0, 0, false);
            resultPins.remember(mixed);
            List<?> rows = (List<?>) type("crbs").getField("d").get(mixed);
            Field loaded = type("cqyu").getField("S");
            require(!loaded.getBoolean(rows.get(0)) && loaded.getBoolean(rows.get(1)),
                    "A coordinate card must be complete without marking a provider sibling as loaded");
        }
        Object proto = ((List<?>) type("crbs").getField("d").get(payload)).get(0);
        Object builder = type("ool").getConstructor().newInstance();
        type("ool").getMethod("N", type("cqyu")).invoke(builder, proto);
        return type("ool").getMethod("a").invoke(builder);
    }

    private void use(Object model) throws ReflectiveOperationException {
        source.set(sheet, type("ayej").getConstructor(type("ayeg"), Serializable.class, boolean.class, boolean.class)
                .newInstance(null, model, true, false));
    }

    private Object numericPoint(double lat, double lon) throws ReflectiveOperationException {
        return type("bkas").getConstructor(double.class, double.class).newInstance(lat, lon);
    }

    private Coordinates numbers(Object point) throws ReflectiveOperationException {
        return Coordinates.wgs84(type("bkas").getField("a").getDouble(point),
                type("bkas").getField("b").getDouble(point));
    }

    private void assertState(String name, Object expected, Object canonical, boolean requireIdentity) throws Exception {
        Object pin = captured.get(sink);
        require(pin != null && cache.get(sheet) != null, name + " did not reach native pin dispatch");
        Object anchor = type("bkab").getMethod("k").invoke(pin);
        Object model = type("asnx").getMethod("h").invoke(sheet);
        require(type("ooi").getMethod("u").invoke(model) == canonical, name + " changed canonical point");
        double cacheDelta = numbers(cache.get(sheet)).distanceMetersTo(numbers(anchor));
        double expectedDelta = numbers(expected).distanceMetersTo(numbers(anchor));
        require(cacheDelta <= TOLERANCE && expectedDelta <= TOLERANCE, name + " changed the render point");
        if (requireIdentity) require(anchor == expected, name + " replaced explicit or WGS84 object");
        cases.put(new JSONObject().put("case", name).put("cacheToDispatchMetres", cacheDelta)
                .put("expectedToDispatchMetres", expectedDelta)
                .put("canonicalToDispatchMetres", numbers(canonical).distanceMetersTo(numbers(anchor))));
    }

    private static void require(boolean ok, String reason) { if (!ok) throw new AssertionError(reason); }

    private void draw() throws ReflectiveOperationException {
        prepare.invoke(selected, sheet, null);
        nativeDraw();
    }

    private void nativeDraw() throws ReflectiveOperationException {
        int before = sinkCall.getInt(sink);
        captured.set(sink, null);
        try {
            activate.invoke(sheet, false);
        } catch (InvocationTargetException stop) {
            Throwable cause = stop.getCause();
            if (!(cause instanceof UnsupportedOperationException)
                    || !"fixture captured native pin".equals(cause.getMessage())) throw stop;
        }
        require(sinkCall.getInt(sink) == before + 1, "Map did not receive exactly one selected pin");
    }

    private void change(boolean road) {
        modes.put(owner, road);
        try {
            int before = sinkCall.getInt(sink);
            captured.set(sink, null);
            selected.mapModeChanged(owner);
            require(sinkCall.getInt(sink) == before + 1, "Layer switch did not redraw the selected pin");
        } catch (IllegalAccessException failure) { throw new AssertionError(failure); }
    }

    private void verifyNativeLayer(Object model, Object other, Object wgs, Object road) throws Exception {
        Method prepare = NativeResultPins.class.getDeclaredMethod("prepare", Object.class, List.class);
        Method originals = NativeResultPins.class.getDeclaredMethod("originals", List.class);
        prepare.setAccessible(true);
        originals.setAccessible(true);
        Object layer = blank(type("alwk")), renderer = blank(type("awnc"));
        field(type("alwk"), "b").set(layer, renderer);
        field(type("alwk"), "a").set(layer, new java.util.ArrayList<>());
        field(type("awnc"), "a").set(renderer, engine);
        Constructor<?> row = type("awnm").getConstructor(type("ooi"));
        Object input = row.newInstance(model), foreign = row.newInstance(other);
        List<?> rows = Collections.singletonList(input);
        require(prepare.invoke(resultPins, layer, java.util.Arrays.asList(input, foreign)) == null,
                "Equal coordinates or IDs let an unissued row enter the layer");
        modes.put(owner, true);
        List<?> shown = (List<?>) prepare.invoke(resultPins, layer, rows);
        Object copy = field(type("awnm"), "a").get(shown.get(0));
        Method point = type("ooi").getMethod("u");
        require(copy != model && point.invoke(model) == wgs, "Projection mutated the canonical place");
        require(numbers(point.invoke(copy)).distanceMetersTo(numbers(road)) < TOLERANCE, "Layer is off the road grid");
        for (String getter : new String[]{"aQ", "t"}) {
            Method read = type("ooi").getMethod(getter);
            require(read.invoke(model).equals(read.invoke(copy)), "Layer lost title or ID");
        }
        List<?> again = (List<?>) prepare.invoke(resultPins, layer, shown);
        require(again.get(0) == shown.get(0), "Projected the same road row twice");
        List<?> restored = (List<?>) originals.invoke(resultPins, shown);
        require(restored.get(0) == input, "Restored a different result");
        modes.put(owner, false);
        require(prepare.invoke(resultPins, layer, restored) == restored, "Satellite projected twice");
        List<?> satellite = (List<?>) prepare.invoke(resultPins, layer, shown);
        require(satellite.get(0) == input, "Satellite retained a projected road coordinate");
    }

    private JSONObject run() throws Exception {
        Object model = place(true), foreign = place(false);
        Object wgs = type("ooi").getMethod("u").invoke(model);
        Object foreignWgs = type("ooi").getMethod("u").invoke(foreign);
        Object road = geometry.forMarker(wgs, true); // Same production projection used by NativeResultPins.
        require(numbers(road).distanceMetersTo(Coordinates.wgs84(raw.latitude, raw.longitude)) <= TOLERANCE,
                "Search pin does not match fixed provider coordinates");
        verifyNativeLayer(model, foreign, wgs, road);
        use(model);
        modes.put(owner, true);
        require(geometry.usesRoadCoordinates(engine), "Simulated road owner does not match map view");
        nativeDraw();
        assertState("unmodified host before correction on a road map", wgs, wgs, true);
        double uncorrected = numbers(road).distanceMetersTo(numbers(cache.get(sheet)));
        require(uncorrected > 600, "Negative control did not expose the expected offset on this fixed point");
        cache.set(sheet, null);
        draw(); assertState("road on first activation", road, wgs, false);
        draw(); assertState("repeat draw on the same road map", road, wgs, false);
        change(false); assertState("road to satellite", wgs, wgs, true);
        change(true); assertState("satellite to road", road, wgs, false);
        Object hostAnchor = numericPoint(geographic.latitude + 0.002, geographic.longitude + 0.002);
        cache.set(sheet, hostAnchor);
        draw(); assertState("explicit host anchor", hostAnchor, wgs, true);
        Object equalValue = numericPoint(geographic.latitude, geographic.longitude);
        cache.set(sheet, equalValue);
        draw(); assertState("explicit separate point with equal numbers", equalValue, wgs, true);
        cache.set(sheet, null);
        draw(); assertState("owned road selection restored", road, wgs, false);
        use(foreign);
        draw(); assertState("same-coordinate unowned replacement", foreignWgs, foreignWgs, true);
        return new JSONObject().put("cases", cases).put("uncorrectedRoadToResultPinMetres", uncorrected)
                .put("nativeSelectedBuilder", "asnx.bE -> bkaa.o -> omo.g")
                .put("canonicalUnchanged", true).put("nativeResultIdentityPreserved", true)
                .put("mixedBatchRejected", true).put("networkRequests", 0);
    }

    public static void main(String[] args) {
        try {
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
            ClassLoader host = new PathClassLoader(args[0] + ":" + args[1], SelectedPinArt.class.getClassLoader());
            System.out.println(new SelectedPinArt(host).run());
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        }
    }
}
