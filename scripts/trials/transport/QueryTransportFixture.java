package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.app.Application;
import android.os.Handler;
import android.os.SystemClock;

import java.io.Serializable;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Real hook and scheduler, with a native manager that can replace requests during any IPC stage. */
final class QueryTransportFixture implements NativeQueryExecution.Delegate {
    static class Page { public static final Page a = new Page(); }
    static class Ref { Serializable c; }
    static class Loading { Ref ap = new Ref(); }
    static class Screen extends Activity {
        Loading top = new Loading();
        boolean failed;
        public Object Q(Page slot) {
            if (failed) throw new IllegalStateException();
            check(slot == Page.a);
            return top;
        }
    }
    interface Listener {}
    static class Sink implements Listener { final Screen i = new Screen(); }
    static class Code {}
    static class Response {}
    static class Origin {}
    static class Options { public int r = 1; }
    static class Proto {
        public String e = "广州塔";
        public Origin w = new Origin();
        byte[] bytes = KeywordRequestShapeTest.query(4988, 5, 0, 0);
        public byte[] toByteArray() { return bytes; }
    }
    static class Request implements Serializable {
        final Proto proto = new Proto();
        Listener h = new Sink();
        public Options b = new Options();
        boolean plain = true, canceled, decoderFailure;
        String text = "广州塔";
        public boolean l() { return canceled; }
        Proto d() { return proto; }
        String e() { return text; }
        boolean h() { return plain; }
        void f(Response response, Application app, Object unused) {
            if (decoderFailure) throw new IllegalStateException("decoder");
        }
    }
    interface Callback { void accept(Response response, Code code, boolean offline); }
    static class CallbackImpl implements Callback {
        final Manager manager;
        CallbackImpl(Manager manager) { this.manager = manager; }
        public void accept(Response response, Code code, boolean offline) {
            check(code == null && !offline && Thread.holdsLock(manager));
            check(!Thread.holdsLock(manager.j) && manager.j.l);
            manager.c(response, code, offline);
        }
    }
    interface Policy { boolean q(); }
    static class Handle {
        final Callback sink;
        final Policy d;
        final int G;
        Proto r;
        boolean l;
        int starts;
        Handle(Manager owner, Request request) {
            sink = owner.b;
            d = () -> {
                if (owner.brokenPolicy) throw new IllegalStateException();
                return owner.online;
            };
            G = owner.mode;
            r = request.proto;
        }
        void c() { hooks.run("standard-place-transport", this, () -> starts++); }
    }
    static class Manager {
        final Callback b = new CallbackImpl(this);
        Handle j;
        Request k;
        int mode = 1, delivered, canceled;
        boolean online = true, brokenPolicy;
        void a(Request request) { check(request == k); canceled++; k.canceled = j.l = true; }
        void c(Response response, Code code, boolean offline) {
            Request selected = k;
            j = null;
            k = null;
            selected.f(response, null, null);
            delivered++;
        }
        synchronized void e(Request request) {
            if (j != null) j.l = true;
            j = new Handle(this, request);
            k = request;
            if (k.h instanceof Sink sink) sink.i.top.ap.c = request;
            j.c();
        }
    }

    private static HostHooks hooks;
    private final Manager manager = new Manager();
    private final Request request = new Request();
    private final NativeQueryExecution bridge;
    private NativeQueryExecution.Completion result;
    private boolean foreground = true;
    private int started, cleaned, sends;
    private long deadline;
    private static int cases;

    QueryTransportFixture() throws Exception {
        cases++;
        Handler.reset();
        hooks = new HostHooks();
        ClassLoader host = new ClassLoader(getClass().getClassLoader()) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return switch (name) {
                    case "awnr" -> Manager.class;
                    case "awmp" -> Request.class;
                    case "awnt" -> Handle.class;
                    case "awfz" -> Sink.class;
                    case "awfy" -> Loading.class;
                    case "oaa" -> Page.class;
                    case "axkb" -> Policy.class;
                    case "axlv" -> Object.class;
                    case "oqy" -> Options.class;
                    case "cjbm" -> Origin.class;
                    case "cnrh", "crbo" -> Proto.class;
                    case "crbs" -> Response.class;
                    case "io.grpc.Status$Code" -> Code.class;
                    default -> super.loadClass(name);
                };
            }
        };
        bridge = NativeQueryExecution.install(hooks, new HostSymbols(host), this);
        check(hooks.methods.size() == 1 && hooks.methods.containsKey(Handle.class.getDeclaredMethod("c")));
    }

    @Override public boolean start(Activity activity, String text, long fixDeadline, NativeQueryExecution.Completion completion) {
        check(activity == ((Sink) manager.k.h).i && text.equals(manager.k.text.trim()));
        if (!foreground) return false;
        started++;
        deadline = fixDeadline;
        result = completion;
        completion.onFinished(() -> cleaned++);
        return true;
    }

    void start() { manager.e(request); Handler.advance(150); }
    void pass() { start(); check(started == 0 && manager.j.starts == 1 && manager.delivered == 0); }
    void success() {
        result.whileCurrent(() -> sends++);
        result.success(new Response());
        result.success(new Response());
        result.fallback();
        Handler.advance(16500);
        check(manager.delivered == 1 && cleaned == 1 && sends == 1 && manager.canceled == 0);
    }

    public static void main(String[] args) throws Exception {
        var f = new QueryTransportFixture();
        f.start();
        check(f.started == 1 && f.deadline == 2500 && SystemClock.uptimeMillis() == 150);
        f.success();
        f = new QueryTransportFixture();
        f.request.proto.bytes = KeywordRequestShapeTest.query(90077, 0, 89, 48834);
        f.request.text = "历史文字的显示名";
        f.start(); f.success();
        f = new QueryTransportFixture();
        f.request.proto.bytes = KeywordRequestShapeTest.query(5361, 4, 0, 0);
        f.request.b.r = 3;
        f.start(); f.success();
        f = new QueryTransportFixture(); f.manager.mode = 3; f.pass();
        f = new QueryTransportFixture(); f.manager.mode = 77; f.pass();
        f = new QueryTransportFixture(); f.manager.online = false; f.pass();
        f = new QueryTransportFixture(); f.manager.online = false; f.manager.mode = 2; f.start(); f.success();
        f = new QueryTransportFixture(); f.request.plain = false; f.pass();
        f = new QueryTransportFixture(); f.request.text = "另一个关键词"; f.pass();
        f = new QueryTransportFixture(); f.request.text = f.request.proto.e = "甲".repeat(81); f.pass();
        f = new QueryTransportFixture(); f.request.proto.w = null; f.pass();
        f = new QueryTransportFixture(); f.request.h = new Listener() {}; f.pass();
        f = new QueryTransportFixture(); f.foreground = false; f.pass();
        f = new QueryTransportFixture();
        f.manager.j = new Handle(f.manager, f.request);
        f.manager.k = f.request;
        f.manager.j.r = new Proto();
        synchronized (f.manager) { f.manager.j.c(); }
        check(f.manager.j.starts == 1 && f.started == 0);
        f.manager.j.r.w = f.request.proto.w; // Copied metadata without the original request.
        synchronized (f.manager) { f.manager.j.c(); }
        check(f.manager.j.starts == 2 && f.started == 0);
        f.manager.j.r = f.request.proto;
        f.manager.j.c(); // A second caller does not own the manager.
        check(f.manager.j.starts == 3);
        f = new QueryTransportFixture();
        f.manager.e(f.request);
        synchronized (f.manager) { f.manager.j.c(); }
        f.manager.e(new Request());
        Handler.advance(149);
        check(f.started == 0);
        Handler.advance(1);
        check(f.started == 1);
        f.success();
        f = new QueryTransportFixture();
        f.start(); f.result.fallback(); f.result.fallback(); f.result.success(new Response());
        check(f.manager.j.starts == 1 && f.manager.delivered == 0 && f.cleaned == 1);
        f = new QueryTransportFixture();
        f.start(); f.bridge.clear(); f.result.success(new Response());
        check(f.manager.canceled == 1 && f.manager.delivered == 0 && f.cleaned == 1);
        f = new QueryTransportFixture();
        f.start(); f.manager.j.l = true;
        f.result.whileCurrent(() -> { throw new AssertionError("sent after cancellation"); });
        check(f.cleaned == 1 && f.manager.canceled == 0 && f.manager.j.starts == 0);
        f = new QueryTransportFixture();
        f.start(); ((Sink) f.request.h).i.top = null;
        Handler.advance(200); f.result.success(new Response());
        check(f.cleaned == 1 && f.manager.delivered == 0 && f.manager.j.starts == 0);
        f = new QueryTransportFixture();
        f.start(); f.request.h = new Sink(); f.result.success(new Response());
        check(f.manager.j.starts == 1 && f.manager.delivered == 0);
        f = new QueryTransportFixture();
        f.start(); f.manager.online = false;
        f.result.whileCurrent(() -> { throw new AssertionError("sent after going offline"); });
        check(f.manager.j.starts == 1 && f.cleaned == 1);
        f = new QueryTransportFixture();
        f.start(); ((Sink) f.request.h).i.failed = true;
        Handler.advance(200); f.result.success(new Response());
        check(f.manager.j.starts == 1 && f.manager.delivered == 0 && f.cleaned == 1);
        f = new QueryTransportFixture();
        f.start(); f.manager.brokenPolicy = true; f.result.success(new Response());
        check(f.manager.j.starts == 1 && f.manager.delivered == 0 && f.cleaned == 1);
        f = new QueryTransportFixture();
        f.start(); f.request.decoderFailure = true; f.result.success(new Response());
        Handler.advance(300);
        check(f.started == 1 && f.manager.j.starts == 1 && f.cleaned == 1 && f.manager.delivered == 0);
        f = new QueryTransportFixture();
        f.start(); Handler.advance(17000); f.result.success(new Response());
        check(f.manager.j.starts == 1 && f.cleaned == 1 && f.manager.delivered == 0);
        f = new QueryTransportFixture();
        f.start(); NativeQueryExecution.Completion old = f.result;
        f.manager.e(new Request()); old.success(new Response()); Handler.advance(150);
        check(f.started == 2 && f.cleaned == 1 && f.manager.delivered == 0 && f.manager.j.starts == 0);
        class Renamed {
            final Sink renamed = new Sink();
            Listener mutable;
            static Listener ignored;
        }
        check(HostSymbols.finalField(Renamed.class, Listener.class).getName().equals("renamed"));
        check(HostSymbols.mutableField(Renamed.class, Listener.class).getName().equals("mutable"));
        class Ambiguous { final Sink left = new Sink(); final Listener right = new Sink(); }
        try {
            HostSymbols.finalField(Ambiguous.class, Listener.class);
            throw new AssertionError("ambiguous callback accepted");
        } catch (NoSuchFieldException expected) { }
        System.out.println("OK standard-place-transport (" + cases + ")");
    }

    private static void check(boolean ok) { if (!ok) throw new AssertionError("case " + cases); }
}

class HostHooks {
    record Chain(Object receiver, Runnable original, List<Object> arguments) {
        Object getThisObject() { return receiver; }
        Object getArg(int i) { return arguments.get(i); }
        List<Object> getArgs() { return arguments; }
        Object proceed() { original.run(); return null; }
    }
    interface Interceptor { Object apply(Chain chain); }
    interface Installer { void install(HostHooks hooks) throws ReflectiveOperationException; }
    boolean optional(String label, Installer installer) {
        try { installer.install(this); return true; }
        catch (ReflectiveOperationException unavailable) { return false; }
    }
    final Map<Method, String> methods = new HashMap<>();
    private final Map<String, Interceptor> installed = new HashMap<>();
    void add(Method target, String id, Interceptor callback) {
        if (methods.put(target, id) != null || installed.put(id, callback) != null) throw new AssertionError(id);
    }
    void run(String id, Object receiver, Runnable original, Object... args) {
        installed.get(id).apply(new Chain(receiver, original, java.util.Arrays.asList(args)));
    }
}
