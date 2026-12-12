package cn.mapsbridge.hook;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.Executor;

/** The GeoXP bridge is specific to the verified split APK. No native addresses are retained. */
final class GeoXpTiles {
    private static final String JNI = "com.google.android.libraries.geo.mapcore.geoxp.jni.";
    final Method create, fetch;
    private final Constructor<?> original;
    private final Field cacheConfig, handler, factory, executor, nativeOwner;
    private final Field fetchConfig, storage, path, presence, instance;
    private final Method toBuilder, copyOnWrite, build, handle, deliver, forget;

    GeoXpTiles(HostSymbols s) throws ReflectiveOperationException {
        if (!s.isReferenceBuild()) throw new ClassNotFoundException();
        Class<?> initialize = s.type("bklc");
        Class<?> network = s.type(JNI + "fetcher.NativeNetworkTileFetchHandler");
        Class<?> owner = s.type(JNI + "NativeMapFactory");
        create = s.method(initialize, "apply", Object.class);
        fetch = s.method(network, "requestTile", long.class, byte[].class, byte[].class, boolean.class);
        original = s.constructor(s.type("bklf"), network, long.class, byte[].class, byte[].class, boolean.class);
        handler = s.field(initialize, "d");
        cacheConfig = s.field(initialize, "a");
        cacheConfig.setAccessible(true);
        fetchConfig = s.field(s.type("cecm"), "c");
        storage = s.field(s.type("cecl"), "e");
        path = s.field(s.type("cecz"), "c");
        presence = s.field(s.type("cecz"), "b");
        Class<?> builder = s.type("cnqz");
        toBuilder = s.method(s.type("cnrh"), "toBuilder");
        copyOnWrite = s.method(builder, "copyOnWrite");
        instance = s.declaredField(builder, "instance");
        instance.setAccessible(true);
        build = s.method(builder, "build");
        executor = s.field(network, "e");
        factory = s.field(network, "c");
        nativeOwner = s.field(owner, "a");
        handle = s.method(s.type("bwto"), "sP");
        deliver = s.method(owner, "nativeNetworkTileFetchSuccess", long.class, long.class, byte[].class, byte[].class);
        forget = s.method(owner, "g");
        if (cacheConfig.getType() != fetchConfig.getDeclaringClass() || fetchConfig.getType() != storage.getDeclaringClass()
                || storage.getType() != path.getDeclaringClass() || handler.getType() != network
                || !Executor.class.isAssignableFrom(executor.getType()) || fetch.getReturnType() != void.class) {
            throw new NoSuchFieldException("Unexpected GeoXP contract");
        }
    }

    private Object copy(Object original, Field field, Object value) throws ReflectiveOperationException {
        Object builder = toBuilder.invoke(original);
        copyOnWrite.invoke(builder);
        Object writable = instance.get(builder);
        if (writable == original) throw new IllegalStateException();
        field.set(writable, value);
        if (field == path) presence.setInt(writable, presence.getInt(writable) & ~1);
        return build.invoke(builder);
    }

    /** Omit the online SQLite directory in this one factory. Leave offline and secure paths untouched. */
    Object isolate(Object task) throws ReflectiveOperationException {
        Object config = cacheConfig.get(task);
        Object fetcher = fetchConfig.get(config);
        Object disk = storage.get(fetcher);
        Object network = handler.get(task);
        if (network == null || disk == null) return null;
        Object isolated = copy(config, fetchConfig, copy(fetcher, storage, copy(disk, path, "")));
        Object checked = storage.get(fetchConfig.get(isolated));
        if (!"".equals(path.get(checked)) || (presence.getInt(checked) & 1) != 0) return null;
        cacheConfig.set(task, isolated);
        return cacheConfig.get(task) == isolated ? network : null;
    }

    void clearMemory(Object network) throws ReflectiveOperationException {
        Object owner = factory.get(network);
        if (owner != null) forget.invoke(owner);
    }

    final class Call {
        final Object network, owner;
        final long id;
        private final Runnable fallback;
        private final Executor worker;
        private boolean completed;

        Call(Object network, long id, byte[] body, byte[] meta, boolean trace) throws ReflectiveOperationException {
            this.network = network;
            this.id = id;
            owner = factory.get(network);
            worker = (Executor) executor.get(network);
            if (worker == null || !nativeOwner.getDeclaringClass().isInstance(owner)) throw new IllegalStateException();
            // Exactly the runnable that requestTile enqueues, retaining the host metadata and request ID.
            fallback = (Runnable) original.newInstance(network, id, body, meta, trace);
        }

        void execute(Runnable work) {
            worker.execute(work);
        }

        synchronized void restore() {
            if (completed) return;
            completed = true;
            try {
                worker.execute(fallback);
            } catch (RuntimeException stopped) {
                // A disposed map no longer owns this request.
            }
        }

        synchronized boolean send(byte[] response) throws ReflectiveOperationException {
            if (completed || factory.get(network) != owner) return false;
            long current = (Long) handle.invoke(nativeOwner.get(owner));
            if (current == 0) return false;
            deliver.invoke(null, current, id, response, null);
            completed = true;
            return true;
        }
    }
}
