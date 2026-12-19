package com.ypemc.mapferry.hook;

import android.os.Build;
import android.os.Looper;
import dalvik.system.PathClassLoader;
import org.json.JSONObject;

import com.ypemc.mapferry.ipc.SearchClient;
import com.ypemc.mapferry.ipc.PlaceAliasStore;

import java.io.FileInputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Run with app_process as shell. Loads the archive only into this short-lived process. */
public final class ProjectionFixture {
    public static void main(String[] args) {
        try {
            run(args);
        } catch (Throwable failure) {
            // A plain app_process routes uncaught exceptions to logcat before killing itself.
            // Keep this fixture's error on its own terminal, since logcat can contain personal data.
            failure.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static void run(String[] args) throws Exception {
        if (args.length < 2) throw new IllegalArgumentException("Expected report.json and APK paths");
        JSONObject profile = new JSONObject(new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8));
        List<String> archives = new ArrayList<>();
        List<String> digests = new ArrayList<>();
        boolean payloadOnly = "--payload-only".equals(args[1]);
        boolean selectedPinOnly = "--selected-pin-only".equals(args[1]);
        boolean routeSuggestionsOnly = "--route-suggestions-only".equals(args[1]);
        boolean servicesOnly = "--services-only".equals(args[1]);
        for (int i = payloadOnly || selectedPinOnly || routeSuggestionsOnly || servicesOnly ? 2 : 1; i < args.length; i++) {
            archives.add(args[i]);
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            try (FileInputStream in = new FileInputStream(args[i])) {
                byte[] block = new byte[65536];
                for (int n; (n = in.read(block)) > 0;) sha.update(block, 0, n);
            }
            StringBuilder hex = new StringBuilder(64);
            for (byte b : sha.digest()) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            digests.add(hex.toString());
        }
        List<String> expected = new ArrayList<>();
        if (profile.has("apkSha256")) {
            org.json.JSONArray hashes = profile.getJSONArray("apkSha256");
            for (int i = 0; i < hashes.length(); i++) expected.add(hashes.getString(i));
        } else {
            org.json.JSONArray entries = profile.getJSONObject("target").getJSONArray("apks");
            for (int i = 0; i < entries.length(); i++) expected.add(entries.getJSONObject(i).getString("sha256"));
        }
        Collections.sort(expected);
        Collections.sort(digests);
        if (!expected.equals(digests)) throw new IllegalArgumentException("APK set differs from static report");
        System.out.println("SDK " + Build.VERSION.SDK_INT + ", APK SHA-256 " + digests);
        ClassLoader host = new PathClassLoader(String.join(":", archives), ProjectionFixture.class.getClassLoader());
        HostSymbols symbols = new HostSymbols(host, profile);
        if (servicesOnly) {
            ServiceProjection.verify(symbols, archives);
            return;
        }
        if (routeSuggestionsOnly) {
            verifyRouteSuggestions(symbols);
            return;
        }
        if (selectedPinOnly) {
            bindSelectedPin(symbols);
            System.out.println("PASS selected placemark adapter bound to the supplied APK");
            return;
        }
        if (payloadOnly) {
            inspectPayload(symbols);
            return;
        }
        verifyPublication(host, symbols);
        Class<?> encoder = symbols.type("cndb");
        System.out.println("Coordinate encoder has (double,double,int)=" + constructorExists(encoder, double.class, double.class, int.class)
                + ", (double,double)=" + constructorExists(encoder, double.class, double.class));
        SearchClient.Result sample = new SearchClient.Result("fixture", "广州塔", "阅江西路", 23.106, 113.325, Double.NaN);
        HostProjectionCheck.verifySuggestions(symbols, sample);
        System.out.println("PASS independent native suggestion text, display title, icon and search modes");
        verify(host, profile);
        System.out.println("PASS native response row, title, address, latitude/longitude and end-of-list");
        bindAdapters(symbols);
        System.out.println("PASS query, suggestion, pin renderer, map coordinate, pin selection adapters constructed");
        verifyCard(symbols);
        System.out.println("PASS decoded place model exposes the expected sheet title and toolbar title");
        // Deliberately bind the title reader to the *address* field, keeping the same APK and types.
        JSONObject wrong = new JSONObject(profile.toString());
        JSONObject fields = wrong.getJSONObject("fields");
        fields.put("cqyu#l", fields.getString("cqyu#s"));
        try {
            verify(host, wrong);
        } catch (ReflectiveOperationException expectedFailure) {
            System.out.println("PASS incompatible row title mapping rejected");
            return;
        }
        throw new AssertionError("Incompatible row mapping passed the runtime preflight");
    }

    private static boolean constructorExists(Class<?> type, Class<?>... parameters) {
        try {
            type.getDeclaredConstructor(parameters);
            return true;
        } catch (NoSuchMethodException missing) {
            return false;
        }
    }

    /** Decode each rendered row with the same waypoint factory used by the native picker. */
    // A shell process has no initialized Maps Application. Instantiate only
    // the host's capture, and exercise the ordinary lookup without a lifecycle.
    private static void verifyPublication(ClassLoader loader, HostSymbols s) throws Exception {
        String details = s.type("atlo").getName();
        if (!"atlo".equals(details) && !"atiz".equals(details) && !"astl".equals(details)) return;
        boolean reference = "atlo".equals(details);
        boolean current = "astl".equals(details);
        MapsApplication publication = current ? MapsApplication.MAPS_26_51
                : reference ? MapsApplication.MAPS_26_49 : MapsApplication.MAPS_26_48;
        Class<?> app = loader.loadClass("com.google.android.apps.gmm.base.app.GoogleMapsApplication");
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        Field instance = unsafe.getDeclaredField("theUnsafe");
        instance.setAccessible(true);
        Object application = unsafe.getMethod("allocateInstance", Class.class).invoke(instance.get(null), app);
        Class<?> capture = loader.loadClass(current ? "pbj" : reference ? "oyd" : "oxt");
        Constructor<?> constructor = capture.getDeclaredConstructor(loader.loadClass(current ? "nex" : reference ? "ncm" : "ncd"));
        constructor.setAccessible(true);
        Object holder = constructor.newInstance(application);
        Class<?> publisher = loader.loadClass(current ? "bekd" : reference ? "bfny" : "bflm");
        @SuppressWarnings("unchecked")
        var slot = (java.util.concurrent.atomic.AtomicReference<Object>) publisher.getField("a").get(null);
        if (!slot.compareAndSet(null, holder)) throw new AssertionError("Expected an empty fixture publisher");
        try {
            if (publication.published(loader) != application) throw new AssertionError("Wrong Application");
        } finally {
            slot.compareAndSet(holder, null);
        }
        System.out.println("PASS process application capture read without platform lookup");
    }

    private static void verifyRouteSuggestions(HostSymbols symbols) throws ReflectiveOperationException {
        Class<?> payloadType = symbols.type("crbw");
        String waypointClass = switch (payloadType.getName()) {
            case "crbw" -> "yjm"; // 26.49
            case "cqzh" -> "yia"; // 26.48
            case "cpsl" -> "ycr"; // 26.51
            default -> throw new AssertionError("Unverified waypoint factory for " + payloadType.getName());
        };
        Class<?> waypoint = payloadType.getClassLoader().loadClass(waypointClass);
        Method decode = waypoint.getMethod("ycr".equals(waypointClass) ? "Y" : "Z", payloadType, android.content.Context.class);
        Method title = waypoint.getMethod("C");
        Method point = waypoint.getMethod("m");
        Field latitude = point.getReturnType().getField("a"), longitude = point.getReturnType().getField("b");
        List<SearchClient.Result> samples = Arrays.asList(
                new SearchClient.Result("fixture-a", "广州塔（甲入口）", "阅江西路", 23.106, 113.325, Double.NaN),
                new SearchClient.Result("fixture-b", "广州塔（乙入口）", "阅江西路", 23.108, 113.328, Double.NaN));
        NativeSuggestionsModel suggestions = new NativeSuggestionsModel(symbols);
        Field detailField = HostSymbols.mutableField(payloadType, symbols.type("cfts"));
        Field anchor = HostSymbols.mutableField(detailField.getType(), symbols.type("cefu"));
        Object home = suggestions.build(false, samples);
        List<Object> owned = new ArrayList<>();
        suggestions.coordinatePoints(home, samples, owned::add);
        List<?> homeRows = suggestions.candidates(home);
        for (int i = 0; i < samples.size(); i++) {
            Object detail = detailField.get(homeRows.get(i)), location = anchor.get(detail);
            if (location == null || location != owned.get(i) || !samples.get(i).name.equals(detail.getClass().getField("g").get(detail))
                    || location.getClass().getField("c").getDouble(location) != samples.get(i).longitude
                    || location.getClass().getField("d").getDouble(location) != samples.get(i).latitude) {
                throw new AssertionError("Unidentified home row lost its native title or coordinate");
            }
        }
        System.out.println("PASS both coordinate-only home rows retain title and WGS84 anchor");
        Constructor<PlaceAliasStore.Alias> alias = PlaceAliasStore.Alias.class.getDeclaredConstructor(long.class, long.class);
        alias.setAccessible(true);
        Constructor<SearchClient.Result> row = SearchClient.Result.class.getDeclaredConstructor(String.class, String.class,
                String.class, double.class, double.class, double.class, PlaceAliasStore.Alias.class);
        row.setAccessible(true);
        List<SearchClient.Result> identified = new ArrayList<>();
        for (SearchClient.Result item : samples) {
            identified.add(row.newInstance(item.id, item.name, item.address, item.latitude, item.longitude, Double.NaN,
                    alias.newInstance(0xfff123456789abcdL, -1L - identified.size())));
        }
        verifyIdentifiedPlaces(symbols, identified);
        List<?> encoded = suggestions.candidates(suggestions.build(false, identified));
        for (int i = 0; i < identified.size(); i++) {
            Object payload = encoded.get(i), detail = detailField.get(payload), location = anchor.get(detail);
            SearchClient.Result item = identified.get(i);
            String id = NativePlaceResponse.featureId(item.alias);
            Object ref = detail.getClass().getField("f").get(detail);
            Object keys = ref.getClass().getField("c").get(ref);
            if ((payloadType.getField("b").getInt(payload) & 32) == 0
                    || !id.equals(detail.getClass().getField("d").get(detail)) || !id.equals(keys.getClass().getField("c").get(keys))
                    || !item.name.equals(detail.getClass().getField("g").get(detail))
                    || location == null || location.getClass().getField("c").getDouble(location) != item.longitude
                    || location.getClass().getField("d").getDouble(location) != item.latitude) {
                throw new AssertionError("Home template lost its native feature reference or WGS84 anchor");
            }
        }
        System.out.println("PASS full home response contains matching root and nested IDs in both templates");
        for (String mode : Arrays.asList("START_LOCATION", "END_LOCATION")) {
            Enum<?> source = (Enum<?>) symbols.enumValue("aypz", mode);
            Object response = suggestions.build(NativeSuggestionsModel.isRouteEndpoint(source), samples);
            List<?> rows = suggestions.candidates(response);
            if (rows.size() != samples.size()) throw new AssertionError(mode + " candidate count");
            for (int i = 0; i < rows.size(); i++) {
                Object parsed = decode.invoke(null, rows.get(i), null);
                Object coordinates = point.invoke(parsed);
                SearchClient.Result sample = samples.get(i);
                if (!sample.name.equals(title.invoke(parsed)) || coordinates == null
                        || sample.latitude != latitude.getDouble(coordinates)
                        || sample.longitude != longitude.getDouble(coordinates)) {
                    throw new AssertionError(mode + " native waypoint has the wrong label or position for row " + i);
                }
            }
            System.out.println("PASS " + mode + " native waypoint factory retained both names and WGS84 points");
        }
    }

    private static void verifyIdentifiedPlaces(HostSymbols symbols, List<SearchClient.Result> identified)
            throws ReflectiveOperationException {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        android.content.Context context = new android.content.ContextWrapper(null) {
            @Override public android.content.Context getApplicationContext() { return this; }
        };
        NativePlaceResponse places = new NativePlaceResponse(symbols);
        Constructor<NativeDetailTransport> constructor = NativeDetailTransport.class.getDeclaredConstructor(
                HostSymbols.class, android.content.Context.class, NativePlaceResponse.class,
                java.util.function.BooleanSupplier.class);
        constructor.setAccessible(true);
        NativeDetailTransport details = constructor.newInstance(symbols, context, places,
                (java.util.function.BooleanSupplier) () -> true);
        Object result = places.build("广州塔", identified, 0, 0, false);
        List<?> rows = (List<?>) symbols.field(symbols.type("crbs"), "d").get(result);
        Class<?> place = symbols.type("ooi");
        Method decode = symbols.declaredMethod(symbols.type("awms"), "ao", symbols.type("cqyu"),
                String.class, symbols.type("ckas"));
        decode.setAccessible(true);
        Method build = symbols.method(symbols.type("ool"), "a");
        Method feature = symbols.method(place, "t");
        Class<?> pair = symbols.type("bkal");
        Set<Object> keys = new HashSet<>();
        for (int i = 0; i < identified.size(); i++) {
            SearchClient.Result item = identified.get(i);
            Object model = build.invoke(decode.invoke(null, rows.get(i), "", null));
            Object key = feature.invoke(model);
            if (key == null || !keys.add(key) || symbols.field(pair, "b").getLong(key) != item.alias.high
                    || symbols.field(pair, "c").getLong(key) != item.alias.low) {
                throw new AssertionError("Lost distinct native place identity");
            }
            // Production preflight reads the ID, both titles, address and WGS84 point back from the model.
            details.detailResponse(item);
        }
        System.out.println("PASS distinct place IDs, detail titles, addresses and WGS84 coordinates");
    }

    private static void bindAdapters(HostSymbols symbols) throws ReflectiveOperationException {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        // Constructors bind methods, fields, enum constants and renderer metadata. They register no hooks.
        construct(NativeQueryExecution.class, symbols, NativeQueryExecution.Delegate.class);
        construct(NativeSuggestions.class, symbols, NativeSuggestions.Delegate.class);
        construct(NativeResultPins.class, symbols, null);
        bindSelectedPin(symbols);
        construct(NativeMapCoordinates.class, symbols, java.util.function.Consumer.class);
    }

    private static void bindSelectedPin(HostSymbols symbols) throws ReflectiveOperationException {
        Constructor<NativeSelectedPin> selected = NativeSelectedPin.class.getDeclaredConstructor(
                HostSymbols.class, NativeResultPins.class, NativeMapCoordinates.class);
        selected.setAccessible(true);
        selected.newInstance(symbols, null, null);
    }

    private static Object construct(Class<?> type, HostSymbols symbols, Class<?> delegateType) throws ReflectiveOperationException {
        Class<?>[] types = delegateType == null ? new Class<?>[]{HostSymbols.class} : new Class<?>[]{HostSymbols.class, delegateType};
        Constructor<?> constructor = type.getDeclaredConstructor(types);
        constructor.setAccessible(true);
        return constructor.newInstance(delegateType == null ? new Object[]{symbols} : new Object[]{symbols, null});
    }

    private static void verifyCard(HostSymbols symbols) throws ReflectiveOperationException {
        SearchClient.Result place = new SearchClient.Result("fixture", "广州塔（测试入口）", "阅江西路", 23.106, 113.325, Double.NaN);
        Object response = new NativePlaceResponse(symbols).build("广州塔", Collections.singletonList(place), 0, 0, false);
        Object row = ((List<?>) symbols.field(symbols.type("crbs"), "d").get(response)).get(0);
        Class<?> rowType = symbols.type("cqyu"), builderType = symbols.type("ool"), placeType = symbols.type("ooi");
        Method decode = symbols.declaredMethod(symbols.type("awms"), "ao", rowType, String.class, symbols.type("ckas"));
        decode.setAccessible(true);
        Object builder = decode.invoke(null, row, "", null);
        String nativeTitle = (String) symbols.field(rowType, "l").get(row);
        symbols.field(builderType, "w").set(builder, nativeTitle);
        symbols.field(builderType, "x").set(builder, nativeTitle);
        Object model = placeBuilderMethod(builderType, placeType).invoke(builder);
        if (!place.name.equals(symbols.method(placeType, "aQ").invoke(model))
                || !place.name.equals(symbols.method(placeType, "bq", boolean.class).invoke(model, true))) {
            throw new AssertionError("Place card model returned the wrong title");
        }
    }

    private static Method placeBuilderMethod(Class<?> builderType, Class<?> placeType) throws NoSuchMethodException {
        Method build = null;
        for (Method method : builderType.getDeclaredMethods()) {
            if (!Modifier.isStatic(method.getModifiers()) && method.getReturnType() == placeType && method.getParameterCount() == 0) {
                if (build != null) throw new NoSuchMethodException("Ambiguous place builder");
                build = method;
            }
        }
        if (build == null) throw new NoSuchMethodException("Missing place builder");
        return build;
    }

    /** Exercise the unmodified row decoder and marker ID getter. No setters or hooks run here. */
    private static void inspectPayload(HostSymbols symbols) throws Exception {
        List<SearchClient.Result> places = Arrays.asList(
                new SearchClient.Result("fixture-a", "广州塔（甲入口）", "阅江西路", 23.106, 113.325, Double.NaN),
                new SearchClient.Result("fixture-b", "广州塔（乙入口）", "阅江西路", 23.108, 113.328, Double.NaN));
        Object response = new NativePlaceResponse(symbols).build("广州塔", places, 0, 0, false);
        List<?> rows = (List<?>) symbols.field(symbols.type("crbs"), "d").get(response);
        if (rows.size() != places.size()) throw new AssertionError("Unexpected row count");
        Class<?> rowType = symbols.type("cqyu"), placeType = symbols.type("ooi"), markerRow = symbols.type("awnm");
        Method decode = symbols.declaredMethod(symbols.type("awms"), "ao", rowType, String.class, symbols.type("ckas"));
        decode.setAccessible(true);
        Method build = placeBuilderMethod(symbols.type("ool"), placeType);
        Constructor<?> marker = markerRow.getConstructor(placeType);
        // awnm's no-arg feature getter returns the two-long ID used by the native result layer.
        Method feature = null;
        List<Field> halves = new ArrayList<>();
        for (Method candidate : markerRow.getDeclaredMethods()) {
            if (Modifier.isStatic(candidate.getModifiers()) || candidate.getParameterCount() != 0) continue;
            List<Field> fields = new ArrayList<>();
            for (Field field : candidate.getReturnType().getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())) fields.add(field);
            }
            if (fields.size() == 2 && fields.get(0).getType() == long.class && fields.get(1).getType() == long.class) {
                if (feature != null) throw new NoSuchMethodException("Ambiguous marker feature ID");
                feature = candidate;
                halves = fields;
            }
        }
        if (feature == null) throw new NoSuchMethodException("Missing marker feature ID");
        int names = 0, sheet = 0, toolbar = 0, coordinateTitles = 0, zeroPairs = 0;
        Set<Object> ids = new HashSet<>();
        for (int i = 0; i < rows.size(); i++) {
            Object row = rows.get(i);
            String expected = places.get(i).name;
            Object model = build.invoke(decode.invoke(null, row, "", null));
            if (expected.equals(symbols.field(rowType, "l").get(row))) names++;
            if (expected.equals(symbols.method(placeType, "aQ").invoke(model))) sheet++;
            String caption = (String) symbols.method(placeType, "bq", boolean.class).invoke(model, true);
            if (expected.equals(caption)) toolbar++;
            if (String.format(java.util.Locale.US, "%.6f,%.6f", places.get(i).latitude, places.get(i).longitude)
                    .equals(caption)) coordinateTitles++;
            Object id = feature.invoke(marker.newInstance(model));
            ids.add(id);
            if (halves.get(0).getLong(id) == 0 && halves.get(1).getLong(id) == 0) zeroPairs++;
        }
        System.out.println(new JSONObject().put("rows", rows.size()).put("rowNamesMatch", names)
                .put("sheetGetterNamesMatch", sheet).put("toolbarGetterNamesMatch", toolbar)
                .put("toolbarGetterCoordinatesMatch", coordinateTitles)
                .put("distinctMarkerFeatureIds", ids.size()).put("zeroMarkerFeatureIds", zeroPairs));
    }

    private static void verify(ClassLoader host, JSONObject profile) throws ReflectiveOperationException, org.json.JSONException {
        HostSymbols symbols = new HostSymbols(host, profile);
        HostProjectionCheck.verify(symbols, new NativePlaceResponse(symbols));
    }
}
