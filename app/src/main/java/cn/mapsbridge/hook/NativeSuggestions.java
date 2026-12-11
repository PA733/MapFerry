package cn.mapsbridge.hook;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;

import cn.mapsbridge.ipc.SearchClient;
import dev.mapsbridge.core.Coordinates;

/** Typed autocomplete for the supported Maps build. All editing state belongs to the UI thread. */
final class NativeSuggestions {
    interface Delegate {
        TextView currentEditor();
        Coordinates mainlandCenter(TextView editor);
        boolean suggestionsEnabled();
        boolean detailSelectionEnabled();
        void openSuggestion(SearchClient.Result result);
    }

    private static final String TAG = "MapsBridgeQuery";
    private static final long DEBOUNCE_MS = 300;
    private static final long TIMEOUT_MS = 8000;
    private final Delegate delegate;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final NativeSuggestionsModel projection;
    private final Method edit, fetch, render, source, modelText, displayedRows, click;
    private final Field controllerModel, controllerFetcher, requestText, responseSource;
    private final Field presenterModel, presenterRow, presenterIndex;
    private Field homeDispatcher;
    private Method homeClick;
    // A presenter can also represent route endpoints and other search modes. Only the
    // validated click on our own currently displayed home row can arm the native handoff.
    private Class<?> forwardingHome;
    private Object tappingRow, replacementRow, tappingPresenter;
    private Edit active;
    // Set only around the synchronous controller.e -> fetcher.b call.
    private Edit issuing;
    private Object injected;
    private NativeSuggestionsModel.Page displayed;
    private String displayedText;

    static NativeSuggestions install(HostHooks hooks, HostSymbols symbols, Delegate delegate)
            throws ReflectiveOperationException {
        NativeSuggestions bridge = new NativeSuggestions(symbols, delegate);
        if (symbols.isReferenceBuild()) {
            try {
                bridge.installHomeCard(hooks, symbols);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                diagnostic("provider-suggest-card-unavailable");
            }
        }
        bridge.hook(hooks);
        return bridge;
    }

    private NativeSuggestions(HostSymbols symbols, Delegate delegate) throws ReflectiveOperationException {
        this.delegate = delegate;
        projection = new NativeSuggestionsModel(symbols);
        Class<?> controller = symbols.type("aymz");
        Class<?> fetcher = symbols.type("aymw");
        Class<?> model = symbols.type("aypp");
        Class<?> mode = symbols.type("aypz");
        Class<?> typed = symbols.type("aypy");
        Class<?> response = symbols.type("ayod");
        Class<?> presenter = symbols.type("aysq");

        edit = symbols.declaredMethod(controller, "e", String.class, int.class);
        fetch = symbols.declaredMethod(fetcher, "b", mode, typed, symbols.type("ceft"),
                symbols.type("bkau"), symbols.type("cjnq"), symbols.type("aypx"),
                symbols.type("crby"), symbols.type("aynj"));
        render = symbols.declaredMethod(controller, "d", response);
        click = symbols.declaredMethod(presenter, "f", symbols.type("bdor"));
        controllerModel = checkedField(symbols, controller, "b", model);
        controllerFetcher = checkedField(symbols, controller, "v", fetcher);
        requestText = checkedField(symbols, typed, "a", String.class);
        responseSource = checkedField(symbols, response, "a", mode);
        presenterRow = checkedField(symbols, presenter, "g", symbols.type("ayqj"));
        presenterIndex = checkedField(symbols, presenter, "h", int.class);
        presenterModel = checkedField(symbols, presenter, "f", model);
        source = symbols.method(model, "f");
        modelText = symbols.method(model, "r");
        displayedRows = symbols.method(model, "i");
        if (source.getReturnType() != mode || !mode.isEnum() || modelText.getReturnType() != String.class
                || !List.class.isAssignableFrom(displayedRows.getReturnType())
                || edit.getReturnType() != void.class || fetch.getReturnType() != void.class
                || render.getReturnType() != void.class || click.getReturnType() != void.class) {
            throw new NoSuchMethodException("Unexpected Maps autocomplete model");
        }
        for (Method m : new Method[]{source, modelText, displayedRows, fetch, render}) m.setAccessible(true);
    }

    private void installHomeCard(HostHooks hooks, HostSymbols symbols) throws ReflectiveOperationException {
        homeDispatcher = checkedField(symbols, symbols.type("aysq"), "d", symbols.type("aynk"));
        Class<?> row = symbols.type("ayqj");
        Method dispatch = symbols.method(symbols.type("aymr"), "au", row, row, symbols.type("cjbm"),
                symbols.type("bdqt"), symbols.type("bdor"));
        forwardingHome = symbols.type("aynf"); // This search variant forwards the same five arguments to aymr.au.
        hooks.add(dispatch, "place-suggest-open-card", chain -> {
            if (!onMain() || tappingRow == null || chain.getArg(0) != tappingRow) return chain.proceed();
            Object[] args = chain.getArgs().toArray();
            args[0] = replacementRow;
            diagnostic("provider-suggest-card-dispatch");
            return chain.proceed(args);
        });
        homeClick = dispatch;
    }

    private static Field checkedField(HostSymbols symbols, Class<?> owner, String name, Class<?> expected)
            throws ReflectiveOperationException {
        Field f = symbols.declaredField(owner, name);
        if (f.getType() != expected) throw new NoSuchFieldException("Unexpected Maps autocomplete field");
        f.setAccessible(true);
        return f;
    }

    private void hook(HostHooks hooks) {
        hooks.add(fetch, "place-suggest-fetch", chain -> {
            Edit current = onMain() ? issuing : null;
            if (current != null && current.fetcher == chain.getThisObject() && current.mode == chain.getArg(0)
                    && current.text.equals(requestText.get(chain.getArg(1)))) {
                // Capture only the arguments required to restart this exact native lookup on failure.
                current.nativeArgs = chain.getArgs().toArray();
                diagnostic("provider-suggest-defer-native");
                return null;
            }
            return chain.proceed();
        });
        hooks.add(render, "place-suggest-render", chain -> {
            Object callback = chain.getArg(0);
            Edit current = onMain() ? active : null;
            if (current != null && callback != injected && current.controller == chain.getThisObject()
                    && current.page != null && current.mode == responseSource.get(callback)
                    && current.stillEditing()) {
                return null; // A delayed native update must not overwrite a delivered provider page.
            }
            return chain.proceed();
        });
        hooks.add(click, "place-suggest-select", chain -> {
            if (onMain() && displayed != null && !displayed.routeEndpoint) {
                Object presenter = chain.getThisObject();
                SearchClient.Result place = displayed.places.get(presenterRow.get(presenter));
                if (place != null) {
                    // Verify the presenter's current model/index, just as the host does on row clicks.
                    Object model = presenterModel.get(presenter);
                    List<?> rows = (List<?>) displayedRows.invoke(model);
                    int index = presenterIndex.getInt(presenter);
                    TextView editor = delegate.currentEditor();
                    if (editor != null && editor.isShown() && delegate.suggestionsEnabled()
                            && displayedText.equals(modelText.invoke(model))
                            && displayedText.contentEquals(editor.getText())
                            && index >= 0 && index < rows.size() && rows.get(index) == presenterRow.get(presenter)
                            && delegate.mainlandCenter(editor) != null) {
                        diagnostic("provider-suggest-select");
                        Object row = presenterRow.get(presenter);
                        if (presenter == tappingPresenter && row == tappingRow) return chain.proceed();
                        if (place.hasSuggestionTicket() && delegate.detailSelectionEnabled() && homeClick != null
                                && active != null && active.page == displayed) {
                            Object handler = homeDispatcher.get(presenter);
                            if (handler != null && (handler.getClass() == homeClick.getDeclaringClass()
                                    || handler.getClass() == forwardingHome)) {
                                active.openSelected(presenter, row, chain.getArg(0), place);
                                return null;
                            }
                        }
                        if (active != null) active.cancelSelection();
                        diagnostic("provider-suggest-coordinate"
                                + " ticket=" + place.hasSuggestionTicket() + " details=" + delegate.detailSelectionEnabled()
                                + " handler=" + (homeClick == null || homeDispatcher.get(presenter) == null ? "absent"
                                : homeDispatcher.get(presenter).getClass().getSimpleName()));
                        delegate.openSuggestion(place);
                    }
                    return null;
                }
            }
            return chain.proceed();
        });
        // Arm the fetch replacement last. Without all other hooks the renderer stays native.
        hooks.add(edit, "place-suggest-edit", chain -> {
            if (!onMain()) return chain.proceed();
            String text = (String) chain.getArg(0);
            Object controller = chain.getThisObject();
            Edit next = null;
            try {
                next = prepare(controller, text);
            } catch (ReflectiveOperationException | RuntimeException incompatible) {
                diagnostic("provider-suggest-edit-unavailable");
            }
            if (active != next) {
                if (active != null) active.close();
                active = next;
            }
            Edit previous = issuing;
            issuing = next;
            try {
                return chain.proceed();
            } finally {
                issuing = previous;
                if (next != null && active == next) next.schedule();
            }
        });
    }

    private Edit prepare(Object controller, String text) throws ReflectiveOperationException {
        if (text == null || text.trim().isEmpty() || text.codePointCount(0, text.length()) > 80
                || !delegate.suggestionsEnabled()) return null;
        TextView editor = delegate.currentEditor();
        if (editor == null || !editor.isShown()) return null;
        Object model = controllerModel.get(controller);
        Object mode = source.invoke(model);
        if (!(mode instanceof Enum<?> editorMode) || !text.equals(modelText.invoke(model))) return null;
        if (!"SEARCH".equals(editorMode.name()) && !NativeSuggestionsModel.isRouteEndpoint(editorMode)) return null;
        Coordinates center = delegate.mainlandCenter(editor);
        if (center == null || center.crs != Coordinates.Crs.WGS84) return null;
        if (active != null && active.controller == controller && active.editor == editor
                && active.text.equals(text) && mode == active.mode) return active;
        return new Edit(controller, model, mode, controllerFetcher.get(controller), text, editor, center);
    }

    void clear() {
        // Preference changes can happen with the editor still visible. Remove our rows and
        // resume the host lookup; on Activity pause the delegate no longer exposes an editor.
        if (active != null) active.fallback();
        active = null;
        issuing = null;
        displayed = null;
        displayedText = null;
    }

    private static boolean onMain() { return Looper.myLooper() == Looper.getMainLooper(); }

    private static void diagnostic(String stage) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, stage);
    }

    private final class Edit implements SearchClient.Listener, View.OnAttachStateChangeListener {
        final Object controller, model, mode, fetcher;
        final String text;
        final TextView editor;
        final Coordinates center;
        final Runnable submit = this::request;
        final Runnable timeout = this::fallback;
        Object[] nativeArgs;
        SearchClient client;
        NativeSuggestionsModel.Page page;
        boolean scheduled;
        int selectionGeneration;
        Runnable cancelRegistration;

        Edit(Object controller, Object model, Object mode, Object fetcher, String text,
                TextView editor, Coordinates center) {
            this.controller = controller;
            this.model = model;
            this.mode = mode;
            this.fetcher = fetcher;
            this.text = text;
            this.editor = editor;
            this.center = center;
            editor.addOnAttachStateChangeListener(this);
        }

        @Override public void onViewAttachedToWindow(View view) { }

        @Override public void onViewDetachedFromWindow(View view) {
            close();
            if (active == this) {
                active = null;
                displayed = null;
                displayedText = null;
            }
        }

        boolean stillEditing() {
            if (active != this || delegate.currentEditor() != editor || !editor.isShown()
                    || !text.contentEquals(editor.getText())) return false;
            try {
                return mode == source.invoke(model) && text.equals(modelText.invoke(model));
            } catch (ReflectiveOperationException unavailable) {
                return false;
            }
        }

        void schedule() {
            if (scheduled) return;
            scheduled = true;
            main.postDelayed(submit, DEBOUNCE_MS);
        }

        void request() {
            if (!stillEditing() || !delegate.suggestionsEnabled() || delegate.mainlandCenter(editor) == null) {
                fallback();
                return;
            }
            client = new SearchClient(editor.getContext(), this);
            main.postDelayed(timeout, TIMEOUT_MS);
            diagnostic("provider-suggest-start");
            if (homeClick != null && delegate.detailSelectionEnabled() && "SEARCH".equals(((Enum<?>) mode).name())) {
                client.suggestWithAliases(text.trim(), center);
            } else {
                client.suggest(text.trim(), center);
            }
        }

        @Override public void onResults(String query, String provider, List<SearchClient.Result> rows) {
            if (!stillEditing()) {
                close();
                if (active == this) active = null;
                return;
            }
            if (rows.isEmpty() || !delegate.suggestionsEnabled() || delegate.mainlandCenter(editor) == null) {
                fallback();
                return;
            }
            try {
                NativeSuggestionsModel.Page next = projection.build(mode, text, rows);
                injected = next.response;
                render.invoke(controller, injected);
                page = next;
                displayed = next;
                displayedText = text;
                diagnostic("provider-suggest-delivered count=" + next.places.size());
                releaseClient();
            } catch (ReflectiveOperationException | RuntimeException incompatible) {
                diagnostic("provider-suggest-render-unavailable");
                fallback();
            } finally {
                injected = null;
            }
        }

        @Override public void onError(String query, String message, boolean needsSettings) { fallback(); }

        private void fallback() {
            // Preserve Google's regular result for the same still-visible input.
            Object[] args = nativeArgs;
            boolean current = stillEditing();
            close();
            if (active == this) active = null;
            if (!current) return;
            try {
                if (displayed != null) {
                    render.invoke(controller, projection.build(mode, text, Collections.emptyList()).response);
                    displayed = null;
                    displayedText = null;
                }
                if (args != null) {
                    fetch.invoke(fetcher, args);
                    diagnostic("provider-suggest-google-resumed");
                }
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                diagnostic("provider-suggest-fallback-unavailable");
            }
        }

        void openSelected(Object presenter, Object row, Object clickArgs, SearchClient.Result place) {
            diagnostic("provider-suggest-register-selection");
            cancelSelection();
            int selected = selectionGeneration;
            Runnable cancel = SearchClient.registerSuggestion(editor.getContext(), place, alias -> {
                if (selected != selectionGeneration) return;
                selectionGeneration++;
                cancelRegistration = null;
                if (!stillEditing() || displayed != page || !delegate.suggestionsEnabled()
                        || delegate.mainlandCenter(editor) == null) return;
                String featureId = NativePlaceResponse.featureId(alias);
                if (featureId == null || !delegate.detailSelectionEnabled()) {
                    diagnostic("provider-suggest-selection-unavailable");
                    delegate.openSuggestion(place);
                    return;
                }
                try {
                    // The presenter can be recycled while registration is pending. Verify the
                    // row again before resuming its original click with the same event metadata.
                    if (presenterRow.get(presenter) != row) return;
                    List<?> rows = (List<?>) displayedRows.invoke(model);
                    int index = presenterIndex.getInt(presenter);
                    if (index < 0 || index >= rows.size() || rows.get(index) != row) return;
                    replacementRow = projection.row(place, false, featureId);
                    tappingRow = row;
                    tappingPresenter = presenter;
                    click.invoke(presenter, clickArgs);
                } catch (java.lang.reflect.InvocationTargetException failure) {
                    // A native click can already have changed screens before reporting an error.
                    if (tappingPresenter == null) delegate.openSuggestion(place);
                    diagnostic("provider-suggest-card-open-unavailable");
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    delegate.openSuggestion(place);
                } finally {
                    tappingRow = replacementRow = tappingPresenter = null;
                }
            });
            if (selected == selectionGeneration) cancelRegistration = cancel;
        }

        void cancelSelection() {
            selectionGeneration++;
            if (cancelRegistration != null) {
                cancelRegistration.run();
                cancelRegistration = null;
            }
        }

        void close() {
            cancelSelection();
            editor.removeOnAttachStateChangeListener(this);
            nativeArgs = null;
            releaseClient();
        }

        private void releaseClient() {
            main.removeCallbacks(submit);
            main.removeCallbacks(timeout);
            if (client != null) { client.close(); client = null; }
        }
    }
}
