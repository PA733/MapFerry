package cn.mapsbridge.hook;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import dev.mapsbridge.core.Coordinates;

/** Native typed place search contract for Maps 26.49.00.1032234246. Caller pins the version. */
final class NativeQueryExecution {
    interface Delegate {
        TextView currentEditor();
        Coordinates mainlandCenter(TextView editor);
        boolean canAwaitCenter(TextView editor);
        Coordinates mainlandCenter(Activity activity);
        boolean canAwaitCenter(Activity activity);
        boolean start(String query, Coordinates center, Completion completion);
    }

    interface Completion {
        void success(Object response);
        void fallback();
        void cancel();
        void onFinished(Runnable cleanup);
    }

    private static final String TAG = "MapsBridgeQuery";
    private static final long COMMIT_WINDOW_MS = 3000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicReference<Ticket> next = new AtomicReference<>();
    private final AtomicInteger activitySession = new AtomicInteger();
    private final Set<Pending> pendingRequests = ConcurrentHashMap.newKeySet();
    private Ticket lastSubmission; // Written only from main-thread submit/pause callbacks.
    private final ThreadLocal<Flight> launching = new ThreadLocal<>();
    private final Delegate delegate;
    private final Method submit, execute, currentText, requestText, plainText, canceled, cancelRequest, complete;
    private final Method searchSelectedText;
    private final Method recentClick, dispatchRecent, requestProto;
    private final Field rowContext, recentPage, rowDispatcher, recentActivity, requestOrigin;
    private final ThreadLocal<Object> clickedDispatcher = new ThreadLocal<>();
    private final Field selectedPayload, selectedDescriptor, selectedQuery, selectedPlace, selectedKind;
    private final Method[] launch;
    private final Method decodeResponse;
    private final Field editModel, activeRequest, activeHandle;
    private final Class<?> responseClass;

    private static final class Ticket {
        final String query;
        final Coordinates center;
        final String reason;
        final int editorInstance;
        final int session;
        final Object origin;
        final long created = SystemClock.uptimeMillis();
        final long expires = created + COMMIT_WINDOW_MS;
        Ticket(String query, Coordinates center, String reason, int editorInstance, int session) {
            this(query, center, reason, editorInstance, session, null);
        }
        Ticket(String query, Coordinates center, String reason, int editorInstance, int session, Object origin) {
            this.query = query;
            this.center = center;
            this.reason = reason;
            this.editorInstance = editorInstance;
            this.session = session;
            this.origin = origin;
        }
    }

    private static final class Flight {
        final Ticket ticket;
        final Object owner, request;
        Flight(Ticket ticket, Object owner, Object request) {
            this.ticket = ticket;
            this.owner = owner;
            this.request = request;
        }
    }

    private NativeQueryExecution(HostSymbols symbols, Delegate delegate) throws ReflectiveOperationException {
        this.delegate = delegate;
        Class<?> editor = symbols.type("aymz");
        Class<?> model = symbols.type("aypp");
        Class<?> reason = symbols.type("ayps");
        Class<?> manager = symbols.type("awnr");
        Class<?> request = symbols.type("awmp");
        Class<?> handle = symbols.type("axma");
        Class<?> standard = symbols.type("awnt");
        Class<?> enroute = symbols.type("awnp");
        Class<?> suggestion = symbols.type("ayqj");
        Class<?> payload = symbols.type("crbw");
        Class<?> descriptor = symbols.type("crgd");
        Class<?> recent = symbols.type("ayyp");
        Class<?> historyContext = symbols.type("ayxr");
        Class<?> historyPage = symbols.type("aypo");
        Class<?> dispatcher = symbols.type("ayqz");
        Class<?> event = symbols.type("bdor");
        Class<?> origin = symbols.type("cjbm");
        Class<?> proto = symbols.type("crbo");
        recentClick = symbols.declaredMethod(recent, "n", event);
        rowContext = symbols.declaredField(recent, "b");
        recentPage = symbols.field(historyContext, "c");
        rowDispatcher = symbols.declaredField(recent, "i");
        recentActivity = symbols.field(dispatcher, "a");
        dispatchRecent = symbols.declaredMethod(dispatcher, "f", String.class, String.class, symbols.type("cjwe"), origin);
        decodeResponse = symbols.declaredMethod(request, "f", symbols.type("crbs"), android.app.Application.class, symbols.type("axlv"));
        requestProto = symbols.declaredMethod(request, "d");
        requestOrigin = symbols.field(proto, "w");
        searchSelectedText = symbols.declaredMethod(symbols.type("awgb"), "O",
                suggestion, symbols.type("cjbm"), symbols.type("bdqt"), symbols.type("oqy"));
        selectedPayload = symbols.field(suggestion, "c");
        selectedDescriptor = symbols.field(payload, "c");
        selectedPlace = symbols.field(payload, "h");
        selectedQuery = symbols.field(descriptor, "d");
        selectedKind = symbols.field(descriptor, "h");
        responseClass = symbols.type("crbs");
        submit = symbols.declaredMethod(editor, "b", reason, symbols.type("bdor"));
        editModel = symbols.declaredField(editor, "b");
        currentText = symbols.method(model, "r");
        execute = symbols.declaredMethod(manager, "e", request);
        activeRequest = symbols.declaredField(manager, "k");
        activeHandle = symbols.declaredField(manager, "j");
        requestText = symbols.declaredMethod(request, "e");
        plainText = symbols.declaredMethod(request, "h");
        canceled = symbols.method(request, "l");
        cancelRequest = symbols.declaredMethod(manager, "a", request);
        complete = symbols.declaredMethod(manager, "c", responseClass, symbols.type("io.grpc.Status$Code"), boolean.class);
        launch = new Method[]{symbols.declaredMethod(standard, "c"), symbols.declaredMethod(enroute, "c")};
        if (searchSelectedText.getReturnType() != void.class || selectedPayload.getType() != payload
                || selectedDescriptor.getType() != descriptor || selectedPlace.getType() != symbols.type("cfts")
                || selectedKind.getType() != int.class || selectedQuery.getType() != String.class
                || recentClick.getReturnType() != void.class || rowContext.getType() != historyContext
                || recentPage.getType() != historyPage || !historyPage.isEnum() || rowDispatcher.getType() != dispatcher
                || !Activity.class.isAssignableFrom(recentActivity.getType()) || dispatchRecent.getReturnType() != void.class
                || requestProto.getReturnType() != proto || requestOrigin.getType() != origin
                || !reason.isEnum() || editModel.getType() != model || activeRequest.getType() != request
                || activeHandle.getType() != handle || !handle.isAssignableFrom(standard)
                || !handle.isAssignableFrom(enroute) || requestText.getReturnType() != String.class
                || currentText.getReturnType() != String.class || plainText.getReturnType() != boolean.class
                || canceled.getReturnType() != boolean.class || cancelRequest.getReturnType() != void.class
                || submit.getReturnType() != void.class || execute.getReturnType() != void.class
                || complete.getReturnType() != void.class || launch[0].getReturnType() != void.class
                || launch[1].getReturnType() != void.class) {
            throw new NoSuchMethodException("Unrecognized Maps submitted search contract");
        }
        editModel.setAccessible(true);
        rowContext.setAccessible(true);
        rowDispatcher.setAccessible(true);
        activeHandle.setAccessible(true);
        activeRequest.setAccessible(true);
        for (Method m : new Method[]{currentText, requestText, plainText, canceled, cancelRequest,
                complete, execute, launch[0], launch[1]}) {
            m.setAccessible(true);
        }
    }

    static NativeQueryExecution install(HostHooks hooks, HostSymbols symbols, Delegate delegate)
            throws ReflectiveOperationException {
        NativeQueryExecution bridge = new NativeQueryExecution(symbols, delegate);
        bridge.installHooks(hooks);
        return bridge;
    }

    void clear() {
        activitySession.incrementAndGet();
        next.set(null);
        lastSubmission = null;
        for (Pending pending : pendingRequests) pending.cancel();
    }

    // Maps trims the IME's committed text before storing the query in its search model.
    private static String submittedText(CharSequence text) {
        return text == null ? "" : text.toString().trim();
    }

    private void installHooks(HostHooks hooks) {
        // Install the submit observer last. Partial installation cannot arm a search.
        hooks.add(cancelRequest, "place-query-cancel", chain -> {
            Object result = chain.proceed();
            for (Pending pending : pendingRequests) {
                if (pending.flight.owner == chain.getThisObject() && pending.flight.request == chain.getArg(0)) {
                    pending.cancel();
                }
            }
            return result;
        });
        for (Method method : launch) {
            hooks.add(method, "place-query-start-" + method.getDeclaringClass().getName(), chain -> {
                        Flight flight = launching.get();
                        Object handle = chain.getThisObject();
                        if (flight != null && activeHandle.get(flight.owner) == handle
                                && activeRequest.get(flight.owner) == flight.request) {
                            Pending pending = new Pending(flight, handle, method);
                            // The native manager still owns its real cancellation handle. Only its
                            // start operation is deferred. Do not retain a libxposed Chain off-thread.
                            pendingRequests.add(pending);
                            main.post(pending::begin);
                            diagnostic("provider-request" + ids(flight, handle));
                            return null;
                        }
                        return chain.proceed();
                    });
        }
        hooks.add(execute, "place-query-execute", chain -> {
            Ticket ticket = next.get();
            Object req = chain.getArg(0);
            boolean matched = false;
            if (ticket != null && ticket.expires >= SystemClock.uptimeMillis()) {
                try {
                    boolean same = ticket.query.equals(submittedText((String) requestText.invoke(req)));
                    boolean plain = Boolean.TRUE.equals(plainText.invoke(req));
                    boolean originMatches = ticket.origin == null || ticket.origin == requestOrigin.get(requestProto.invoke(req));
                    matched = same && plain && originMatches;
                    diagnostic("execute ticket=" + id(ticket) + " manager=" + id(chain.getThisObject())
                            + " req=" + id(req) + " same=" + same + " plain=" + plain + " origin=" + originMatches);
                } catch (ReflectiveOperationException unavailable) {
                    diagnostic("request-unrecognized");
                }
            } else {
                diagnostic("execute-unarmed manager=" + id(chain.getThisObject()) + " req=" + id(req));
            }
            if (!matched || !next.compareAndSet(ticket, null)) return chain.proceed();
            Flight previous = launching.get();
            launching.set(new Flight(ticket, chain.getThisObject(), req));
            try {
                return chain.proceed();
            } finally {
                if (previous == null) launching.remove(); else launching.set(previous);
            }
        });
        // Search-history rows reach the request manager through an executor. The host puts
        // the click's unique cjbm object on crbo.w before scheduling the native request.
        hooks.add(dispatchRecent, "recent-text-request", chain -> {
            Object dispatcher = chain.getThisObject();
            if (dispatcher == clickedDispatcher.get() && chain.getArg(2) == null && chain.getArg(3) != null) {
                try {
                    Activity owner = (Activity) recentActivity.get(dispatcher);
                    // awmp.e prefers the display query set by ayqz.f on oqy.j.
                    String query = submittedText((String) chain.getArg(1));
                    if (query.isEmpty()) query = submittedText((String) chain.getArg(0));
                    Coordinates center = delegate.mainlandCenter(owner);
                    if (!query.isEmpty() && (center == null ? delegate.canAwaitCenter(owner) : center.crs == Coordinates.Crs.WGS84)) {
                        Ticket ticket = new Ticket(query, center, "RECENT_SEARCH", 0, activitySession.get(), chain.getArg(3));
                        next.set(ticket);
                        main.postDelayed(() -> next.compareAndSet(ticket, null), COMMIT_WINDOW_MS);
                        diagnostic("recent-text-armed");
                    }
                } catch (ReflectiveOperationException | RuntimeException incompatible) {
                    diagnostic("recent-text-unrecognized");
                }
            }
            return chain.proceed();
        });
        // ayyp is the SEARCH history subtype. Place cards, delete, fill, route destinations,
        // calendar events and Ask Maps each miss at least one of these two entry points.
        hooks.add(recentClick, "recent-text-click", chain -> {
            if (Looper.myLooper() != Looper.getMainLooper()) return chain.proceed();
            next.set(null);
            lastSubmission = null;
            Object row = chain.getThisObject(), dispatcher = null;
            try {
                Enum<?> page = (Enum<?>) recentPage.get(rowContext.get(row));
                if (page != null && "HOMESCREEN_SEARCH".equals(page.name())) dispatcher = rowDispatcher.get(row);
            } catch (IllegalAccessException | RuntimeException inaccessible) {
                diagnostic("recent-click-unrecognized");
            }
            Object previous = clickedDispatcher.get();
            clickedDispatcher.set(dispatcher);
            try {
                return chain.proceed();
            } finally {
                if (previous == null) clickedDispatcher.remove(); else clickedDispatcher.set(previous);
            }
        });
        // In this build SearchSuggestFragment sends only a search action here. Opening an
        // embedded place card, using the fill-arrow, or tapping the mic follows other paths.
        // O -> P -> ap -> awnr.e is synchronous, so this ticket can only match that action.
        hooks.add(searchSelectedText, "place-completion-query", chain -> {
            if (Looper.myLooper() != Looper.getMainLooper()) return chain.proceed();
            next.set(null);
            lastSubmission = null;
            Ticket ticket = null;
            try {
                ticket = selectedTextTicket(chain.getArg(0));
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                diagnostic("completion-unrecognized");
            }
            if (ticket == null) return chain.proceed();
            next.set(ticket);
            try {
                return chain.proceed();
            } finally {
                next.compareAndSet(ticket, null);
            }
        });
        hooks.add(submit, "place-query-commit", chain -> {
            boolean armed = false;
            String reason = ((Enum<?>) chain.getArg(0)).name();
            if (Looper.myLooper() == Looper.getMainLooper()
                    && ("ENTER_KEY".equals(reason) || "SEARCH_FOR_QUERY_SUGGESTION".equals(reason))) {
                try {
                    diagnostic("text-commit-observed " + reason + " controller=" + id(chain.getThisObject()));
                    TextView view = delegate.currentEditor();
                    Coordinates center = view == null ? null : delegate.mainlandCenter(view);
                    if (view == null) {
                        diagnostic("commit-without-editor");
                    } else if (center == null ? !delegate.canAwaitCenter(view) : center.crs != Coordinates.Crs.WGS84) {
                        diagnostic("commit-without-eligible-center");
                    } else {
                        String text = submittedText((String) currentText.invoke(editModel.get(chain.getThisObject())));
                        if (!text.isEmpty() && text.equals(submittedText(view.getText()))) {
                            Ticket ticket = new Ticket(text, center, reason, System.identityHashCode(view),
                                    activitySession.get());
                            Ticket previous = lastSubmission;
                            // A hardware Enter can be delivered through both the editor and its
                            // key listener in the same event. Start the same query only once.
                            if (previous != null && ticket.created - previous.created < 150
                                    && ticket.editorInstance == previous.editorInstance
                                    && ticket.reason.equals(previous.reason) && ticket.query.equals(previous.query)) {
                                diagnostic("duplicate-submit");
                                return null;
                            }
                            lastSubmission = ticket;
                            next.set(ticket);
                            main.postDelayed(() -> {
                                next.compareAndSet(ticket, null);
                                if (lastSubmission == ticket) lastSubmission = null;
                            }, COMMIT_WINDOW_MS);
                            diagnostic("typed-submit ticket=" + id(ticket));
                            armed = true;
                        } else {
                            diagnostic("commit-text-mismatch-or-empty");
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    diagnostic("editor-unrecognized");
                }
            }
            if (!armed) {
                next.set(null);
                lastSubmission = null;
            }
            return chain.proceed();
        });
    }

    private Ticket selectedTextTicket(Object selected) throws IllegalAccessException {
        Object payload = selectedPayload.get(selected);
        if (payload == null || selectedPlace.get(payload) != null) return null;
        Object descriptor = selectedDescriptor.get(payload);
        if (descriptor == null) return null;
        int kind = selectedKind.getInt(descriptor);
        diagnostic("completion-search kind=" + kind);
        // Raw kind 2 is distinguished by the host's place/cached-result selection branch.
        // Keep it and unknown types on Maps, even if they carry a printable query string.
        if (kind != 0 && kind != 1) return null;
        String query = submittedText((String) selectedQuery.get(descriptor));
        TextView view = delegate.currentEditor();
        if (query.isEmpty() || view == null) return null;
        Coordinates center = delegate.mainlandCenter(view);
        if (center == null ? !delegate.canAwaitCenter(view) : center.crs != Coordinates.Crs.WGS84) return null;
        diagnostic("completion-query-armed");
        return new Ticket(query, center, "TEXT_COMPLETION", System.identityHashCode(view), activitySession.get());
    }

    private final class Pending implements Completion {
        final Flight flight;
        final Object handle;
        final Method originalStart;
        final AtomicBoolean finished = new AtomicBoolean();
        final Runnable timeout = this::fallback;
        private Runnable cleanup; // Registered and invoked on the main thread.

        Pending(Flight flight, Object handle, Method originalStart) {
            this.flight = flight;
            this.handle = handle;
            this.originalStart = originalStart;
        }

        void begin() {
            if (finished.get()) return;
            try {
                synchronized (flight.owner) {
                    if (!isCurrent() || activitySession.get() != flight.ticket.session) {
                        diagnostic("stale-before-provider" + ids(flight, handle)
                                + " activeReq=" + id(activeRequest.get(flight.owner))
                                + " activeHandle=" + id(activeHandle.get(flight.owner)));
                        cancel();
                        return;
                    }
                }
                diagnostic("provider-begin" + ids(flight, handle));
                main.postDelayed(timeout, 16_000);
                if (!delegate.start(flight.ticket.query, flight.ticket.center, this)) fallback();
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                fallback();
            }
        }

        private boolean isCurrent() throws IllegalAccessException {
            return activeRequest.get(flight.owner) == flight.request && activeHandle.get(flight.owner) == handle;
        }

        @Override public void success(Object response) { finish(response, false); }
        @Override public void fallback() { finish(null, false); }
        @Override public void cancel() { finish(null, true); }
        @Override public void onFinished(Runnable action) {
            if (finished.get()) action.run(); else cleanup = action;
        }

        private void finish(Object response, boolean cancel) {
            if (!finished.compareAndSet(false, true)) return;
            pendingRequests.remove(this);
            main.removeCallbacks(timeout);
            main.post(() -> {
                if (cleanup != null) {
                    Runnable action = cleanup;
                    cleanup = null;
                    action.run();
                }
                synchronized (flight.owner) {
                    try {
                        if (!isCurrent()) {
                            diagnostic("stale-after-provider" + ids(flight, handle));
                            return; // Back, cancellation or a more recent host request.
                        }
                        if (cancel || activitySession.get() != flight.ticket.session) {
                            cancelRequest.invoke(flight.owner, flight.request);
                            diagnostic("native-canceled");
                        } else if (responseClass.isInstance(response)) {
                            // Null status is success in this controller. The response itself is
                            // delivered by the same path that clears the handle and notifies Maps.
                            deliver(response);
                        } else {
                            // Outside execute() so the hook proceeds normally, exactly once.
                            originalStart.invoke(handle);
                            diagnostic("google-resumed");
                        }
                    } catch (ReflectiveOperationException | RuntimeException incompatible) {
                        diagnostic("host-completion-failed");
                    }
                }
            });
        }

        private void deliver(Object response) throws ReflectiveOperationException {
            try {
                complete.invoke(flight.owner, response, null, false);
                diagnostic("provider-delivered");
            } catch (InvocationTargetException failure) {
                // The native controller clears its handle *before* decoding the response. If
                // the decoder rejected a row, the old handle is now canceled. Re-enter the
                // controller to create a fresh native handle, but only before anyone has
                // replaced/canceled this request or received a completion notification.
                Throwable cause = failure.getCause();
                boolean decoderFailed = false;
                if (cause instanceof RuntimeException) {
                    for (StackTraceElement frame : cause.getStackTrace()) {
                        if (decodeResponse.getDeclaringClass().getName().equals(frame.getClassName())
                                && decodeResponse.getName().equals(frame.getMethodName())) {
                            decoderFailed = true;
                            break;
                        }
                    }
                }
                if (!decoderFailed || activeRequest.get(flight.owner) != null || activeHandle.get(flight.owner) != null
                        || Boolean.TRUE.equals(canceled.invoke(flight.request)) || next.get() != null) throw failure;
                execute.invoke(flight.owner, flight.request);
                diagnostic("decoder-google-resumed");
            }
        }
    }

    private static void diagnostic(String stage) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, stage);
    }

    private static String id(Object o) { return Integer.toHexString(System.identityHashCode(o)); }

    private static String ids(Flight f, Object handle) {
        return " manager=" + id(f.owner) + " req=" + id(f.request) + " handle=" + id(handle);
    }
}
