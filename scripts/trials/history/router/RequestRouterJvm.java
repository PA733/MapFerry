package com.ypemc.mapferry.hook;

import com.ypemc.mapferry.ipc.PlaceAliasStore;
import com.ypemc.mapferry.core.Provider;
import java.lang.reflect.Constructor;

/** Field-shape controls only. Original Maps bytecode and Android SQLite run in RequestRouterArt. */
public final class RequestRouterJvm implements RequestRouterCases.Requests {
    private static final String POI = "fixture-router-amap";

    private static Object instance(String name) throws ReflectiveOperationException {
        return Class.forName(name).getConstructor().newInstance();
    }

    @Override public Object copies(String outer, String nested) throws Exception {
        Object message = instance("cfts");
        int flags = 0;
        if (outer != null) {
            flags |= 1;
            message.getClass().getField("d").set(message, outer);
        }
        if (nested != null) {
            flags |= 4;
            Object reference = instance("ckxw");
            Object id = instance("ccnl");
            id.getClass().getField("b").setInt(id, 1);
            id.getClass().getField("c").set(id, nested);
            reference.getClass().getField("b").setInt(reference, 1);
            reference.getClass().getField("c").set(reference, id);
            message.getClass().getField("f").set(message, reference);
        }
        message.getClass().getField("b").setInt(message, flags);
        return message;
    }

    @Override public Object fromSearch(String feature) throws Exception { return copies(feature, feature); }
    @Override public Object fromHistory(String feature) throws Exception { return copies(feature, feature); }

    public static void main(String[] args) throws Exception {
        Constructor<PlaceAliasStore.Alias> aliasCtor = PlaceAliasStore.Alias.class.getDeclaredConstructor(long.class, long.class);
        aliasCtor.setAccessible(true);
        PlaceAliasStore.Alias alias = aliasCtor.newInstance(0xfff123456789abcdL, -1L);
        Constructor<PlaceAliasStore.PlaceRef> refCtor = PlaceAliasStore.PlaceRef.class.getDeclaredConstructor(Provider.class, String.class);
        refCtor.setAccessible(true);
        PlaceAliasStore.PlaceRef poi = refCtor.newInstance(Provider.AMAP, POI);
        new RequestRouterCases(RequestRouterJvm.class.getClassLoader(),
                (high, low) -> high == alias.high && low == alias.low ? poi : null, alias, POI).run(new RequestRouterJvm());
        System.out.println("OK\tJVM-model");
    }
}
