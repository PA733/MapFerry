package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.ypemc.mapferry.ipc.SearchClient;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

/** 26.49 diagnostic overlay only. Original hook arguments, replies and exceptions pass through unchanged. */
final class HistoryProbe {
    private static final String TAG = "MapsHistoryProbe";
    private static final String PREFIX = "mb-history-probe.";
    private static final String TOWER = "0x3402ff718c5ff213:0x881f42b46d6c3c0f";
    private static final long TTL = 120000;
    private static volatile HistoryProbe instance;
    private final File directory;
    private final ClassLoader loader;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Field> fields = new HashMap<>();
    private final Method feature, format, parse, valid, point, row;
    private final ThreadLocal<Window> clicked = new ThreadLocal<>();
    private final ThreadLocal<Window> startingDetails = new ThreadLocal<>();
    private FileObserver observer;
    private volatile Window active;

    private static final class Window {
        final String nonce, phase, target;
        final long expires;
        final IdentityHashMap<Object, Boolean> fetchers = new IdentityHashMap<>();
        final IdentityHashMap<Object, Boolean> requests = new IdentityHashMap<>();
        final Map<String, Integer> counts = new HashMap<>();
        String expected;

        Window(String nonce, String phase, String target, long remaining) {
            this.nonce = nonce;
            this.phase = phase;
            this.target = target;
            expires = SystemClock.uptimeMillis() + remaining;
        }
        synchronized void hit(String role, String evidence) {
            String label = role + " " + evidence;
            int count = counts.getOrDefault(label, 0) + 1;
            counts.put(label, count);
            if (count == 1 || count % 16 == 0) {
                Log.i(TAG, "phase=" + phase + " target=" + target + " role=" + role + " count=" + count + " " + evidence);
            }
        }
    }

    static void install(HostHooks hooks, HostSymbols symbols, Activity owner) throws ReflectiveOperationException {
        if (instance != null || !symbols.isReferenceBuild()) return;
        HistoryProbe probe = new HistoryProbe(owner);
        probe.bind(hooks);
        probe.observe();
        instance = probe;
        Log.i(TAG, "ready=true");
    }

    /** Only the exact pre-verified public tower may receive its Google identity in a select window. */
    static String verifiedFeature(String keyword, SearchClient.Result p) {
        HistoryProbe probe = instance;
        if (probe == null) return null;
        Window w = probe.current();
        if (w == null || !"select".equals(w.phase) || !"tower".equals(w.target)
                || !("广州塔".equals(keyword) || "广州塔景区".equals(keyword))
                || !("广州塔".equals(p.name) || "广州塔景区".equals(p.name))) return null;
        synchronized (w) {
            if (w.expected == null) return null;
            double dy = (p.latitude - 23.10889) * 111320;
            double dx = (p.longitude - 113.31889) * 111320 * Math.cos(Math.toRadians(p.latitude));
            if (!(dx * dx + dy * dy <= 200 * 200)) {
                w.hit("projection", "nearby=false");
                return null;
            }
            w.hit("projection", "nearby=true");
            return w.expected;
        }
    }

    private HistoryProbe(Activity owner) throws ReflectiveOperationException {
        directory = owner.getNoBackupFilesDir();
        loader = owner.getClassLoader();
        feature = method("ooi", "t");
        point = method("ooi", "u");
        row = method("ooi", "ay");
        format = method("bkal", "m");
        parse = method("bkal", "f", "java.lang.String");
        valid = method("bkal", "s", "bkal");
        String[] members = {"ooi.M","ooi.N","cqyu.l","atbj.b","bkas.a","bkas.b","cjyz.c","cjyz.d",
                "cjza.c","cjza.d","cjza.f","atlq.a","atlo.m","cfts.d","cfts.f","ckxw.c","ccnl.c","ccnl.g",
                "asss.a","ayej.c","ayej.d","aste.q"};
        for (String m : members) {
            String[] parts = m.split("\\.");
            Field f = loader.loadClass(parts[0]).getDeclaredField(parts[1]);
            f.setAccessible(true);
            fields.put(m, f);
        }
    }

    private Method method(String owner, String name, String... parameters) throws ReflectiveOperationException {
        Class<?>[] types = new Class<?>[parameters.length];
        for (int i = 0; i < types.length; i++) {
            types[i] = "int".equals(parameters[i]) ? int.class : "boolean".equals(parameters[i]) ? boolean.class : loader.loadClass(parameters[i]);
        }
        Method m = loader.loadClass(owner).getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m;
    }

    private Object get(String key, Object obj) throws IllegalAccessException {
        return obj == null ? null : fields.get(key).get(obj);
    }

    private static boolean publicName(Window w, Object title) {
        if (!(title instanceof String)) return false;
        String text = ((String)title).replace('（','(').replace('）',')').trim();
        switch (w.target) {
            case "tower": return text.equals("广州塔") || text.equalsIgnoreCase("Canton Tower")
                    || text.equals("广州塔景区") || text.equals("广州新电视塔") || text.equalsIgnoreCase("Guangzhou New Television Tower");
            case "place-a": return text.equals(ProbeTitles.A);
            case "place-b": return text.equals(ProbeTitles.B);
            default: return false;
        }
    }

    private static boolean towerArea(double lat, double lon) {
        return lat >= 23.102 && lat <= 23.112 && lon >= 113.315 && lon <= 113.329;
    }

    private String fid(Object id) throws ReflectiveOperationException {
        if (id == null || !(boolean)valid.invoke(null, id)) return null;
        return (String)format.invoke(id);
    }

    private String fidText(Object text) throws ReflectiveOperationException {
        return text instanceof String ? fid(parse.invoke(null, text)) : null;
    }

    private boolean namedModel(Window w, Object model) throws ReflectiveOperationException {
        return model != null && (publicName(w, get("ooi.M", model)) || publicName(w, get("ooi.N", model))
                || publicName(w, get("cqyu.l", row.invoke(model))));
    }

    private static String match(Window w, String id) {
        synchronized (w) {
            return "valid=" + (id != null) + " armed=" + (w.expected != null)
                    + " same=" + (id != null && id.equals(w.expected));
        }
    }

    private void model(Window w, String role, Object m) throws ReflectiveOperationException {
        w.hit(role, match(w, fid(feature.invoke(m))));
    }

    private void detail(Window w, String role, Object req) throws ReflectiveOperationException {
        String d = fidText(get("cfts.d", req));
        Object ref = get("ckxw.c", get("cfts.f", req));
        String nested = fidText(get("ccnl.c", ref));
        Object coordinate = get("ccnl.g", ref);
        w.hit(role, match(w, d) + " nestedValid=" + (nested != null)
                + " nestedSame=" + (nested != null && nested.equals(w.expected))
                + " coordinateRef=" + (coordinate instanceof String && !((String)coordinate).isEmpty()));
    }

    private interface Read { void run(Window w) throws Exception; }

    private void safely(Window w, Read read) {
        if (w == null || w != current()) return;
        try { read.run(w); }
        catch (Exception | LinkageError fault) { w.hit("observationFault", "type=" + fault.getClass().getSimpleName()); }
    }

    private Object held(Object holder) throws IllegalAccessException {
        if (holder == null) return null;
        synchronized (holder) { return Boolean.TRUE.equals(get("ayej.d",holder)) ? get("ayej.c",holder) : null; }
    }

    private boolean target(Window w, Object model) throws ReflectiveOperationException {
        if (model == null) return false;
        return namedModel(w,model) || (w.expected != null && w.expected.equals(fid(feature.invoke(model))));
    }

    private void bind(HostHooks hooks) throws ReflectiveOperationException {
        hooks.add(method("awgb","m","ooi","aste"), "observe-selected-list-row", chain -> {
            safely(current(), w -> {
                Object m = chain.getArg(0);
                if (target(w, m)) model(w, "selectedRow", m);
            });
            return chain.proceed();
        });
        hooks.add(method("bbiw","i","ooi","int"), "observe-history-place-writer", chain -> {
            safely(current(), w -> {
                Object m = chain.getArg(0);
                if (target(w,m)) model(w, "placeWriter", m);
            });
            return chain.proceed();
        });
        for (String owner : new String[]{"ayth", "aytg"}) {
            hooks.add(method(owner,"g","cjyz"), "observe-place-history-" + owner, chain -> {
                safely(current(), w -> {
                    Object u = chain.getArg(0);
                    if (((Integer)get("cjyz.c", u)) == 4) {
                        Object p = get("cjyz.d", u);
                        if (publicName(w,get("cjza.c", p)) || publicName(w,get("cjza.d", p))) {
                            w.hit("record-" + owner, match(w, fidText(get("cjza.f", p))));
                        }
                    }
                });
                return chain.proceed();
            });
        }
        hooks.add(method("ayqz","b","cjza","bdor","bykh"), "observe-place-history-click", chain -> {
            Window w = current();
            Window previous = clicked.get();
            try {
                clicked.remove();
                safely(w, phase -> {
                    Object p = chain.getArg(0);
                    if (publicName(phase,get("cjza.c",p)) || publicName(phase,get("cjza.d",p))) {
                        clicked.set(phase);
                        phase.hit("placeHistoryClick", match(phase,fidText(get("cjza.f",p))));
                    }
                });
                return chain.proceed();
            } finally { if (previous == null) clicked.remove(); else clicked.set(previous); }
        });
        hooks.add(method("aste","b","ooi"), "observe-reconstructed-card", chain -> {
            safely(clicked.get(), w -> model(w, "historyCardModel", chain.getArg(0)));
            return chain.proceed();
        });
        hooks.add(method("asmz","q","aste","boolean","oad","boolean"), "observe-card-display", chain -> {
            safely(current(), w -> {
                Object m = held(get("aste.q",chain.getArg(0)));
                if (m != null && (clicked.get() == w || target(w,m))) model(w, "cardDisplay", m);
            });
            return chain.proceed();
        });
        hooks.add(method("asyb","f","asss"), "observe-detail-ingress", chain -> {
            safely(current(), w -> {
                Object m = held(get("asss.a",chain.getArg(0)));
                if (target(w,m)) model(w, "detailsIngress",m);
            });
            return chain.proceed();
        });
        hooks.add(method("asyb","l","ooi","cazu","asto","asss","boolean"), "observe-built-detail-request", chain -> {
            Window w = current();
            Object result = chain.proceed();
            safely(w, phase -> {
                if (result != null && target(phase,chain.getArg(0))) {
                    Object r = get("atlq.a",result);
                    synchronized (phase) {
                        if (r != null && phase.fetchers.size() < 24) {
                            phase.fetchers.put(result,Boolean.TRUE);
                            phase.requests.put(r,Boolean.TRUE);
                        }
                    }
                    detail(phase,"builtDetailRequest",r);
                }
            });
            return result;
        });
        hooks.add(method("atlo","c"), "observe-detail-start", chain -> {
            Window w = current(), previous = startingDetails.get();
            try {
                startingDetails.remove();
                safely(w, phase -> {
                    Object r = get("atlo.m",chain.getThisObject());
                    synchronized (phase) { if (!phase.requests.containsKey(r)) return; }
                    startingDetails.set(phase);
                    detail(phase,"detailStart",r);
                });
                return chain.proceed();
            } finally { if (previous == null) startingDetails.remove(); else startingDetails.set(previous); }
        });
        for (String pipeline : new String[]{"atll", "atlj"}) {
            hooks.add(method(pipeline,"c"), "observe-detail-leg-" + pipeline, chain -> {
                safely(startingDetails.get(), w -> w.hit("detailLeg-" + pipeline, "started=true"));
                return chain.proceed();
            });
        }
        hooks.add(method("atlq","b","cftt"), "observe-decoded-detail", chain -> {
            Window w = current();
            Object result = chain.proceed();
            safely(w, phase -> {
                synchronized (phase) { if (!phase.fetchers.containsKey(chain.getThisObject())) return; }
                if (result != null) model(phase,"decodedDetail",result);
            });
            return result;
        });
        hooks.add(method("atbj","T"), "observe-displayed-header", chain -> {
            Window w = current();
            Object result = chain.proceed();
            safely(w, phase -> {
                Object m = get("atbj.b",chain.getThisObject());
                boolean named = publicName(phase,result);
                if (m == null || !named && !target(phase,m)) return;
                String id = fid(feature.invoke(m));
                if (named && "capture".equals(phase.phase) && "tower".equals(phase.target) && id != null) {
                    Object geo = point.invoke(m);
                    boolean near = geo != null && towerArea((Double)get("bkas.a",geo),(Double)get("bkas.b",geo));
                    phase.hit("referenceHeader",match(phase,id) + " nearby=" + near);
                }
                phase.hit("header",match(phase,id) + " titleExact=" + named);
            });
            return result;
        });
    }

    private Window current() {
        Window w = active;
        return w != null && SystemClock.uptimeMillis() < w.expires ? w : null;
    }

    private void observe() {
        observer = new FileObserver(directory.getPath(), FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO | FileObserver.DELETE) {
            @Override public void onEvent(int mask,String name) {
                if ((PREFIX+"phase").equals(name)) phase();
            }
        };
        observer.startWatching();
        phase();
    }

    private synchronized void phase() {
        active=null;
        try {
            File f = new File(directory,PREFIX+"phase");
            long age=System.currentTimeMillis()-f.lastModified();
            if (!f.isFile() || f.length()>120 || age<0 || age>=TTL) return;
            String[] p = new String(Files.readAllBytes(f.toPath()),StandardCharsets.US_ASCII).trim().split(" ");
            if (p.length!=3 || !p[0].matches("[a-f0-9]{32}") || !p[1].matches("capture|select|reopen")
                    || !p[2].matches("tower|place-a|place-b")) return;
            Window w = new Window(p[0],p[1],p[2],TTL-age);
            if (w.target.equals("tower")) w.expected = fidText(TOWER);
            active=w;
            main.postDelayed(() -> {if (active==w) active=null;},TTL-age);
            w.hit("armed","witness=" + (w.expected!=null));
        } catch (Exception | LinkageError error) { Log.w(TAG,"phase unavailable"); }
    }
}
