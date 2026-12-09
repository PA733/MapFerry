package cn.mapsbridge.hook;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;

import cn.mapsbridge.ipc.SearchClient;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.RoutePlan;

/** Replaces the online GetDirections attempt's response future, before its RPC is sent. */
final class NativeRouteTransport {
    interface Delegate {
        boolean enabled();
        Coordinates currentMainlandFix();
        Runnable plan(List<RoutePlan.Mode> modes, Coordinates origin, Coordinates destination,
                      SearchClient.RouteListener listener);
    }

    private static final String TAG = "MapsBridgeRoute";
    private final Delegate delegate;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Attempt> pending = new HashSet<>(); // Main looper only.
    private final ThreadLocal<Object> resuming = new ThreadLocal<>();
    private volatile int generation;

    private final Class<?> requestType;
    private final Field message, network, executor;
    private final Method start, serialize, parse, listen, deliver, fail, relay;
    private final Constructor<?> future;
    private final Object defaultResponse;

    private NativeRouteTransport(HostSymbols symbols, Delegate delegate) throws ReflectiveOperationException {
        this.delegate = delegate;
        Class<?> attempt = symbols.type("azql");
        Class<?> networkType = symbols.type("azqr");
        Class<?> proto = symbols.type("cnrh");
        Class<?> listenable = symbols.type("com.google.common.util.concurrent.ListenableFuture");
        Class<?> settable = symbols.type("com.google.common.util.concurrent.SettableFuture");
        requestType = symbols.type("cqzl");
        message = symbols.declaredField(attempt, "d");
        network = symbols.declaredField(attempt, "a");
        executor = symbols.declaredField(networkType, "c");
        start = symbols.declaredMethod(attempt, "a", Object.class);
        serialize = symbols.method(proto, "toByteArray");
        parse = symbols.method(proto, "parseFrom", proto, byte[].class);
        defaultResponse = symbols.field(symbols.type("cqzm"), "a").get(null);
        future = settable.getConstructor();
        listen = listenable.getMethod("addListener", Runnable.class, Executor.class);
        deliver = settable.getMethod("m", Object.class);
        fail = settable.getMethod("n", Throwable.class);
        relay = settable.getMethod("o", listenable);
        if (start.getReturnType() != listenable || !listenable.isAssignableFrom(settable)
                || !Future.class.isAssignableFrom(listenable) || network.getType() != networkType
                || !Executor.class.isAssignableFrom(executor.getType()) || !message.getType().isAssignableFrom(requestType)
                || !proto.isAssignableFrom(requestType) || deliver.getReturnType() != boolean.class
                || fail.getReturnType() != boolean.class || relay.getReturnType() != boolean.class) {
            throw new NoSuchMethodException("Unsupported route transport");
        }
        for (Field field : new Field[]{message, network, executor}) field.setAccessible(true);
        for (Method method : new Method[]{start, deliver, fail, relay}) method.setAccessible(true);
    }

    static NativeRouteTransport install(HostHooks hooks, HostSymbols symbols, Delegate delegate)
            throws ReflectiveOperationException {
        NativeRouteTransport result = new NativeRouteTransport(symbols, delegate);
        hooks.add(result.start, "mainland-route-transport", chain -> {
            Future<?> deferred = result.intercept(chain.getThisObject(), chain.getArg(0));
            return deferred == null ? chain.proceed() : deferred;
        });
        return result;
    }

    private Future<?> intercept(Object owner, Object argument) {
        int epoch = generation;
        if (owner == resuming.get() || !delegate.enabled()) return null;
        try {
            Object payload = message.get(owner);
            if (!requestType.isInstance(payload)) return null;
            NativeRouteRequest request = NativeRouteRequest.parse((byte[]) serialize.invoke(payload));
            if (request == null) {
                trace("unsupported-request");
                return null;
            }
            Executor worker = (Executor) executor.get(network.get(owner));
            Future<?> result = (Future<?>) future.newInstance();
            Attempt job = new Attempt(owner, argument, worker, result, epoch, request);
            // The host cancels its own future chain when a mode or route changes.
            listen.invoke(result, (Runnable) () -> {
                if (result.isCancelled()) main.post(job::cancelProvider);
            }, (Executor) Runnable::run);
            return main.post(job::begin) ? result : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            trace("transport-pass");
            return null;
        }
    }

    void clear() {
        generation++;
        for (Attempt job : pending.toArray(new Attempt[0])) job.restore();
    }

    private final class Attempt implements SearchClient.RouteListener {
        final Object owner, argument;
        final Executor worker;
        final Future<?> result;
        final int epoch;
        NativeRouteRequest request;
        Runnable cancel;
        boolean closed;

        Attempt(Object owner, Object argument, Executor worker, Future<?> result, int epoch, NativeRouteRequest request) {
            this.owner = owner;
            this.argument = argument;
            this.worker = worker;
            this.result = result;
            this.epoch = epoch;
            this.request = request;
        }

        boolean current() {
            return !closed && !result.isDone() && epoch == generation && delegate.enabled();
        }

        void begin() {
            if (!current()) { restore(); return; }
            try {
                trace("route-preview selected=" + request.selectedMode() + " modes=" + request.modes
                        + " currentLocation=" + request.needsCurrentLocation());
                if (request.needsCurrentLocation()) {
                    Coordinates fix = delegate.currentMainlandFix();
                    request = request.withCurrentLocation(fix);
                    if (request == null) {
                        trace(fix == null ? "current-location-unavailable" : "current-location-mismatch");
                        restore();
                        return;
                    }
                }
                pending.add(this);
                trace("provider-request-" + request.modes);
                Runnable release = delegate.plan(request.modes, request.origin, request.destination, this);
                if (closed) {
                    if (release != null) release.run();
                } else {
                    cancel = release;
                }
            } catch (RuntimeException | LinkageError unavailable) {
                restore();
            }
        }

        @Override public void onRoutes(List<RoutePlan> plans) {
            if (!current() || plans == null) { restore(); return; }
            EnumSet<RoutePlan.Mode> available = EnumSet.noneOf(RoutePlan.Mode.class);
            for (RoutePlan plan : plans) available.add(plan.mode);
            if (Log.isLoggable(TAG, Log.DEBUG)) {
                EnumMap<RoutePlan.Mode, Integer> counts = new EnumMap<>(RoutePlan.Mode.class);
                for (RoutePlan.Mode mode : request.modes) counts.put(mode, 0);
                for (RoutePlan plan : plans) counts.put(plan.mode, counts.getOrDefault(plan.mode, 0) + 1);
                trace("route-results selected=" + request.selectedMode() + " counts=" + counts);
            }
            // A successful transit search may legitimately find no service. Keep the
            // selected tab usable and let Maps omit empty alternatives from other tabs.
            if (!available.contains(request.selectedMode()) || !request.modes.containsAll(available)) {
                trace("route-results-unusable selected=" + request.selectedMode() + " available=" + available);
                restore();
                return;
            }
            try {
                worker.execute(() -> {
                    if (result.isDone()) return;
                    try {
                        byte[] bytes = NativeRouteResponse.build(plans, request.originWaypoint, request.origin,
                                request.destinationWaypoint, request.destination, request.tabModes, request.selectedTab);
                        Object response = parse.invoke(null, defaultResponse, bytes);
                        main.post(() -> complete(response));
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                        trace("projection-unavailable");
                        main.post(this::restore);
                    }
                });
            } catch (RuntimeException rejected) {
                restore();
            }
        }

        @Override public void onUnavailable() {
            trace("provider-unavailable");
            restore();
        }

        void complete(Object response) {
            if (!current()) { restore(); return; }
            try {
                if (Boolean.TRUE.equals(deliver.invoke(result, response))) trace("provider-response-" + request.modes);
                cancelProvider();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                restore();
            }
        }

        void cancelProvider() {
            if (closed) return;
            closed = true;
            pending.remove(this);
            if (cancel != null) {
                Runnable release = cancel;
                cancel = null;
                release.run();
            }
        }

        void restore() {
            if (closed) return;
            cancelProvider();
            if (result.isDone()) return;
            try {
                worker.execute(() -> {
                    if (result.isDone()) return;
                    resuming.set(owner);
                    try {
                        // The same request, options and prepared headers stay within this host call.
                        // setFuture forwards concurrent cancellation to the resumed attempt.
                        Object original = start.invoke(owner, argument);
                        relay.invoke(result, original);
                    } catch (InvocationTargetException originalFailure) {
                        failFuture(originalFailure.getCause());
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                        failFuture(incompatible);
                    } finally {
                        resuming.remove();
                    }
                });
            } catch (RuntimeException rejected) {
                failFuture(rejected);
            }
        }

        void failFuture(Throwable cause) {
            try {
                fail.invoke(result, cause);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                result.cancel(false);
            }
        }
    }

    private static void trace(String event) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, event);
    }
}
