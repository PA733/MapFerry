package com.ypemc.mapferry.hook;

import android.content.Context;
import android.os.Handler;
import com.ypemc.mapferry.ipc.SearchClient;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.util.List;

public class TransportHarness {
    private static HostHooks hooks;
    private static NativeDetailTransport bridge;
    public static boolean allowed;

    public static void reset() throws Exception {
        allowed = true;
        Handler.reset();
        SearchClient.calls.clear();
        hooks = new HostHooks();
        bridge = NativeDetailTransport.install(hooks, new HostSymbols(TransportHarness.class.getClassLoader()),
                new Context(), new NativePlaceResponse(), () -> allowed);
        if (hooks.registrations != 1) throw new AssertionError("Expected one start hook");
    }
    public static void hooked(Object handle, Runnable original) {
        try { hooks.hook.invoke(new Chain(handle, original)); }
        catch (Throwable failure) { throw new AssertionError(failure); }
    }
    public static void clear() { bridge.clear(); }
}

record Chain(Object handle, Runnable original) {
    public Object getThisObject() { return handle; }
    public Object proceed() { original.run(); return null; }
}

final class HostHooks {
    interface Interceptor { Object invoke(Chain chain) throws Throwable; }
    Interceptor hook;
    int registrations;
    void add(Method target, String id, Interceptor callback) {
        if (!target.getName().equals("c") || !target.getDeclaringClass().getName().equals("atlo")) {
            throw new AssertionError("Unexpected hook " + target);
        }
        hook = callback; registrations++;
    }
}

final class NativePlaceResponse {
    Object build(String text, List<SearchClient.Result> rows, int w, int h, boolean road)
            throws ReflectiveOperationException {
        return Class.forName("crbs").getConstructor(SearchClient.Result.class).newInstance(rows.get(0));
    }
    static final class Wire extends ByteArrayOutputStream {
        void integer(int tag, int value) { if (tag != 16) throw new AssertionError(); write(value); }
        void message(int tag, Wire data) { if (tag != 1) throw new AssertionError(); writeBytes(data.toByteArray()); }
    }
}

// This fixture exercises request ownership and delivery. ART tests the real row projection.
final class NativeDetailFields {
    static void append(NativePlaceResponse.Wire row, SearchClient.Result place) {}
}
