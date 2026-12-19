package com.ypemc.mapferry.hook;

import android.os.SystemClock;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

import com.ypemc.mapferry.core.RoadTile;
import io.github.libxposed.api.XposedModule;

/** Only the partially covered local-recommendation/photo batches need a host reply.
 * Match the fetcher and request handle, and let the codec verify all returned grid identities. */
final class RecommendationReplies implements AutoCloseable {
    private record Pending(Object network, PaintTile.Recommendations batch, Set<RoadTile> eligible,
                           long expires, BooleanSupplier current) {}

    private final ConcurrentHashMap<Long, Pending> pending = new ConcurrentHashMap<>();
    private final HostHooks hooks;

    RecommendationReplies(XposedModule module, HostSymbols symbols) throws ReflectiveOperationException {
        Class<?> callback = symbols.type("bklg"), proto = symbols.type("cnrh");
        Field key = symbols.declaredField(callback, "a"), network = symbols.declaredField(callback, "b");
        key.setAccessible(true);
        network.setAccessible(true);
        Class<?> response = symbols.type("cioy");
        Object empty = response.getField("a").get(null);
        Method bytes = proto.getMethod("toByteArray"), parse = proto.getMethod("parseFrom", proto, byte[].class);
        Method receive = symbols.declaredMethod(callback, "qX", symbols.type("azyn"), Object.class);
        if (key.getType() != long.class || receive.getReturnType() != void.class
                || !network.getType().getName().equals("com.google.android.libraries.geo.mapcore.geoxp.jni.fetcher.NativeNetworkTileFetchHandler")) {
            throw new NoSuchMethodException("Unexpected tile callback");
        }
        hooks = new HostHooks(module);
        hooks.add(receive, "mixed-local-recommendations", chain -> {
            if (pending.isEmpty()) return chain.proceed();
            Object filtered = null;
            try {
                Object receiver = chain.getThisObject();
                long id = key.getLong(receiver);
                Pending request = pending.get(id);
                if (request != null && request.network == network.get(receiver) && pending.remove(id, request)
                        && SystemClock.elapsedRealtime() < request.expires && request.current.getAsBoolean()
                        && response.isInstance(chain.getArg(1))) {
                    byte[] raw = (byte[]) bytes.invoke(chain.getArg(1));
                    byte[] replacement = request.batch.filter(raw, request.eligible);
                    if (replacement != null && request.current.getAsBoolean()) filtered = parse.invoke(null, empty, replacement);
                }
            } catch (ReflectiveOperationException | java.io.IOException | RuntimeException | LinkageError ignored) {
                // Leave the whole batch untouched on an unknown shape.
            }
            if (filtered == null) return chain.proceed();
            return chain.proceed(new Object[]{chain.getArg(0), filtered});
        });
        hooks.activate();
    }

    void expect(GeoXpTiles.Call call, PaintTile.Recommendations batch, Set<RoadTile> cells, BooleanSupplier current) {
        long now = SystemClock.elapsedRealtime();
        pending.values().removeIf(p -> now >= p.expires);
        if (pending.size() < 64) {
            pending.putIfAbsent(call.id, new Pending(call.network, batch, cells, now + 15_000L, current));
        }
    }

    @Override public void close() {
        hooks.discard();
        pending.clear();
    }
}
