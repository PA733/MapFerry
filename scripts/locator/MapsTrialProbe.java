package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedModule;

/** Added only to explicitly built trial APKs. Never writes host objects or text to disk. */
public final class MapsTrialProbe extends XposedModule {
    private static final String MAPS = "com.google.android.apps.maps";
    private static final String MAPS_ACTIVITY = "com.google.android.maps.MapsActivity";
    private String query;
    private static final String PREFIX = "mapsbridge-trial.";
    private static final String[] COUNTERS = {"faults", "executions", "keywordExecutions",
            "linkedCallbacks", "linkedRecentCallbacks", "keyboardSubmits", "recentDispatches",
            "keywordEdits", "suggestionRenders", "suggestionClicks", "callbackNoCode",
            "callbackOK", "callbackError", "consumedResponses", "nullResponses",
            "emptyRowResponses", "nonemptyRowResponses", "clickedPlaceFeature",
            "checkedPlaceFeature", "samePlaceFeature", "placeHeaderKind"};
    private static final String[] METHODS = {"edit", "render", "suggestionClick", "submit",
            "recentClick", "dispatch", "execute", "proto", "callback", "consume"};
    private static final String[] FIELDS = {"dispatcher", "activeRequest", "requestOrigin",
            "requestText", "responseRows"};
    private static final String[] CLICK_PATH = {"place_presenter_row", "place_row_payload",
            "place_payload_template", "place_template_feature"};
    private static final String[] HEADER_PATH = {"place_header_model", "place_model_feature"};

    private File dir;
    private FileObserver observer;
    private boolean attempted;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Activity resumed;
    private String lastInput = "";
    private String lastSubmit = "";
    private volatile Window window;
    private final Map<String, Field> fields = new HashMap<>();
    private Method featureParse, featureValid, featureEquals;

    private static final class Flight {
        final Object manager;
        boolean keyword, fromClick, consumed;
        Object response;
        Flight(Object manager) { this.manager = manager; }
    }

    private static final class Window {
        final String nonce, phase;
        final Map<String, Integer> counts = new HashMap<>();
        final Map<Object, Flight> flights = new IdentityHashMap<>();
        final Map<Thread, Object> dispatchers = new IdentityHashMap<>();
        Object origin, selectedFeature;
        boolean dirty = true;

        Window(String nonce, String phase) {
            this.nonce = nonce;
            this.phase = phase;
            for (String key : COUNTERS) counts.put(key, 0);
        }

        void hit(String name) {
            counts.put(name, counts.getOrDefault(name, 0) + 1);
            dirty = true;
        }
    }

    @Override public void onModuleLoaded(ModuleLoadedParam param) {
        if (!MAPS.equals(param.getProcessName())) detach();
    }

    @Override public void onPackageReady(PackageReadyParam pkg) {
        if (!pkg.isFirstPackage() || !MAPS.equals(pkg.getPackageName())) return;
        try {
            Method resume = Instrumentation.class.getMethod("callActivityOnResume", Activity.class);
            hook(resume).setId("trial-resume").intercept(chain -> {
                Activity host = (Activity) chain.getArg(0);
                if (MAPS.equals(host.getPackageName()) && !attempted) start(host);
                Object result = chain.proceed();
                resumed = MAPS.equals(host.getPackageName()) && MAPS_ACTIVITY.equals(host.getClass().getName())
                        ? host : null;
                return result;
            });
            Method pause = Instrumentation.class.getMethod("callActivityOnPause", Activity.class);
            hook(pause).setId("trial-pause").intercept(chain -> {
                if (resumed == chain.getArg(0)) resumed = null;
                return chain.proceed();
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            Log.w("MapsBridgeTrial", "Lifecycle unavailable");
        }
    }

    private void start(Activity host) {
        attempted = true;
        try {
            dir = host.getNoBackupFilesDir();
            long version = host.getPackageManager().getPackageInfo(MAPS, 0).getLongVersionCode();
            Properties config = new Properties();
            try (ZipFile archive = new ZipFile(getModuleApplicationInfo().sourceDir)) {
                ZipEntry entry = archive.getEntry("assets/trial/" + version + ".properties");
                if (entry == null) throw new IOException("No trial profile");
                try (InputStream input = archive.getInputStream(entry)) { config.load(input); }
            }
            String trial = config.getProperty("trial");
            if ("tower".equals(trial)) query = "广州塔";
            else if ("coffee".equals(trial)) query = "星巴克";
            else throw new IOException("Unknown public trial");
            String digest = config.getProperty("profileSha256", "");
            if (!digest.matches("[a-f0-9]{64}") || !Long.toString(version).equals(config.getProperty("versionCode"))) {
                throw new IOException("Invalid trial profile");
            }
            ClassLoader loader = host.getClassLoader();
            for (String role : FIELDS) {
                bindField(loader, config, role);
            }
            for (String role : METHODS) {
                Method m = bindMethod(loader, config, role);
                hook(m).setId("trial-" + role).intercept(chain -> intercept(role, m, chain));
            }
            String relationDigest = config.getProperty("featureRelationsSha256", "");
            if (!relationDigest.isEmpty()) {
                if (!relationDigest.matches("[a-f0-9]{64}")) throw new IOException("Invalid feature report");
                for (String role : CLICK_PATH) bindField(loader, config, role);
                for (String role : HEADER_PATH) bindField(loader, config, role);
                featureParse = bindMethod(loader, config, "place_feature_parse");
                featureValid = bindMethod(loader, config, "place_feature_valid");
                featureEquals = bindMethod(loader, config, "place_feature_equals");
                Method header = bindMethod(loader, config, "place_header_title");
                Class<?> feature = fields.get("place_model_feature").getType();
                if (!Modifier.isStatic(featureParse.getModifiers()) || featureParse.getReturnType() != feature
                        || !Modifier.isStatic(featureValid.getModifiers()) || featureValid.getReturnType() != boolean.class
                        || featureEquals.getDeclaringClass() != feature || !featureEquals.getName().equals("equals")
                        || header.getReturnType() != String.class) throw new NoSuchMethodException();
                hook(header).setId("trial-place-header").intercept(chain -> intercept("place_header_title", header, chain));
            }
            observer = new FileObserver(dir.getPath(), FileObserver.MOVED_TO | FileObserver.DELETE |
                    FileObserver.CLOSE_WRITE | FileObserver.MOVED_FROM) {
                @Override public void onEvent(int event, String path) {
                    if ((PREFIX + "phase").equals(path)) readPhase();
                    if ((event & (MOVED_TO | CLOSE_WRITE)) != 0) {
                        if ((PREFIX + "input").equals(path)) main.post(() -> handleEditor(false));
                        if ((PREFIX + "submit").equals(path)) main.post(() -> handleEditor(true));
                    }
                }
            };
            observer.startWatching();
            // New processes accept only newly issued commands. A dead ADB session
            // may have left a phase file from a previous process behind.
            write("ready", "ready:" + digest + ":" + Process.myPid() + ":" + trial
                    + (relationDigest.isEmpty() ? "" : ":" + relationDigest) + "\n");
        } catch (Exception | LinkageError failure) {
            window = null;
            try {
                if (dir != null) write("ready", "failed:" + failure.getClass().getSimpleName() + "\n");
            } catch (IOException ignored) {
                Log.w("MapsBridgeTrial", "Cannot record initialization status");
            }
        }
    }

    private void bindField(ClassLoader loader, Properties config, String role) throws ReflectiveOperationException {
        Class<?> owner = type(loader, config.getProperty(role + ".owner"));
        Field field = owner.getDeclaredField(config.getProperty(role + ".name"));
        if (!type(loader, config.getProperty(role + ".type")).isAssignableFrom(field.getType())) {
            throw new NoSuchFieldException();
        }
        field.setAccessible(true);
        fields.put(role, field);
    }

    private Method bindMethod(ClassLoader loader, Properties config, String role) throws ReflectiveOperationException {
        Class<?> owner = type(loader, config.getProperty(role + ".owner"));
        List<Class<?>> args = new ArrayList<>();
        for (int i = 0; config.containsKey(role + ".p" + i); i++) {
            args.add(type(loader, config.getProperty(role + ".p" + i)));
        }
        Method method = owner.getDeclaredMethod(config.getProperty(role + ".name"), args.toArray(new Class<?>[0]));
        if (method.getReturnType() != type(loader, config.getProperty(role + ".returns"))) throw new NoSuchMethodException();
        method.setAccessible(true);
        return method;
    }

    private void handleEditor(boolean submit) {
        try {
            File control = new File(dir, PREFIX + (submit ? "submit" : "input"));
            if (!control.isFile() || control.length() > 66) return;
            String nonce = new String(Files.readAllBytes(control.toPath()), StandardCharsets.US_ASCII).trim();
            if (!nonce.matches("[A-Za-z0-9_-]{1,64}") || (submit ? lastSubmit : lastInput).equals(nonce)) return;
            if (submit) lastSubmit = nonce;
            else lastInput = nonce;
            boolean done = false;
            try {
                EditText edit = focusedEditor();
                if (edit != null) done = submit ? submitLandmark(edit) : typeLandmark(edit);
            }
            catch (RuntimeException | LinkageError failure) { /* Record an aggregate failure. */ }
            write(submit ? "submitted" : "typed", nonce + (done ? " ok\n" : " fail\n"));
        } catch (IOException error) {
            Log.w("MapsBridgeTrial", "Could not acknowledge test input");
        }
    }

    private EditText focusedEditor() {
        Activity host = resumed;
        if (host == null || host.isFinishing() || host.isDestroyed() || !host.hasWindowFocus()) return null;
        int id = host.getResources().getIdentifier("search_omnibox_edit_text", "id", MAPS);
        View view = id == 0 ? null : host.findViewById(id);
        if (!(view instanceof EditText) || host.getCurrentFocus() != view || !view.isShown()
                || !view.isAttachedToWindow() || !view.isEnabled()) return null;
        return (EditText)view;
    }

    private boolean submitLandmark(EditText edit) {
        if (!query.contentEquals(edit.getText())) return false;
        InputConnection keyboard = edit.onCreateInputConnection(new EditorInfo());
        return keyboard != null && keyboard.performEditorAction(EditorInfo.IME_ACTION_SEARCH);
    }

    private boolean typeLandmark(EditText edit) {
        String existing = edit.getText().toString();
        if (query.equals(existing)) return true;
        // Hints are rendered separately by EditText. Only a blank field or the
        // specific Latin draft generated by the driver may be replaced.
        if (!existing.isEmpty() && !existing.equals("guangzhouta") && !existing.equals("guangzhouta ")) return false;
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query);
        return edit.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                && query.contentEquals(edit.getText());
    }

    private static Class<?> type(ClassLoader loader, String name) throws ClassNotFoundException {
        if ("void".equals(name)) return void.class;
        if ("boolean".equals(name)) return boolean.class;
        if ("int".equals(name)) return int.class;
        return Class.forName(name, false, loader);
    }

    private void write(String key, String data) throws IOException {
        File out = new File(dir, PREFIX + key);
        File tmp = new File(dir, PREFIX + key + ".pending");
        Files.write(tmp.toPath(), data.getBytes(StandardCharsets.US_ASCII));
        Files.move(tmp.toPath(), out.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private synchronized void readPhase() {
        File control = new File(dir, PREFIX + "phase");
        try {
            if (!control.isFile() || control.length() > 96) { window = null; return; }
            String cmd = new String(Files.readAllBytes(control.toPath()), StandardCharsets.US_ASCII).trim();
            if (!cmd.matches("[a-zA-Z0-9_-]{1,64} (pause|keyboard|recent|fill|place)")) {
                window = null;
                return;
            }
            String[] parts = cmd.split(" ");
            if (window != null && parts[0].equals(window.nonce) && parts[1].equals(window.phase)) return;
            Window current = new Window(parts[0], parts[1]);
            window = current;
            flush(current);
            // A disconnected controller cannot signal the end of the experiment.
            main.postDelayed(() -> {
                synchronized (MapsTrialProbe.this) {
                    if (window == current) {
                        current.hit("faults");
                        flush(current);
                        window = null;
                    }
                }
            }, 90_000L);
        } catch (IOException failure) { window = null; }
    }

    // Caller holds the probe monitor while publishing this snapshot.
    private void flush(Window w) {
        if (!w.dirty) return;
        StringBuilder text = new StringBuilder("nonce=").append(w.nonce)
                .append("\nphase=").append(w.phase).append('\n');
        w.counts.forEach((k, v) -> text.append(k).append('=').append(v).append('\n'));
        try {
            write("trace", text.toString());
            w.dirty = false;
        } catch (IOException failure) {
            // Never allow a previous passing snapshot to survive a write error.
            new File(dir, PREFIX + "trace").delete();
            window = null;
        }
    }

    private Object intercept(String role, Method method, Chain chain) throws Throwable {
        Window w = window;
        if (w == null) return chain.proceed();
        Object token = null;
        synchronized (this) {
            if (w == window) {
                try { token = enter(role, method, chain, w); }
                catch (Exception | LinkageError error) { w.hit("faults"); }
                flush(w);
            }
        }
        Object result = null;
        boolean completed = false;
        try {
            result = chain.proceed();
            completed = true;
            return result;
        } finally {
            synchronized (this) {
                if (w == window) {
                    try { leave(role, chain, w, token, result, completed); }
                    catch (Exception | LinkageError error) { w.hit("faults"); }
                    flush(w);
                }
            }
        }
    }

    private boolean keyword(Object value) {
        return value instanceof String && query.equals(((String) value).trim());
    }

    private Object fieldPath(Object instance, String[] path) throws IllegalAccessException {
        for (String role : path) {
            if (instance == null) return null;
            instance = fields.get(role).get(instance);
        }
        return instance;
    }

    private static int brandTitleKind(Object value) {
        if ("Starbucks".equals(value)) return 1;
        if ("Starbucks Coffee".equals(value)) return 2;
        if ("星巴克".equals(value)) return 3;
        if ("星巴克咖啡".equals(value)) return 4;
        return 0;
    }

    private Object enter(String role, Method m, Chain c, Window w) throws ReflectiveOperationException {
        Object owner = c.getThisObject();
        switch (role) {
            case "edit":
                if (keyword(c.getArg(0))) w.hit("keywordEdits");
                break;
            case "render": w.hit("suggestionRenders"); break;
            case "suggestionClick":
                w.hit("suggestionClicks");
                w.hit("clickCandidate." + m.getName());
                if (featureParse != null && "place".equals(w.phase)) {
                    w.selectedFeature = null;
                    Object encoded = fieldPath(owner, CLICK_PATH);
                    if (encoded instanceof String && !((String) encoded).isEmpty()) {
                        Object feature = featureParse.invoke(null, encoded);
                        if (feature != null && Boolean.TRUE.equals(featureValid.invoke(null, feature))) {
                            w.selectedFeature = feature;
                            w.hit("clickedPlaceFeature");
                        }
                    }
                }
                break;
            case "submit":
                if ("ENTER_KEY".equals(((Enum<?>) c.getArg(0)).name())) w.hit("keyboardSubmits");
                break;
            case "recentClick":
                return w.dispatchers.put(Thread.currentThread(), fields.get("dispatcher").get(owner));
            case "dispatch":
                String shown = (String)c.getArg(1);
                if (owner != null && owner == w.dispatchers.get(Thread.currentThread()) && c.getArg(2) == null
                        && (m.getParameterCount() == 4 || c.getArg(4) == null)
                        && c.getArg(3) != null && keyword(shown == null || shown.trim().isEmpty() ? c.getArg(0) : shown)) {
                    w.origin = c.getArg(3);
                    w.hit("recentDispatches");
                }
                break;
            case "execute":
                w.hit("executions");
                if (w.flights.size() >= 32) { w.hit("faults"); break; }
                w.flights.put(c.getArg(0), new Flight(owner));
                break;
            case "callback":
                Flight f = w.flights.get(fields.get("activeRequest").get(owner));
                if (f == null || f.manager != owner || !f.keyword) break;
                Enum<?> status = (Enum<?>) c.getArg(1);
                if (status == null) w.hit("callbackNoCode");
                else if ("OK".equals(status.name())) w.hit("callbackOK");
                else { w.hit("callbackError"); break; }
                Object resp = c.getArg(0);
                if (resp == null) { w.hit("nullResponses"); break; }
                boolean empty = ((List<?>) fields.get("responseRows").get(resp)).isEmpty();
                w.hit(empty ? "emptyRowResponses" : "nonemptyRowResponses");
                f.response = resp;
                f.consumed = false;
                return f;
            default: break;
        }
        return null;
    }

    private void leave(String role, Chain c, Window w, Object token, Object value,
                       boolean completed) throws ReflectiveOperationException {
        if ("recentClick".equals(role)) {
            if (token == null) w.dispatchers.remove(Thread.currentThread());
            else w.dispatchers.put(Thread.currentThread(), token);
            return;
        }
        if (!completed) return;
        Flight f = w.flights.get(c.getThisObject());
        switch (role) {
            case "place_header_title":
                if (w.selectedFeature == null || !(value instanceof String) || ((String) value).isEmpty()) break;
                w.hit("checkedPlaceFeature");
                w.counts.put("placeHeaderKind", brandTitleKind(value));
                Object feature = fieldPath(c.getThisObject(), HEADER_PATH);
                if (feature != null && Boolean.TRUE.equals(featureValid.invoke(null, feature))
                        && Boolean.TRUE.equals(featureEquals.invoke(w.selectedFeature, feature))) {
                    w.hit("samePlaceFeature");
                }
                break;
            case "proto":
                if (f == null || value == null) break;
                if (!f.keyword && keyword(fields.get("requestText").get(value))) {
                    f.keyword = true;
                    w.hit("keywordExecutions");
                }
                if (w.origin != null && fields.get("requestOrigin").get(value) == w.origin) f.fromClick = true;
                break;
            case "consume":
                if (f != null && f.response != null && f.response == c.getArg(0)) {
                    f.consumed = true;
                    w.hit("consumedResponses");
                }
                break;
            case "callback":
                if (token instanceof Flight && ((Flight) token).consumed) {
                    w.hit("linkedCallbacks");
                    if (((Flight) token).fromClick) w.hit("linkedRecentCallbacks");
                }
                break;
            default: break;
        }
    }
}
