package cn.mapsbridge.hook;

import android.os.Handler;
import com.google.common.util.concurrent.AbstractFuture;
import com.google.common.util.concurrent.ListenableFuture;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import cn.mapsbridge.ipc.SearchClient;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;

/** Runs the installed hook against a deterministic host network executor and real Guava futures. */
public final class RouteTransportFixture implements NativeRouteTransport.Delegate {
    public static final class HostFuture extends AbstractFuture<Object> {
        public boolean m(Object value) { return set(value); }
        public boolean n(Throwable failure) { return setException(failure); }
        public boolean o(ListenableFuture<?> original) { return setFuture(original); }
    }

    public static class Proto {
        byte[] payload;
        public byte[] toByteArray() { return payload; }
        public static Proto parseFrom(Proto prototype, byte[] bytes) {
            check(prototype == Response.a && bytes.length > 0, "decoded provider response");
            Response result = new Response();
            result.payload = bytes;
            return result;
        }
    }
    public static final class Request extends Proto {
        Request(int context, int mode) { payload = RouteRequestFixture.sampleRequest(context, mode); }
        Request(byte[] payload) { this.payload = payload; }
    }
    public static final class Response extends Proto { public static final Response a = new Response(); }
    public static final class Network {
        final ArrayDeque<Runnable> queued = new ArrayDeque<>();
        public final Executor c = queued::add;
        void drain() { while (!queued.isEmpty()) queued.remove().run(); }
    }

    public final class Call {
        public final Network a = network;
        public final Proto d;
        final Object argument = new Object();
        final HostFuture original = new HostFuture();
        int attempts;
        Call(Proto message) { d = message; }
        public ListenableFuture<?> a(Object arg) {
            check(arg == argument, "same transport argument");
            return (ListenableFuture<?>) hooks.callback.apply(new HostHooks.Chain(this, arg, () -> {
                attempts++;
                return original;
            }));
        }
    }

    private final HostHooks hooks = new HostHooks();
    private final Network network = new Network();
    private final NativeRouteTransport transport;
    private SearchClient.RouteListener callback;
    private List<RoutePlan> plans;
    private int starts, releases;
    private boolean enabled = true;

    private RouteTransportFixture() throws Exception {
        ClassLoader symbols = new ClassLoader(getClass().getClassLoader()) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return switch (name) {
                    case "azql" -> Call.class;
                    case "azqr" -> Network.class;
                    case "cqzl" -> Request.class;
                    case "cqzm" -> Response.class;
                    case "cnrh" -> Proto.class;
                    case "com.google.common.util.concurrent.SettableFuture" -> HostFuture.class;
                    default -> super.loadClass(name);
                };
            }
        };
        transport = NativeRouteTransport.install(hooks, new HostSymbols(symbols), this);
    }

    @Override public boolean enabled() { return enabled; }
    @Override public Coordinates currentMainlandFix() { throw new AssertionError("fixed-endpoint query requested GPS"); }
    @Override public Runnable plan(List<RoutePlan.Mode> modes, Coordinates start, Coordinates end, SearchClient.RouteListener listener) {
        starts++;
        callback = listener;
        plans = new ArrayList<>();
        for (var mode : modes) plans.add(plan(mode, start, end));
        return () -> releases++;
    }

    private static RoutePlan plan(RoutePlan.Mode mode, Coordinates start, Coordinates end) {
        var step = new RoutePlan.Step(mode, "继续前行 " + mode.name(), List.of(start.toGcj02(), end.toGcj02()));
        return new RoutePlan(Provider.AMAP, mode, 2000, 300, List.of(step));
    }

    private static void mainQueue() {
        // Handler is supplied by a virtual main looper at runtime, with the Android SDK at compile time.
        try { Handler.class.getMethod("advance", long.class).invoke(null, 0L); }
        catch (ReflectiveOperationException wrongHandler) { throw new AssertionError(wrongHandler); }
    }

    private static void check(boolean value, String what) {
        if (!value) throw new AssertionError(what);
    }

    private void success(int mode) throws Exception {
        Call call = new Call(new Request(2, mode));
        var result = call.a(call.argument);
        mainQueue();
        callback.onRoutes(plans);
        network.drain();
        mainQueue();
        Object value = result.get(1, TimeUnit.SECONDS);
        check(value instanceof Response && value != Response.a, "real route encoder completed the host future");
        check(starts == 1 && releases == 1 && call.attempts == 0, "single provider response");
        check(!result.cancel(false), "cancel after delivery");
    }

    private void mixed() throws Exception {
        Call call = new Call(new Request(RouteRequestFixture.sampleMixedRequest()));
        var result = call.a(call.argument);
        mainQueue();
        var modes = List.of(RoutePlan.Mode.DRIVING, RoutePlan.Mode.TRANSIT, RoutePlan.Mode.WALKING);
        check(plans.stream().map(p -> p.mode).toList().equals(modes), "requested modes in order");
        callback.onRoutes(plans);
        network.drain();
        mainQueue();
        var response = (Response) result.get(1, TimeUnit.SECONDS);
        String encoded = new String(response.payload, StandardCharsets.ISO_8859_1);
        for (var mode : modes) check(encoded.contains(mode.name()), "mixed response missing " + mode);
        check(starts == 1 && releases == 1 && call.attempts == 0, "mixed provider response completed once");
    }

    private void emptyTransit(int activeTab, boolean expectProvider) throws Exception {
        Call call = new Call(new Request(RouteRequestFixture.mixedRequest(activeTab)));
        var result = call.a(call.argument);
        mainQueue();
        callback.onRoutes(plans.stream().filter(plan -> plan.mode != RoutePlan.Mode.TRANSIT).toList());
        network.drain();
        mainQueue();
        network.drain();
        if (expectProvider) {
            var response = (Response) result.get(1, TimeUnit.SECONDS);
            String encoded = new String(response.payload, StandardCharsets.ISO_8859_1);
            check(encoded.contains("WALKING") && encoded.contains("DRIVING") && !encoded.contains("TRANSIT"),
                    "returned both available modes without fabricating a transit itinerary");
            check(starts == 1 && releases == 1 && call.attempts == 0, "delivered selected walking mode");
        } else {
            assertRestored(call, result);
        }
    }

    private void unexpectedMode() throws Exception {
        Request request = new Request(2, 0);
        Call call = new Call(request);
        var result = call.a(call.argument);
        mainQueue();
        var endpoints = NativeRouteRequest.parse(request.payload);
        plans.add(plan(RoutePlan.Mode.WALKING, endpoints.origin, endpoints.destination));
        callback.onRoutes(plans); // Driving-only request with an extraneous walking plan.
        network.drain();
        mainQueue();
        network.drain();
        assertRestored(call, result);
    }

    private void assertRestored(Call call, ListenableFuture<?> result) throws Exception {
        check(starts == 1 && releases == 1 && call.attempts == 1, "unsupported response resumes once");
        Object google = new Object();
        call.original.m(google);
        check(result.get(1, TimeUnit.SECONDS) == google, "returned the original host result");
    }

    private void restore(boolean pause, boolean cancelRelay) throws Exception {
        Call call = new Call(new Request(2, 0));
        var result = call.a(call.argument);
        mainQueue();
        if (pause) {
            callback.onRoutes(plans); // The encoder is queued but has not run.
            enabled = false;
            transport.clear();
        } else {
            callback.onUnavailable();
        }
        callback.onRoutes(plans); // Late arrival after hand-off must not replace the original response.
        network.drain();
        mainQueue();
        network.drain();
        check(call.attempts == 1 && starts == 1 && releases == 1 && !result.isDone(), "resumed exactly once");
        if (cancelRelay) {
            check(result.cancel(false) && call.original.isCancelled(), "cancel propagated after hand-off");
            mainQueue();
        } else {
            Object nativeValue = new Object();
            call.original.m(nativeValue);
            check(result.get(1, TimeUnit.SECONDS) == nativeValue, "original response was relayed");
        }
    }

    private void cancel(Proto request, boolean beforeStart) {
        Call call = new Call(request);
        var result = call.a(call.argument);
        if (!beforeStart) {
            mainQueue();
            callback.onRoutes(plans); // The provider has replied; Maps cancels before projection is delivered.
        }
        check(result.cancel(false), "cancel host result");
        mainQueue();
        network.drain();
        mainQueue();
        int expected = beforeStart ? 0 : 1;
        check(result.isCancelled() && starts == expected && releases == expected && call.attempts == 0, "cancel suppresses stale reply");
    }

    private void pass(Proto payload) {
        Call call = new Call(payload);
        check(call.a(call.argument) == call.original && call.attempts == 1, "native pass-through");
        mainQueue();
        check(starts == 0 && releases == 0, "no provider dispatch");
    }

    private void replace() throws Exception {
        Call old = new Call(new Request(2, 0));
        var oldResult = old.a(old.argument);
        mainQueue();
        var late = callback;
        var oldPlans = plans;
        oldResult.cancel(false);
        Call next = new Call(new Request(2, 2));
        var nextResult = next.a(next.argument);
        mainQueue();
        late.onRoutes(oldPlans);
        callback.onRoutes(plans);
        network.drain();
        mainQueue();
        check(oldResult.isCancelled() && nextResult.get(1, TimeUnit.SECONDS) instanceof Response,
                "new mode receives its own response");
        check(starts == 2 && releases == 2 && old.attempts == 0 && next.attempts == 0,
                "replaced query never restarted");
    }

    public static void main(String[] args) throws Exception {
        for (int mode : new int[]{0, 2, 3}) new RouteTransportFixture().success(mode);
        new RouteTransportFixture().mixed();
        new RouteTransportFixture().emptyTransit(2, true);   // Walking selected.
        new RouteTransportFixture().emptyTransit(1, false);  // Transit selected.
        new RouteTransportFixture().unexpectedMode();
        new RouteTransportFixture().restore(false, false);
        new RouteTransportFixture().restore(true, false);
        new RouteTransportFixture().restore(false, true);
        for (Proto request : List.of(new Request(2, 2), new Request(RouteRequestFixture.sampleMixedRequest()))) {
            new RouteTransportFixture().cancel(request, true);
            new RouteTransportFixture().cancel(request, false);
        }
        new RouteTransportFixture().replace();
        var bypass = new RouteTransportFixture();
        bypass.pass(new Request(12, 0)); // Navigation.
        bypass.pass(new Proto()); // Another RPC on the same transport.
        bypass.enabled = false;
        bypass.pass(new Request(2, 0)); // Route replacement disabled.
        System.out.println("OK route-transport");
    }
}

final class HostHooks {
    interface Callback { Object apply(Chain chain); }
    record Chain(Object receiver, Object argument, Supplier<Object> original) {
        Object getThisObject() { return receiver; }
        Object getArg(int index) { return argument instanceof Object[] all ? all[index] : argument; }
        Object proceed() { return original.get(); }
    }
    Callback callback, placeClick, placeCache, drivePreview;
    void add(Method target, String id, Callback installed) {
        if (id.equals("provider-drive-step-preview")) {
            if (!target.getName().equals("g") || drivePreview != null) throw new AssertionError(target);
            drivePreview = installed;
            return;
        }
        if (id.equals("place-directions-click")) { placeClick = installed; return; }
        if (id.equals("place-directions-click-preview")) { placeCache = installed; return; }
        if (!id.equals("mainland-route-transport") || callback != null
                || target.getDeclaringClass() != RouteTransportFixture.Call.class) throw new AssertionError(id);
        callback = installed;
    }
}
