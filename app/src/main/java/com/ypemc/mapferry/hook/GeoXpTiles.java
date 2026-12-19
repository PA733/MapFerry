package com.ypemc.mapferry.hook;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;

/** Paint network contract shared by two verified installations. No native addresses are retained. */
final class GeoXpTiles {
    private static final String JNI = "com.google.android.libraries.geo.mapcore.geoxp.jni.";
    final Method create, fetch;
    private final Constructor<?> original;
    private final Field cacheConfig, handler, factory, executor, nativeOwner;
    private final Field fetchConfig, storage, path, presence, instance;
    private final Method toBuilder, copyOnWrite, build, handle, deliver, failure, forget;

    // NativeMapFactory uses the transport error code, not the Java enum ordinal.
    // Both mappings are checked against the installed APKs by PaintResponseArt.
    enum Failure {
        IO_ERROR(7), CANCELED(16);

        final int code;
        Failure(int code) { this.code = code; }
    }

    enum Revision {
        MAPS_26_51("bjjl", "bjjo", "ty"),
        MAPS_26_49("bklc", "bklf", "sP"),
        MAPS_26_48("bkjt", "bkjw", "td");

        final String initializer, dispatch, getHandle;
        Revision(String initializer, String dispatch, String getHandle) {
            this.initializer = initializer;
            this.dispatch = dispatch;
            this.getHandle = getHandle;
        }
    }

    GeoXpTiles(ClassLoader loader, Revision revision) throws ReflectiveOperationException {
        Class<?> initialize = loader.loadClass(revision.initializer);
        Class<?> network = loader.loadClass(JNI + "fetcher.NativeNetworkTileFetchHandler");
        Class<?> owner = loader.loadClass(JNI + "NativeMapFactory");
        create = initialize.getMethod("apply", Object.class);
        fetch = network.getMethod("requestTile", long.class, byte[].class, byte[].class, boolean.class);
        original = loader.loadClass(revision.dispatch).getConstructor(network, long.class, byte[].class, byte[].class, boolean.class);
        handler = initialize.getField("d");
        cacheConfig = initialize.getField("a");
        cacheConfig.setAccessible(true);
        // Follow the verified config graph instead of maintaining obfuscated names
        // for the individual protobuf classes, shared builder and handle interface.
        fetchConfig = cacheConfig.getType().getField("c");
        storage = fetchConfig.getType().getField("e");
        path = storage.getType().getField("c");
        presence = storage.getType().getField("b");
        Class<?> message = cacheConfig.getType().getSuperclass();
        toBuilder = message.getMethod("toBuilder");
        Class<?> builder = toBuilder.getReturnType();
        copyOnWrite = builder.getMethod("copyOnWrite");
        instance = builder.getDeclaredField("instance");
        instance.setAccessible(true);
        build = builder.getMethod("build");
        executor = network.getField("e");
        factory = network.getField("c");
        nativeOwner = owner.getField("a");
        handle = nativeOwner.getType().getMethod(revision.getHandle);
        deliver = owner.getMethod("nativeNetworkTileFetchSuccess", long.class, long.class, byte[].class, byte[].class);
        failure = owner.getDeclaredMethod("nativeNetworkTileFetchFailure", long.class, long.class, int.class,
                byte[].class, byte[].class);
        failure.setAccessible(true);
        forget = owner.getMethod("g");
        if (handler.getType() != network || !Runnable.class.isAssignableFrom(original.getDeclaringClass())
                || !Executor.class.isAssignableFrom(executor.getType()) || fetch.getReturnType() != void.class
                || !message.isAssignableFrom(fetchConfig.getType()) || !message.isAssignableFrom(storage.getType())
                || path.getType() != String.class || presence.getType() != int.class
                || build.getReturnType() != message || forget.getReturnType() != void.class
                || !Modifier.isStatic(failure.getModifiers()) || failure.getReturnType() != void.class) {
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
        Object network = handler.get(task);
        if (network == null || config == null) return null;
        Object isolated = isolatedConfig(config);
        if (isolated == null) return null;
        cacheConfig.set(task, isolated);
        return cacheConfig.get(task) == isolated ? network : null;
    }

    Object isolatedConfig(Object config) throws ReflectiveOperationException {
        Object fetcher = fetchConfig.get(config);
        if (fetcher == null) return null;
        Object disk = storage.get(fetcher);
        if (disk == null) return null;
        Object isolated = copy(config, fetchConfig, copy(fetcher, storage, copy(disk, path, "")));
        Object checked = storage.get(fetchConfig.get(isolated));
        if (!"".equals(path.get(checked)) || (presence.getInt(checked) & 1) != 0) return null;
        return isolated;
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
            // The same runnable that requestTile enqueues, retaining the host metadata and request ID.
            fallback = (Runnable) original.newInstance(network, id, body, meta, trace);
        }

        void execute(Runnable work) {
            worker.execute(work);
        }

        // A restored RPC is a successful Google tile in the same in-memory cache.
        // Complete transient OSM failures like the native network client instead.
        void unavailable(Failure reason) {
            try {
                worker.execute(() -> {
                    try {
                        report(reason);
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                        restore();
                    }
                });
            } catch (RuntimeException stopped) {
                restore();
            }
        }

        private synchronized void report(Failure reason) throws ReflectiveOperationException {
            if (completed || factory.get(network) != owner) return;
            long current = (Long) handle.invoke(nativeOwner.get(owner));
            if (current == 0) return;
            failure.invoke(null, current, id, reason.code, reason.name().getBytes(StandardCharsets.UTF_8), null);
            completed = true;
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
