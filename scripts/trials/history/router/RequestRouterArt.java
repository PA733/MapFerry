package com.ypemc.mapferry.hook;

import android.os.Looper;

import com.ypemc.mapferry.ipc.PlaceAliasStore;
import dalvik.system.PathClassLoader;
import com.ypemc.mapferry.core.Provider;
import org.json.JSONObject;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

public final class RequestRouterArt implements RequestRouterCases.Requests {
    private static final String POI = "fixture-router-amap";
    private final ClassLoader host;
    private final HistoryDispatchFixture history;

    private RequestRouterArt(ClassLoader host) {
        this.host = host;
        this.history = new HistoryDispatchFixture(host);
    }

    @Override public Object fromSearch(String feature) throws Exception {
        return history.currentDetailsRequest(feature);
    }

    @Override public Object fromHistory(String feature) throws Exception {
        Object record = history.nativeRecord(feature);
        Object place = record.getClass().getField("d").get(record);
        return history.buildDetailsRequest(history.reopenModel(place));
    }

    @Override public Object copies(String outer, String nested) throws Exception {
        // These deliberate disagreements are parser controls. The positive search/history
        // requests above come directly from the unmodified native constructor.
        NativePlaceResponse.Wire request = new NativePlaceResponse.Wire();
        if (outer != null) request.text(1, outer);
        if (nested != null) {
            NativePlaceResponse.Wire id = new NativePlaceResponse.Wire();
            id.text(1, nested);
            NativePlaceResponse.Wire reference = new NativePlaceResponse.Wire();
            reference.message(1, id);
            request.message(38, reference); // cfts.f presence bit 2, wire field 38 in 26.49
        }
        Class<?> proto = host.loadClass("cnrh");
        Method parse = proto.getMethod("parseFrom", proto, byte[].class);
        return parse.invoke(null, host.loadClass("cfts").getField("a").get(null), request.toByteArray());
    }

    private JSONObject capturedCopies(Object request, String expected) throws Exception {
        String root = (String) request.getClass().getField("d").get(request);
        Object reference = request.getClass().getField("f").get(request);
        Object identity = reference.getClass().getField("c").get(reference);
        String nested = (String) identity.getClass().getField("c").get(identity);
        if (!expected.equals(root) || !expected.equals(nested)) {
            throw new AssertionError("The two native request identities must equal the complete database alias");
        }
        return new JSONObject().put("cfts.d", root).put("cfts.f.c.c", nested);
    }

    public static void main(String[] args) {
        try {
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
            ClassLoader host = new PathClassLoader(args[1] + ":" + args[2], RequestRouterArt.class.getClassLoader());
            Constructor<PlaceAliasStore> ctor = PlaceAliasStore.class.getDeclaredConstructor(File.class);
            ctor.setAccessible(true);
            try (PlaceAliasStore store = ctor.newInstance(new File(args[0], "router.db"))) {
                PlaceAliasStore.Alias alias = store.getOrCreate(Provider.AMAP, POI);
                RequestRouterCases.Registry lookup = (high, low) -> {
                    PlaceAliasStore.PlaceRef place = store.resolve(high, low);
                    if (place != null && (place.provider != Provider.AMAP || !POI.equals(place.poiId))) {
                        throw new AssertionError("Wrong source or identity in the persistent registry");
                    }
                    return place;
                };
                RequestRouterArt requests = new RequestRouterArt(host);
                new RequestRouterCases(host, lookup, alias, POI).run(requests);
                String text = RequestRouterCases.text(alias.high, alias.low);
                PlaceAliasStore.PlaceRef resolved = lookup.find(alias.high, alias.low);
                JSONObject observations = new JSONObject().put("pid", android.os.Process.myPid())
                        .put("allocatedPair", text).put("resolvedProvider", resolved.provider.name())
                        .put("resolvedPoiId", resolved.poiId)
                        .put("fromSearchModel", requests.capturedCopies(requests.fromSearch(text), text))
                        .put("fromReopenedHistoryModel", requests.capturedCopies(requests.fromHistory(text), text));
                System.out.println("OBSERVED\t" + observations);
            }
            System.out.println("OK\tART");
        } catch (Throwable cause) {
            cause.printStackTrace(System.err);
            System.exit(1);
        }
    }
}
