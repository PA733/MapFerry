package com.ypemc.mapferry.hook;

import android.content.Context;
import android.content.ContextWrapper;
import android.os.Looper;

import com.ypemc.mapferry.ipc.PlaceAliasStore;
import com.ypemc.mapferry.ipc.SearchClient;
import com.ypemc.mapferry.core.PlaceDetails;
import dalvik.system.PathClassLoader;
import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** Runs the trial APK's actual response builder and Maps' unmodified success chain in a shell process. */
public final class NativeResponseArt {
    private final ClassLoader host;
    private final NativeDetailTransport projection;
    private final HostSymbols symbols;
    private final boolean archived;
    private int timings;

    private NativeResponseArt(ClassLoader host, HostSymbols symbols) throws ReflectiveOperationException {
        this.host = host;
        this.symbols = symbols;
        archived = !symbols.isReferenceBuild();
        Context context = new ContextWrapper(null) {
            @Override public Context getApplicationContext() { return this; }
        };
        Constructor<NativeDetailTransport> ctor = NativeDetailTransport.class.getDeclaredConstructor(
                HostSymbols.class, Context.class, NativePlaceResponse.class, BooleanSupplier.class);
        ctor.setAccessible(true);
        projection = ctor.newInstance(symbols, context, new NativePlaceResponse(symbols), (BooleanSupplier) () -> true);
        // atlq.e() records decode latency via the Maps application graph. Supply only its metric.
        Object timing = type("bdyg").getConstructor(type("bfon"), AtomicReference.class).newInstance(null, null);
        Object metrics = Proxy.newProxyInstance(host, new Class<?>[]{type("bdza")}, (p, method, args) -> {
            if (!method.getName().equals("g")) throw new AssertionError("Unexpected metrics request");
            timings++;
            return timing;
        });
        Object graph = Proxy.newProxyInstance(host, new Class<?>[]{type("bdyy")}, (p, method, args) -> {
            if (!method.getName().equals(archived ? "aL" : "aM")) throw new AssertionError("Unexpected graph request");
            return metrics;
        });
        type("bgaq").getField("fixture").set(null, graph);
    }

    private Class<?> type(String name) throws ClassNotFoundException {
        if (!archived) return host.loadClass(name);
        // Extra fixture-only graph dependencies are deliberately absent from the adapter profile.
        String extra = switch (name) {
            case "bdyg" -> "bdvk";
            case "bfon" -> "bfmb";
            case "bdza" -> "bdwe";
            case "bdyy" -> "bdwc";
            case "bgaq" -> "bfye";
            case "asto" -> "asqv";
            case "aenh" -> "aelp";
            case "avdm" -> "aulz";
            case "bhrb" -> "bhpm";
            case "axmc" -> "axjh";
            case "cabb" -> "bzyx";
            default -> null;
        };
        return extra != null ? host.loadClass(extra) : symbols.type(name);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private JSONObject addressSection(Object model, List<String> expected, String address) throws Exception {
        Class<?> owner = type("auar");
        Constructor<?> ctor = owner.getConstructors()[0];
        Object[] args = new Object[ctor.getParameterCount()];
        // Select the ordinary address-row mode; no server-supplied section data is injected.
        args[4] = Proxy.newProxyInstance(host, new Class<?>[]{type("apmz")}, (p, method, values) -> {
            if (!method.getName().equals("a")) throw new AssertionError("Unexpected address-row configuration");
            return type("cgft").getField("a").get(null);
        });
        Object section = ctor.newInstance(args);
        Object holder = type("ayej").getConstructor(type("ayeg"), java.io.Serializable.class,
                boolean.class, boolean.class).newInstance(null, model, true, false);
        owner.getMethod("pO", type("ayej")).invoke(section, holder);
        String display = (String) type("ooi").getMethod("bx").invoke(model);
        List<?> displayed = (List<?>) owner.getMethod("d").invoke(section);
        CharSequence label = (CharSequence) type("audl").getField("a").get(displayed.get(0));
        boolean empty = (boolean) owner.getMethod("s").invoke(section);
        boolean visible = (boolean) owner.getMethod("pQ").invoke(section);
        require(empty == (display == null || display.isEmpty()) && visible == !empty,
                "Native address-row visibility disagrees with its text");
        require(java.util.Objects.equals(display, label), "Native address-row label differs from model");
        if (address.isEmpty()) require(empty, "Empty supplier address unexpectedly displayed");
        else require(empty || address.equals(display), "Native address-row contains a different address");
        return new JSONObject().put("providerAddress", address).put("addressLines", new JSONArray(expected))
                .put("addressGetter", display == null ? JSONObject.NULL : display)
                .put("sectionLabel", label == null ? JSONObject.NULL : label)
                .put("shouldShowSection", visible);
    }

    private JSONObject run(String name, String address, long number) throws Exception {
        long namespace = 0xfff123456789abcdL;
        double latitude = 23.10649, longitude = 113.32449;
        Constructor<PlaceAliasStore.Alias> alias = PlaceAliasStore.Alias.class.getDeclaredConstructor(long.class, long.class);
        alias.setAccessible(true);
        Constructor<SearchClient.Result> row = SearchClient.Result.class.getDeclaredConstructor(String.class, String.class,
                String.class, double.class, double.class, double.class, PlaceAliasStore.Alias.class,
                PlaceDetails.class);
        row.setAccessible(true);
        PlaceDetails details = address.isEmpty() ? PlaceDetails.EMPTY
                : new PlaceDetails("咖啡厅", "020-55550000", "周一至周日 09:00-17:45", 4.5, 37,
                        List.of("https://store.is.autonavi.com/fixture/detail.jpg",
                                "https://aos-cdn-image.amap.com/fixture/other.jpg"));
        SearchClient.Result provider = row.newInstance("fixture-place", name, address, latitude, longitude,
                Double.NaN, alias.newInstance(namespace, number), details);
        Object detail = projection.detailResponse(provider);
        Object request = type("cfts").getField("a").get(null);
        Object[] received = {null};
        Object listener = Proxy.newProxyInstance(host, new Class<?>[]{type("asto")}, (p, method, args) -> {
            require(method.getName().equals("a") && received[0] == null, "Expected exactly one host success");
            received[0] = args[0];
            return null;
        });
        Object decoder = type("atlq").getConstructor(type("cfts"), type("asto")).newInstance(request, listener);
        Object sink = type("bvzz").getConstructor(Object.class, Object.class, Object.class, byte[].class)
                .newInstance(decoder, listener, null, null);
        Object handle = type("atlo").getConstructor(type("aenh"), type("avdm"), type("bhrb"), type("axkb"),
                type("axmc"), type("cfts"), type("bvzz"), type("cabb"), long.class)
                .newInstance(null, null, null, null, null, request, sink, null, 0L);
        Object completion = type("atlm").getConstructor(type("atlo")).newInstance(handle);
        java.lang.reflect.Method accept = type("atlm").getMethod("a", type("cftt"), type("io.grpc.Status$Code"));
        int before = timings;
        accept.invoke(completion, detail, null);
        accept.invoke(completion, detail, null);
        require(received[0] != null && timings == before + 1 && type("atlo").getField("i").getBoolean(handle),
                "Success did not use the one-shot native decoder");
        for (String leg : new String[]{"p", "q"}) {
            Field backend = type("atlo").getDeclaredField(leg);
            backend.setAccessible(true);
            require(backend.get(handle) == null, "Unexpected backend handle");
        }
        Object model = received[0];
        Class<?> place = type("ooi");
        require(place.getField("c").getBoolean(model), "Native result is incomplete");
        require(name.equals(place.getMethod("aQ").invoke(model))
                && name.equals(place.getMethod("bq", boolean.class).invoke(model, true)), "Native titles differ");
        List<String> expected = address.isEmpty() ? Collections.emptyList() : Collections.singletonList(address);
        require(expected.equals(place.getMethod("bF").invoke(model)), "Native address lines differ");
        Object id = place.getMethod("t").invoke(model);
        require(type("bkal").getField("b").getLong(id) == namespace
                && type("bkal").getField("c").getLong(id) == number, "Native callback changed alias");
        Object point = place.getMethod("u").invoke(model);
        require(Math.abs(type("bkas").getField("a").getDouble(point) - latitude) <= 1e-6
                && Math.abs(type("bkas").getField("b").getDouble(point) - longitude) <= 1e-6,
                "Native callback changed WGS84 point");
        require(details.category.equals(place.getMethod("aP").invoke(model)), "Primary category differs");
        float score = (float) place.getMethod("e").invoke(model);
        require(Float.compare((float) details.rating, score) == 0, "Aggregate rating differs");
        require(Math.max(0, details.reviewCount) == (int) place.getMethod("f").invoke(model), "Review count differs");
        String phone = details.phone.isEmpty() ? null : details.phone;
        require(java.util.Objects.equals(phone, place.getMethod("bl").invoke(model)), "Phone display differs");
        require(java.util.Objects.equals(phone == null ? null : "02055550000", place.getMethod("bm").invoke(model)),
                "Dial target differs");
        if (archived) return new JSONObject().put("addressLinesMatch", true)
                .put("categoryRatingAndCountMatch", true).put("phoneAndDialTargetMatch", true);
        verifyHeaderActions(model, phone == null ? null : "02055550000");
        verifyPhotos(model, details.photoUrls);
        verifyHours(model, !details.openingHours.isEmpty());
        return addressSection(model, expected, address).put("categoryRatingAndCountMatch", true)
                .put("openingHoursMatch", true).put("phoneAndDialTargetMatch", true).put("galleryAndCoverMatch", true)
                .put("headerActionsAndCallTargetMatch", true);
    }

    private void verifyHeaderActions(Object model, String dialTarget) throws Exception {
        // Use the actual selector passed to the action bar by atbj.pO, then resolve its enums.
        Class<?> selector = type("asqo");
        Object actions = selector.getMethod("apply", Object.class).invoke(selector.getConstructor(int.class).newInstance(8), model);
        List<?> descriptors = (List<?>) type("ccnk").getField("b").get(actions);
        List<String> expected = dialTarget == null ? Collections.emptyList()
                : List.of("DIRECTIONS", "START_NAVIGATION", "CALL");
        require(descriptors.size() == expected.size(), "Header actions differ");
        for (int i = 0; i < descriptors.size(); i++) {
            int number = type("ccnj").getField("c").getInt(descriptors.get(i));
            Enum<?> action = (Enum<?>) type("ccng").getMethod("a", int.class).invoke(null, number);
            require(action.name().equals(expected.get(i)), "Header action order differs");
        }
        // aspq.e (native Call action) reads this number after checking device dial support.
        require(java.util.Objects.equals(dialTarget, type("ooi").getMethod("aJ").invoke(model)), "Call action target differs");
    }

    private void verifyPhotos(Object model, List<String> expected) throws Exception {
        Object gallery = type("ooi").getMethod("aC").invoke(model);
        List<?> pictures = (List<?>) type("crbc").getField("b").get(gallery);
        List<?> carousel = (List<?>) type("ooi").getMethod("bH").invoke(model);
        require(expected.size() == pictures.size() && expected.size() == carousel.size(), "Photo count differs");
        Field url = type("crao").getField("m");
        for (int i = 0; i < pictures.size(); i++) {
            require(expected.get(i).equals(url.get(pictures.get(i))) && expected.get(i).equals(url.get(carousel.get(i))),
                    "Gallery photo order differs");
        }
        Object cover = type("ooi").getMethod("aB").invoke(model);
        require((expected.isEmpty() ? "" : expected.get(0)).equals(url.get(cover)), "Cover URL differs");
    }

    private void verifyHours(Object model, boolean expected) throws Exception {
        Object schedule = type("ooi").getMethod("o").invoke(model);
        require(expected == (boolean) type("bakt").getMethod("k").invoke(schedule), "Schedule presence differs");
        if (!expected) return;
        Class<?> dayType = type("j$.time.DayOfWeek");
        for (Object weekday : dayType.getEnumConstants()) {
            Object day = type("bakt").getMethod("b", dayType).invoke(schedule, weekday);
            Object interval = type("bakl").getMethod("b").invoke(day);
            require(interval != null, "Missing daily interval for " + weekday);
            String opens = type("bakv").getField("e").get(interval).toString();
            String closes = type("bakv").getField("f").get(interval).toString();
            require("09:00".equals(opens) && "17:45".equals(closes),
                    "Daily interval differs for " + weekday + " (" + opens + "–" + closes + ")");
        }
    }

    public static void main(String[] args) {
        try {
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
            ClassLoader host = new PathClassLoader(args[0] + ":" + args[1], NativeResponseArt.class.getClassLoader());
            HostSymbols symbols = args.length == 3 ? new HostSymbols(host,
                    new JSONObject(java.nio.file.Files.readString(java.nio.file.Paths.get(args[2])))) : new HostSymbols(host);
            NativeResponseArt fixture = new NativeResponseArt(host, symbols);
            JSONArray addressRows = new JSONArray().put(fixture.run("广州塔测试入口甲", "公开地址样例", -1))
                    .put(fixture.run("广州塔测试入口乙", "", -2));
            if (!fixture.archived) NativeResponseArtHours.verify(host);
            System.out.println(new JSONObject().put("cases", 2).put("nativeSuccessfulDecodes", fixture.timings)
                    .put("nativeCallbacks", 2).put("duplicateDeliveries", 0).put("backendLegsStarted", 0)
                    .put("twoTitlesAddressPointFullAliasAndLoadedFlagMatch", true).put("addressSection", addressRows)
                    .put("weeklyAndOvernightHoursVerified", !fixture.archived));
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        }
    }
}
