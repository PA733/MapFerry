package com.ypemc.mapferry.hook;

import android.util.Log;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.util.concurrent.Executor;

/** Installs the optional reroute adapter as an independent hook group. */
final class RerouteTrial {
    private RerouteTrial() {}

    static void traceDispatch(XposedModule module, HostSymbols symbols, RerouteObservation owner) {
        HostHooks trace = new HostHooks(module);
        try {
            Class<?> router = symbols.type("azqr");
            Class<?> message = symbols.type("com.google.protobuf.MessageLite");
            Class<?> setup = symbols.type("azyg"), callback = symbols.type("azyi");
            Class<?> immediateFailure = symbols.type("aerj");
            trace.add(symbols.declaredMethod(symbols.type("xsg"), "a", Object.class, callback, Executor.class),
                    "trial-online-availability", chain -> {
                        Object result = chain.proceed();
                        owner.observeDispatch(immediateFailure.isInstance(result)
                                ? "availability-denied" : "availability-forwarded", chain.getArg(0));
                        return result;
                    });
            trace.add(symbols.declaredMethod(symbols.type("axmj"), "a", Object.class, callback, Executor.class),
                    "trial-online-client", chain -> {
                        owner.observeDispatch("client", chain.getArg(0));
                        return chain.proceed();
                    });
            trace.add(symbols.declaredMethod(router, "a", message, setup, callback, Executor.class),
                    "trial-online-router", chain -> {
                        owner.observeDispatch("router", chain.getArg(0));
                        return chain.proceed();
                    });
            trace.add(symbols.declaredMethod(router, "b", message, symbols.type("azxv"), setup, callback,
                    Executor.class, symbols.type("azyy")), "trial-online-prepare", chain -> {
                        owner.observeDispatch("prepare", chain.getArg(0));
                        return chain.proceed();
                    });
            Class<?> call = symbols.type("azql");
            Field packet = symbols.declaredField(call, "d");
            packet.setAccessible(true);
            trace.add(symbols.declaredMethod(call, "a", Object.class), "trial-online-attempt", chain -> {
                owner.observeDispatch("attempt", packet.get(chain.getThisObject()));
                return chain.proceed();
            });
            trace.activate();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            trace.discard();
            Log.w("MapsBridgeNavTrial", "reroute-dispatch-observation-unavailable");
        }
    }
}
