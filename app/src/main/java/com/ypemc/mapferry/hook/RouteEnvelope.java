package com.ypemc.mapferry.hook;

import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** One GetDirections dispatch, with the host's request, executor, decoder and cancellation group. */
final class RouteEnvelope {
    // Settings can install a new adapter before a deferred call resumes.
    private static final ThreadLocal<Object> RESUMING = new ThreadLocal<>();
    private final Class<?> wrapperType, previewType;
    private final Field callback, subscriber, body, executor, request, timing, user, label;
    private final Field availability, policy, direct, options, networkOptions, requirement;
    private final Method online, connected;
    private final Constructor<?> cancellation, future, metadata, context, timer;
    private final Method send, join, accept, reject;
    private final Object failure;

    RouteEnvelope(HostSymbols s) throws ReflectiveOperationException {
        Class<?> packet = s.type("xsi"), network = s.type("caud"), handle = s.type("azyb");
        wrapperType = s.type("xsj");
        previewType = s.type("wds");
        body = s.field(packet, "a");
        callback = s.field(packet, "c");
        subscriber = HostSymbols.finalField(wrapperType, s.type("xsh"));
        executor = s.field(network, "a");
        availability = s.field(network, "b");
        policy = HostSymbols.finalField(s.type("bgxn"), Object.class);
        direct = s.field(packet, "d");
        options = HostSymbols.finalField(packet, s.type("azyg"));
        networkOptions = HostSymbols.finalField(options.getType(), s.type("bntg"));
        requirement = s.field(networkOptions.getType(), "d");
        online = s.method(s.type("axkb"), "q");
        connected = s.method(s.type("axkb"), "r");
        send = s.declaredMethod(network, "aq", packet);
        Class<?> group = s.type("azyc"), error = s.type("azyr"), reply = s.type("azyn");
        cancellation = group.getConstructor();
        join = s.method(group, "c", handle);
        future = s.type("azqh").getConstructor(Future.class);
        Class<?> builder = s.type("cvtz");
        metadata = builder.getConstructor();
        request = s.field(builder, "c");
        timing = s.field(builder, "d");
        user = s.field(builder, "b");
        label = s.field(builder, "e");
        timer = s.type("azyy").getConstructor(s.type("bhrb"));
        context = reply.getConstructor(builder);
        accept = s.method(wrapperType, "qX", reply, Object.class);
        reject = s.method(wrapperType, "pw", reply, error);
        failure = s.field(error, "g").get(null);
        if (direct.getType() != boolean.class || requirement.getType() != int.class
                || online.getReturnType() != boolean.class || connected.getReturnType() != boolean.class
                || body.getType() != s.type("cqzl") || send.getReturnType() != handle || !handle.isAssignableFrom(group)
                || !handle.isAssignableFrom(future.getDeclaringClass()) || !callback.getType().isAssignableFrom(wrapperType)) {
            throw new NoSuchFieldException("Unexpected directions envelope");
        }
    }

    Object subscriber(Object packet) throws IllegalAccessException {
        Object wrapper = callback.get(packet);
        return wrapperType.isInstance(wrapper) ? subscriber.get(wrapper) : null;
    }

    Object body(Object packet) throws IllegalAccessException { return body.get(packet); }

    // The host checks availability in xsg and again in the RPC router. Moving
    // upstream of both checks must never convert an offline-only request.
    boolean allowed(Object network, Object packet) {
        try {
            Object access = policy.get(availability.get(network));
            if (!direct.getBoolean(packet) && !(boolean) online.invoke(access)) return false;
            int mode = requirement.getInt(networkOptions.get(options.get(packet)));
            // xsk.a sets 2 for a preview, 1 for a navigation update.
            return mode == 2 || mode == 1 && (boolean) connected.invoke(access);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    void install(HostHooks hooks, NativeRouteTransport transport) {
        hooks.add(send, "navigation-online-request", chain -> {
            Object packet = chain.getArg(0);
            if (packet == null || packet == RESUMING.get() || !transport.observesDirections()) return chain.proceed();
            Object network = chain.getThisObject();
            Consumer<Object> publication = null;
            Object handle = null;
            try {
                Object receiver = subscriber(packet);
                if (receiver != null && allowed(network, packet)) {
                    Object payload = body(packet);
                    if (previewType.isInstance(receiver)) {
                        RouteWaypointNames.Selection selected = transport.preview(network, receiver, payload);
                        if (selected != null) {
                            publication = selected.afterSend();
                            if (publication == null) handle = transport.intercept(network, packet, payload, selected);
                        }
                    } else {
                        publication = transport.sending(network, receiver, payload);
                        if (publication != null) handle = transport.intercept(network, packet, payload, null);
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                // An unrelated or unrecognized callback leaves the host operation intact.
            }
            try {
                if (handle == null) handle = chain.proceed();
                return handle;
            } finally {
                if (publication != null) publication.accept(handle);
            }
        });
    }

    final class Call {
        final Object network, packet, receiver, info, handle;
        final Executor worker;
        final CompletableFuture<Void> result = new CompletableFuture<>();

        Call(Object network, Object packet, Object payload) throws ReflectiveOperationException {
            this.network = network;
            this.packet = packet;
            worker = (Executor) executor.get(network);
            if (worker == null) throw new IllegalStateException("Missing callback executor");
            receiver = callback.get(packet);
            // The three consumers only use azyn.a (request) and azyn.e (timing).
            // No Google account, headers or RPC attempt belongs to a local response.
            Object builder = metadata.newInstance();
            request.set(builder, payload);
            user.set(builder, null);
            label.set(builder, null);
            timing.set(builder, timer.newInstance((Object) null));
            info = context.newInstance(builder);
            handle = cancellation.newInstance();
            join.invoke(handle, future.newInstance(result));
        }

        boolean success(Object response) {
            if (!result.complete(null)) return false;
            dispatch(accept, response);
            return true;
        }

        void fail(Throwable cause) {
            if (result.completeExceptionally(cause)) dispatch(reject, failure);
        }

        private void dispatch(Method callback, Object message) {
            Runnable deliver = () -> {
                try {
                    callback.invoke(receiver, info, message);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                    Log.w("MapsBridgeRoute", "Directions callback unavailable");
                }
            };
            try {
                worker.execute(deliver);
            } catch (RuntimeException rejected) {
                deliver.run();
            }
        }

        void resume() {
            if (result.isDone()) return;
            RESUMING.set(packet);
            try {
                // azyc also forwards a cancellation that raced the original send.
                Object original = send.invoke(network, packet);
                join.invoke(handle, original);
                result.complete(null);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                fail(unavailable);
            } finally {
                RESUMING.remove();
            }
        }
    }
}
