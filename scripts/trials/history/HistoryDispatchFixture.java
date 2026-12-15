package com.ypemc.mapferry.hook;

import android.os.Looper;
import com.ypemc.mapferry.ipc.SearchClient;
import com.ypemc.mapferry.ipc.PlaceAliasStore;
import com.ypemc.mapferry.core.Provider;
import dalvik.system.PathClassLoader;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.file.Files;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;

/** Invoke the 26.49 history writer, serialize its actual record, and reopen through the native dispatcher. */
public final class HistoryDispatchFixture {
    private static final String NAME = "广州塔（历史测试入口）";
    private static final String ADDRESS = "阅江西路";
    // Identical raw IDs and coordinates exercise the provider part of the persisted binding.
    private static final String POI_ID = "fixture-shared-poi";
    private static final double LATITUDE = 23.106;
    private static final double LONGITUDE = 113.325;
    private static final double COORDINATE_TOLERANCE = 0.000001;
    private final ClassLoader host;

    HistoryDispatchFixture(ClassLoader host) {
        this.host = host;
    }

    private Class<?> type(String name) throws ClassNotFoundException {
        return host.loadClass(name);
    }

    private Object instance(String name) throws ReflectiveOperationException {
        return type(name).getDeclaredConstructor().newInstance();
    }
    private Object value(Object target, String field) throws ReflectiveOperationException {
        return target.getClass().getField(field).get(target);
    }
    private Object empty(String name) throws ReflectiveOperationException {
        return type(name).getField("a").get(null);
    }
    private Object invoke(Object obj, String method) throws ReflectiveOperationException {
        return obj.getClass().getMethod(method).invoke(obj);
    }
    private Object provider(Object value) throws ReflectiveOperationException {
        return Proxy.newProxyInstance(host, new Class<?>[]{type("crko")}, (p, m, args) -> {
            if (m.getName().equals("a")) return value;
            throw new AssertionError("Unexpected provider method: " + m.getName());
        });
    }
    private Object config(String proto) throws ReflectiveOperationException {
        Object obj = type("azce").getConstructor(type("crko"), type("axlv"), type("bwoq")).newInstance(null, null, null);
        Field cached = type("azce").getDeclaredField("f");
        cached.setAccessible(true);
        cached.set(obj, empty(proto));
        return obj;
    }
    private byte[] encode(Object msg) throws ReflectiveOperationException {
        return (byte[]) type("cnrh").getMethod("toByteArray").invoke(msg);
    }
    private Object parse(String name, byte[] bytes) throws ReflectiveOperationException {
        return type("cnrh").getMethod("parseFrom", type("cnrh"), byte[].class).invoke(null, empty(name), bytes);
    }

    private Object row(String name, PlaceAliasStore.Alias alias) throws ReflectiveOperationException {
        Constructor<SearchClient.Result> constructor = SearchClient.Result.class.getDeclaredConstructor(String.class,
                String.class, String.class, double.class, double.class, double.class, PlaceAliasStore.Alias.class);
        constructor.setAccessible(true);
        SearchClient.Result sample = constructor.newInstance(POI_ID, name, ADDRESS, LATITUDE, LONGITUDE, Double.NaN, alias);
        Object response = new NativePlaceResponse(new HostSymbols(host)).build(
                name, Collections.singletonList(sample), 0, 0, false);
        return ((List<?>) value(response, "d")).get(0);
    }

    // Numeric boundary and public Google-ID controls can include IDs the module never issues.
    private Object rowWithTestId(String featureText) throws ReflectiveOperationException {
        Object row = row(NAME, null);
        if (featureText == null) return row;
        NativePlaceResponse.Wire id = new NativePlaceResponse.Wire();
        id.text(1, featureText);
        NativePlaceResponse.Wire reference = new NativePlaceResponse.Wire();
        reference.message(1, id);
        NativePlaceResponse.Wire wire = new NativePlaceResponse.Wire();
        byte[] raw = encode(row);
        wire.write(raw, 0, raw.length);
        wire.message(162, reference);
        return parse("cqyu", wire.toByteArray());
    }
    private Object writer(Object cacheSink) throws ReflectiveOperationException {
        Object clock = Proxy.newProxyInstance(host, new Class<?>[]{type("bhrb")}, (p, m, args) -> {
            if (m.getName().equals("f")) {
                return type("j$.time.Instant").getMethod("ofEpochMilli", long.class).invoke(null, 1_000L);
            }
            throw new AssertionError("Unexpected clock method: " + m.getName());
        });
        return type("bbiw").getConstructor(Executor.class, type("bhrb"), type("ayth"), type("ayta"),
                type("azce"), type("azce")).newInstance((Executor) Runnable::run, clock, cacheSink, null,
                config("cqxf"), config("crdc"));
    }
    private Object model(Object row) throws ReflectiveOperationException {
        Method decode = type("awms").getDeclaredMethod("ao", type("cqyu"), String.class, type("ckas"));
        decode.setAccessible(true);
        return invoke(decode.invoke(null, row, "", null), "a");
    }
    private Object dispatcher(Object cardSink) throws ReflectiveOperationException {
        Object preference = type("bfvk").getConstructor(type("azce")).newInstance(config("cgkl"));
        Constructor<?> ctor = type("ayqz").getDeclaredConstructors()[0];
        Object[] args = new Object[ctor.getParameterCount()];
        args[2] = config("cqxf");
        args[3] = provider(preference);
        args[4] = provider(cardSink);
        return ctor.newInstance(args);
    }
    private static void require(boolean condition, String msg) {
        if (!condition) throw new AssertionError(msg);
    }
    private static String selectedName(Provider provider) {
        return provider == Provider.BAIDU ? "广州塔（百度测试入口）" : NAME;
    }

    private JSONObject write(File directory, PlaceAliasStore store, Provider provider, boolean excluded)
            throws Exception {
        String name = selectedName(provider);
        PlaceAliasStore.Alias alias = provider == null ? null : store.getOrCreate(provider, POI_ID, name);
        Object original = model(row(name, alias));
        if (excluded) {
            // Set only this synthetic negative control's native history-exclusion bit.
            type("cqyu").getField("aD").setBoolean(invoke(original, "ay"), true);
        }
        boolean exclusionFlag = (boolean) invoke(original, "cL");
        boolean exclusionType = (boolean) invoke(original, "cj");
        boolean hasLabel = !((String) invoke(original, "bA")).isEmpty();
        Object cache = instance("ayth");
        type("bbiw").getMethod("i", type("ooi"), int.class).invoke(writer(cache), original, 1);
        Object record = value(cache, "captured");
        JSONObject result = new JSONObject().put("alias", alias != null).put("historyExclusionFlag", exclusionFlag)
                .put("historyExclusionType", exclusionType).put("nonemptyHistoryLabel", hasLabel)
                .put("writerSubmitted", record != null);
        require((record != null) == (!exclusionFlag && !exclusionType && hasLabel),
                "Writer disagrees with entry guards");
        if (excluded) {
            require(record == null, "Excluded model reached cache submission");
            return result;
        }
        require(record != null && (int) value(record, "c") == 4, "Expected place-history oneof");
        Object feature = invoke(original, "t");
        String featureText = (String) invoke(feature, "m");
        require(featureText.equals(value(value(record, "d"), "f")), "Writer changed original model identity");
        require(alias == null || (alias.high == (long) value(feature, "b") && alias.low == (long) value(feature, "c")),
                "Initial native model changed allocated alias");
        Files.write(recordFile(directory, provider).toPath(), encode(record));
        return result.put("initialFeature", featureText)
                .put("initialAddressLinesMatch", Collections.singletonList(ADDRESS).equals(invoke(original, "bF")))
                .put("initialToolbarTitle", type("ooi").getMethod("bq", boolean.class).invoke(original, true));
    }

    private File recordFile(File directory, Provider provider) {
        return new File(directory, (provider == null ? "coordinate" : provider.name()) + ".pb");
    }

    Object buildDetailsRequest(Object reopened) throws Exception {
        Object seed = invoke(empty("cfts"), "createBuilder");
        Object header = instance("bdhp");
        type("bdhp").getField("seed").set(header, seed);
        // Select the production request-building constructor, as opposed to the
        // two-argument constructor for a prebuilt proto. Parameter order is APK-specific.
        Constructor<?> builder = null;
        for (Constructor<?> candidate : type("atlq").getConstructors()) {
            if (candidate.getParameterCount() == 30) builder = candidate;
        }
        require(builder != null, "No native details constructor");
        Object[] args = new Object[30];
        for (int i = 0; i < args.length; i++) {
            if (builder.getParameterTypes()[i] == boolean.class) args[i] = false;
        }
        args[0] = config("cqxf");
        args[1] = config("cqkc");
        args[2] = type("lug").getDeclaredConstructors()[0].newInstance(new Object[5]);
        Constructor<?> present = type("bwsv").getConstructor(Object.class);
        present.setAccessible(true);
        args[3] = present.newInstance(new Object[]{null});
        args[4] = header;
        args[5] = reopened;
        args[6] = type("ooi").getMethod("bq", boolean.class).invoke(reopened, true);
        args[7] = invoke(reopened, "j"); // Same model accessor used by asyb.l.
        args[9] = present.newInstance(empty("cjaf"));
        Field absent = type("bwqj").getDeclaredField("a");
        absent.setAccessible(true);
        args[15] = type("lvo").getConstructor(int.class, boolean.class, boolean.class, type("bwsl"))
                .newInstance(1, false, false, absent.get(null));
        args[24] = "";
        Object nativeRequest = value(builder.newInstance(args), "a");
        return parse("cfts", encode(nativeRequest));
    }

    Object currentDetailsRequest(String featureText) throws Exception {
        return buildDetailsRequest(model(rowWithTestId(featureText)));
    }

    JSONObject detailRequest(Object reopened) throws Exception {
        Object request = buildDetailsRequest(reopened);
        Object reference = value(request, "f");
        Object identifier = reference == null ? null : value(reference, "c");
        JSONObject detail = new JSONObject().put("cftsRootIdPresent", ((int) value(request, "b") & 1) != 0)
                .put("cftsRootId", value(request, "d"));
        detail.put("cftsNestedIdPresent", identifier != null && ((int) value(identifier, "b") & 1) != 0);
        if (identifier != null) detail.put("cftsNestedId", value(identifier, "c"));
        return detail;
    }

    Object nativeRecord(String featureText) throws Exception {
        Object original = model(rowWithTestId(featureText));
        Object cache = instance("ayth");
        type("bbiw").getMethod("i", type("ooi"), int.class).invoke(writer(cache), original, 1);
        Object record = value(cache, "captured");
        require(record != null, "Native history writer did not submit the trial record");
        return parse("cjyz", encode(record));
    }

    Object reopenModel(Object historyPlace) throws Exception {
        Object launcher = instance("asmz");
        Object event = type("bdor").getConstructor(String.class, type("bylb")).newInstance(null, null);
        type("ayqz").getMethod("b", type("cjza"), type("bdor"), type("bykh"))
                .invoke(dispatcher(launcher), historyPlace, event, null);
        Object launch = value(launcher, "captured");
        require(launch != null, "No native place-card arguments");
        return invoke(value(launch, "q"), "a");
    }

    private JSONObject reopen(File directory, PlaceAliasStore store, Provider provider) throws Exception {
        boolean withAlias = provider != null;
        String name = selectedName(provider);
        Object record = parse("cjyz", Files.readAllBytes(recordFile(directory, provider).toPath()));
        require((int) value(record, "c") == 4, "Parsed record is not a place");
        Object historyPlace = value(record, "d");
        String savedFeature = (String) value(historyPlace, "f");

        Object reopened = reopenModel(historyPlace);
        Object point = invoke(reopened, "u");
        require(point != null, "Missing location after reopen");
        double latDelta = Math.abs((double) value(point, "a") - LATITUDE);
        double lonDelta = Math.abs((double) value(point, "b") - LONGITUDE);
        require(latDelta <= COORDINATE_TOLERANCE && lonDelta <= COORDINATE_TOLERANCE, "Wrong place location");
        Object feature = invoke(reopened, "t");
        String reopenedFeature = (String) invoke(feature, "m");
        long high = (long) value(feature, "b");
        long low = (long) value(feature, "c");
        require(savedFeature.equals(reopenedFeature) && ((low != 0) == withAlias), "Card arguments changed identity");
        PlaceAliasStore.PlaceRef poi = store.resolve(high, low);
        require(withAlias ? poi != null && poi.provider == provider && POI_ID.equals(poi.poiId)
                && name.equals(poi.displayName) : poi == null, "Restored identity resolved to the wrong provider, POI or name");
        String title = (String) invoke(reopened, "aQ");
        String toolbar = (String) type("ooi").getMethod("bq", boolean.class).invoke(reopened, true);
        require(name.equals(title) && (!withAlias || name.equals(toolbar)), "Wrong title on restored place model");
        JSONObject result = new JSONObject().put("alias", withAlias).put("reparsedNativePlaceHistory", true)
                .put("nativeCardDispatch", true).put("historyFeature", savedFeature).put("cardFeature", reopenedFeature)
                .put("hasNonzeroFeature", low != 0).put("latDeltaDegrees", latDelta).put("lonDeltaDegrees", lonDelta)
                .put("sheetTitleMatches", name.equals(title)).put("toolbarTitleMatches", name.equals(toolbar))
                .put("cardSheetTitle", title).put("cardToolbarTitle", toolbar)
                .put("addressLinesPreserved", Collections.singletonList(ADDRESS).equals(invoke(reopened, "bF")));
        JSONObject detail = detailRequest(reopened);
        if (withAlias) {
            require(detail.getBoolean("cftsRootIdPresent") && detail.getBoolean("cftsNestedIdPresent")
                    && savedFeature.equals(detail.getString("cftsRootId"))
                    && savedFeature.equals(detail.getString("cftsNestedId")), "Details request changed the alias");
        } else {
            require("0x0:0x0".equals(savedFeature) && "0x0:0x0".equals(detail.getString("cftsRootId"))
                    && !detail.getBoolean("cftsNestedIdPresent"), "Unexpected coordinate-only identity");
        }
        result.put("detailRequest", detail);
        if (poi != null) result.put("resolvedProvider", poi.provider.name()).put("resolvedPoiId", poi.poiId);
        return result;
    }

    public static void main(String[] args) {
        try {
            if (args.length != 4) throw new IllegalArgumentException("Expected phase, directory, sinks JAR, and APK");
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
            File directory = new File(args[1]);
            HistoryDispatchFixture fixture = new HistoryDispatchFixture(new PathClassLoader(
                    args[2] + ":" + args[3], HistoryDispatchFixture.class.getClassLoader()));
            // The production constructor for a supplied file is package-private.
            Constructor<PlaceAliasStore> ctor = PlaceAliasStore.class.getDeclaredConstructor(File.class);
            ctor.setAccessible(true);
            JSONArray cases = new JSONArray();
            try (PlaceAliasStore store = ctor.newInstance(new File(directory, "aliases.db"))) {
                if (args[0].equals("write")) {
                    cases.put(fixture.write(directory, store, null, false));
                    cases.put(fixture.write(directory, store, Provider.AMAP, false));
                    cases.put(fixture.write(directory, store, Provider.BAIDU, false));
                    cases.put(fixture.write(directory, store, Provider.AMAP, true));
                } else if (args[0].equals("reopen")) {
                    cases.put(fixture.reopen(directory, store, null));
                    cases.put(fixture.reopen(directory, store, Provider.AMAP));
                    cases.put(fixture.reopen(directory, store, Provider.BAIDU));
                } else {
                    throw new IllegalArgumentException("Unknown phase");
                }
            }
            System.out.println(new JSONObject().put("pid", android.os.Process.myPid()).put("cases", cases));
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
            System.exit(1);
        }
    }
}
