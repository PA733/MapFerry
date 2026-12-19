package com.ypemc.mapferry.hook;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;

import com.ypemc.mapferry.ipc.SearchClient;
import com.ypemc.mapferry.core.Coordinates;

/** The native typed-suggest handle owns the request, cancellation and result subscriber. */
final class NativeSuggestions {
    interface Delegate {
        TextView currentEditor();
        Coordinates mainlandCenter(TextView editor);
        boolean suggestionsEnabled();
        boolean supportsPlaceDetails();
        void rememberCoordinate(Object point);
    }

    private static final String TAG = "MapsBridgeQuery";
    private final Handler main = new Handler(Looper.getMainLooper());
    private static final ThreadLocal<Object> REPLAY = new ThreadLocal<>();
    private final Delegate delegate;
    private final NativeSuggestionsModel projection;
    private final Method start, accept, query, online;
    private final Field callback, payload, executor, canceled, policy, onlineOnly;
    private final Field owner, request, superseded, source, message;
    private final Field currentCallback, currentRequest, currentHandle, wrappedHandle;
    private volatile int generation;
    private Lookup active; // Main looper only.

    private NativeSuggestions(HostSymbols s, Delegate delegate) throws ReflectiveOperationException {
        this.delegate = delegate;
        projection = new NativeSuggestionsModel(s);
        Class<?> handle = s.type("ayqc"), callbackType = s.type("aymv"), manager = s.type("aymw");
        Class<?> model = s.type("aync"), packet = s.type("crbz"), network = s.type("axkb");
        Class<?> transport = s.type("axma");
        start = s.declaredMethod(handle, "c");
        callback = HostSymbols.finalField(handle, callbackType);
        payload = HostSymbols.finalField(handle, packet);
        executor = HostSymbols.finalField(handle, Executor.class);
        canceled = s.field(handle, "h");
        policy = HostSymbols.finalField(handle, network);
        onlineOnly = HostSymbols.finalField(handle, boolean.class);
        online = s.declaredMethod(network, "q");
        Class<?> response = s.type("crbx"), status = s.type("io.grpc.Status$Code");
        // In 26.51 the current request itself owns the packet. Its callback
        // dropped the metrics list. Select only the shape in the verified profile.
        boolean compact = s.hasMappedMethod(callbackType, "a", response, status, boolean.class);
        accept = compact ? s.declaredMethod(callbackType, "a", response, status, boolean.class)
                : s.declaredMethod(callbackType, "a", response, status, boolean.class, List.class);
        owner = HostSymbols.finalField(callbackType, manager);
        request = HostSymbols.finalField(callbackType, model);
        superseded = HostSymbols.mutableField(callbackType, boolean.class);
        source = HostSymbols.finalField(model, s.type("aypz"));
        message = HostSymbols.finalField(compact ? model : s.type("aymt"), packet);
        query = s.method(model, "h");
        currentRequest = HostSymbols.mutableField(manager, model);
        currentCallback = HostSymbols.mutableField(manager, callbackType);
        currentHandle = HostSymbols.mutableField(manager, transport);
        wrappedHandle = HostSymbols.finalField(s.type("ayqa"), transport);
        if (start.getReturnType() != void.class || canceled.getType() != boolean.class
                || accept.getReturnType() != void.class
                || query.getReturnType() != String.class
                || !source.getType().isEnum() || online.getReturnType() != boolean.class) {
            throw new NoSuchMethodException("Typed suggestions");
        }
        for (Method m : new Method[]{start, accept, query, online}) m.setAccessible(true);
    }

    static NativeSuggestions install(HostHooks hooks, HostSymbols symbols, Delegate delegate)
            throws ReflectiveOperationException {
        NativeSuggestions adapter = new NativeSuggestions(symbols, delegate);
        hooks.add(adapter.start, "typed-suggestion-transport", chain ->
                adapter.divert(chain.getThisObject()) ? null : chain.proceed());
        return adapter;
    }

    private boolean divert(Object handle) {
        if (REPLAY.get() == handle || !delegate.suggestionsEnabled()) return false;
        try {
            // The worker can hold the outer delay wrapper. Inspect final edges here, and
            // take the manager monitor only after control has returned to Maps.
            Object sink = callback.get(handle);
            Object model = request.get(sink);
            if (!message.getDeclaringClass().isInstance(model) || message.get(model) != payload.get(handle)) return false;
            Enum<?> mode = (Enum<?>) source.get(model);
            if (mode == null || !"SEARCH".equals(mode.name()) && !NativeSuggestionsModel.isRouteEndpoint(mode)) return false;
            String text = (String) query.invoke(model);
            if (text == null || text.trim().isEmpty() || text.codePointCount(0, text.length()) > 80) return false;
            Lookup lookup = new Lookup(handle, sink, owner.get(sink), model, mode, text);
            return main.post(lookup::begin);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            return false;
        }
    }

    void clear() {
        generation++;
        if (active != null) active.fallback();
    }

    private static void trace(String stage) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, stage);
    }

    private final class Lookup implements SearchClient.Listener, View.OnAttachStateChangeListener {
        final Object handle, sink, manager, model;
        final Enum<?> mode;
        final String text;
        final int epoch = generation;
        final Runnable submit = this::requestPage, timeout = this::fallback;
        TextView editor;
        SearchClient client;
        boolean closed, delivered;

        Lookup(Object handle, Object sink, Object manager, Object model, Enum<?> mode, String text) {
            this.handle = handle;
            this.sink = sink;
            this.manager = manager;
            this.model = model;
            this.mode = mode;
            this.text = text;
        }

        // Caller holds the manager monitor, the same lock used by publication and aymv.a.
        boolean published() throws IllegalAccessException {
            if (currentCallback.get(manager) != sink || currentRequest.get(manager) != model
                    || superseded.getBoolean(sink)) return false;
            Object current = currentHandle.get(manager);
            if (current != handle && (!wrappedHandle.getDeclaringClass().isInstance(current)
                    || wrappedHandle.get(current) != handle)) return false;
            synchronized (handle) { return !canceled.getBoolean(handle); }
        }

        boolean live() {
            if (closed) return false;
            try {
                synchronized (manager) { return published(); }
            } catch (IllegalAccessException | RuntimeException incompatible) {
                return false;
            }
        }

        boolean onlineAllowed() {
            try {
                return onlineOnly.getBoolean(handle) || (boolean) online.invoke(policy.get(handle));
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return false;
            }
        }

        void begin() {
            if (!live()) return;
            editor = delegate.currentEditor();
            if (epoch != generation || !editing() || !delegate.suggestionsEnabled()
                    || !onlineAllowed() || delegate.mainlandCenter(editor) == null) {
                fallback();
                return;
            }
            if (active != null) active.close();
            active = this;
            editor.addOnAttachStateChangeListener(this);
            main.postDelayed(submit, 300);
        }

        boolean editing() {
            return editor != null && editor == delegate.currentEditor() && editor.isShown()
                    && text.contentEquals(editor.getText());
        }

        boolean eligible() {
            return active == this && epoch == generation && editing() && delegate.suggestionsEnabled()
                    && delegate.mainlandCenter(editor) != null && live() && onlineAllowed();
        }

        void requestPage() {
            if (!eligible()) { fallback(); return; }
            Coordinates center = delegate.mainlandCenter(editor);
            client = new SearchClient(editor.getContext(), this);
            main.postDelayed(timeout, 8000);
            if ("SEARCH".equals(mode.name()) && delegate.supportsPlaceDetails()) {
                client.suggestWithAliases(text.trim(), center);
            } else {
                client.suggest(text.trim(), center);
            }
        }

        @Override public void whileCurrent(Runnable send) {
            if (!eligible()) { fallback(); return; }
            synchronized (manager) {
                if (live()) send.run();
                else close();
            }
        }

        @Override public void onResults(String query, String provider, List<SearchClient.Result> places) {
            if (closed || delivered) return;
            if (!eligible() || places.isEmpty() || !text.trim().equals(query)) { fallback(); return; }
            releaseClient();
            try {
                boolean route = NativeSuggestionsModel.isRouteEndpoint(mode);
                Object response = projection.build(route, places);
                if (!route) projection.coordinatePoints(response, places, delegate::rememberCoordinate);
                synchronized (manager) {
                    if (!published()) { close(); return; }
                    deliver(response);
                    delivered = true;
                }
                trace("provider-suggest-delivered count=" + places.size() + " mode=" + mode.name());
            } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                trace("provider-suggest-response-unavailable");
                fallback();
            }
        }

        @Override public void onError(String query, String message, boolean needsSettings) {
            if (!delivered) fallback();
        }

        private void deliver(Object response) throws ReflectiveOperationException {
            if (accept.getParameterCount() == 3) accept.invoke(sink, response, null, false);
            else accept.invoke(sink, response, null, false, null);
        }

        void fallback() {
            if (closed) return;
            boolean restore = live() && (editing() || active != this && epoch == generation);
            if (delivered && live()) {
                try {
                    deliver(projection.build(NativeSuggestionsModel.isRouteEndpoint(mode), Collections.emptyList()));
                } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                    trace("provider-suggest-clear-unavailable");
                }
            }
            close();
            if (!restore) return;
            try {
                ((Executor) executor.get(handle)).execute(() -> {
                    try {
                        synchronized (manager) {
                            if (!published()) return;
                            REPLAY.set(handle);
                            try { start.invoke(handle); }
                            finally { REPLAY.remove(); }
                        }
                        trace("provider-suggest-google-resumed");
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                        trace("provider-suggest-fallback-unavailable");
                    }
                });
            } catch (IllegalAccessException | RuntimeException unavailable) {
                trace("provider-suggest-executor-unavailable");
            }
        }

        void releaseClient() {
            main.removeCallbacks(timeout);
            if (client != null) { client.close(); client = null; }
        }

        void close() {
            closed = true;
            if (active == this) active = null;
            main.removeCallbacks(submit);
            releaseClient();
            if (editor != null) editor.removeOnAttachStateChangeListener(this);
        }

        @Override public void onViewAttachedToWindow(View view) {}
        @Override public void onViewDetachedFromWindow(View view) { close(); }
    }
}
