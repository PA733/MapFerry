package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Divert only a published, online-capable standard search. Maps owns the request and cancellation. */
final class NativeQueryExecution {
    interface Delegate {
        boolean start(Activity owner, String query, long fixDeadline, Completion completion);
    }

    interface Completion {
        void success(Object response);
        void fallback();
        void cancel();
        void onFinished(Runnable action);
        void whileCurrent(Runnable action);
    }

    private final Delegate delegate;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicInteger session = new AtomicInteger();
    private final Map<Object, Pending> pending = new IdentityHashMap<>();
    private final ThreadLocal<Object> originalOnly = new ThreadLocal<>();
    private final Class<?> managerType, responseType;
    private final Method start, proto, plain, serialize, receive, cancel, canceled, execute, decoder;
    private final Field handleCallback, managerCallback, activeRequest, activeHandle, keyword;
    private final Field transportMode, networkPolicy, stopped, requestListener;
    private final Method networkAvailable, requestText;
    private final Field outgoing, origin, options, selectionType;
    private final Field presentationActivity, loadingRequestRef, heldRequestValue;
    private final Method primaryFragment;
    private final Object primarySlot;

    private NativeQueryExecution(HostSymbols s, Delegate delegate) throws ReflectiveOperationException {
        this.delegate = delegate;
        managerType = s.type("awnr");
        responseType = s.type("crbs");
        Class<?> standard = s.type("awnt"), request = s.type("awmp"), protocol = s.type("crbo");
        start = s.declaredMethod(standard, "c");
        presentationActivity = s.declaredField(s.type("awfz"), "i");
        Class<?> slot = s.type("oaa");
        primarySlot = s.field(slot, "a").get(null);
        primaryFragment = s.method(presentationActivity.getType(), "Q", slot);
        loadingRequestRef = s.declaredField(s.type("awfy"), "ap");
        heldRequestValue = s.declaredField(loadingRequestRef.getType(), "c");
        if (!primaryFragment.getReturnType().isAssignableFrom(loadingRequestRef.getDeclaringClass())
                || !Activity.class.isAssignableFrom(presentationActivity.getType())
                || heldRequestValue.getType() != java.io.Serializable.class
                || Modifier.isStatic(heldRequestValue.getModifiers()) || !slot.isInstance(primarySlot)) {
            throw new NoSuchMethodException("Unsupported Maps request destination");
        }
        presentationActivity.setAccessible(true);
        loadingRequestRef.setAccessible(true);
        primaryFragment.setAccessible(true);
        heldRequestValue.setAccessible(true);
        transportMode = HostSymbols.finalField(standard, int.class);
        stopped = HostSymbols.mutableField(standard, boolean.class);
        requestListener = s.declaredField(request, "h");
        if (!requestListener.getType().isInterface() || Modifier.isStatic(requestListener.getModifiers())) {
            throw new NoSuchFieldException("Unsupported Maps response listener");
        }
        requestListener.setAccessible(true);
        Class<?> network = s.type("axkb");
        networkPolicy = HostSymbols.finalField(standard, network);
        networkAvailable = s.declaredMethod(network, "q");
        if (!network.isInterface() || networkAvailable.getReturnType() != boolean.class) {
            throw new NoSuchMethodException("Unsupported Maps transport policy");
        }
        networkAvailable.setAccessible(true);
        proto = s.declaredMethod(request, "d");
        plain = s.declaredMethod(request, "h");
        requestText = s.declaredMethod(request, "e");
        keyword = s.field(protocol, "e");
        outgoing = s.declaredField(standard, "r");
        outgoing.setAccessible(true);
        origin = s.field(protocol, "w");
        options = HostSymbols.mutableField(request, s.type("oqy"));
        selectionType = s.field(s.type("oqy"), "r");
        serialize = s.method(s.type("cnrh"), "toByteArray");
        execute = s.declaredMethod(managerType, "e", request);
        cancel = s.declaredMethod(managerType, "a", request);
        canceled = s.method(request, "l");
        decoder = s.declaredMethod(request, "f", responseType, Application.class, s.type("axlv"));
        Method complete = s.declaredMethod(managerType, "c", responseType, s.type("io.grpc.Status$Code"), boolean.class);
        managerCallback = callbackField(managerType, complete);
        handleCallback = HostSymbols.finalField(standard, managerCallback.getType());
        receive = managerCallback.getType().getDeclaredMethods()[0];
        activeRequest = s.declaredField(managerType, "k");
        activeHandle = s.declaredField(managerType, "j");
        if (start.getReturnType() != void.class || proto.getReturnType() != protocol
                || outgoing.getType() != protocol || origin.getType() != s.type("cjbm")
                || selectionType.getType() != int.class
                || requestText.getReturnType() != String.class || keyword.getType() != String.class || plain.getReturnType() != boolean.class
                || serialize.getReturnType() != byte[].class || activeRequest.getType() != request
                || !activeHandle.getType().isAssignableFrom(standard) || canceled.getReturnType() != boolean.class
                || cancel.getReturnType() != void.class || execute.getReturnType() != void.class) {
            throw new NoSuchMethodException("Unsupported standard request contract");
        }
        for (Method m : new Method[]{start, proto, plain, requestText, serialize, receive, cancel, canceled, execute}) m.setAccessible(true);
        activeRequest.setAccessible(true);
        activeHandle.setAccessible(true);
    }

    private static Field callbackField(Class<?> manager, Method complete) throws NoSuchFieldException {
        Field result = null;
        for (Field f : manager.getDeclaredFields()) {
            Class<?> type = f.getType();
            if (!Modifier.isFinal(f.getModifiers()) || Modifier.isStatic(f.getModifiers()) || !type.isInterface()) continue;
            Method[] methods = type.getDeclaredMethods();
            if (methods.length != 1 || !Modifier.isAbstract(methods[0].getModifiers())
                    || methods[0].getReturnType() != void.class
                    || !Arrays.equals(methods[0].getParameterTypes(), complete.getParameterTypes())) continue;
            if (result != null) throw new NoSuchFieldException("Ambiguous response callback");
            result = f;
        }
        if (result == null) throw new NoSuchFieldException("Missing response callback");
        result.setAccessible(true);
        return result;
    }

    static NativeQueryExecution install(HostHooks hooks, HostSymbols symbols, Delegate delegate)
            throws ReflectiveOperationException {
        NativeQueryExecution bridge = new NativeQueryExecution(symbols, delegate);
        hooks.add(bridge.start, "standard-place-transport", chain -> {
            if (bridge.divert(chain.getThisObject())) return null;
            return chain.proceed();
        });
        return bridge;
    }

    private boolean terminal(Object handle) throws IllegalAccessException {
        // The host's cancel/success methods write this latch under the handle monitor.
        synchronized (handle) { return stopped.getBoolean(handle); }
    }

    private boolean mayGoOnline(Object handle) throws ReflectiveOperationException {
        int mode = transportMode.getInt(handle);
        // Mode 2 selects only the online API. Mode 1 can start it if this handle's
        // own policy allows it. Mode 3 and unknown policies proceed in the host.
        return mode == 2 || (mode == 1 && (boolean)networkAvailable.invoke(networkPolicy.get(handle)));
    }

    private boolean divert(Object handle) {
        if (originalOnly.get() == handle) return false;
        try {
            Object callback = handleCallback.get(handle);
            if (callback == null) return false;
            Object owner = HostSymbols.finalField(callback.getClass(), managerType).get(callback);
            // The manager publishes and starts its new handle inside its monitor.
            // A caller that does not own it must not acquire it while holding this handle.
            if (owner == null || !Thread.holdsLock(owner)) return false;
            Object request = activeRequest.get(owner);
            if (activeHandle.get(owner) != handle || managerCallback.get(owner) != callback
                    || request == null || originalOnly.get() == request || !(boolean) plain.invoke(request)
                    || !mayGoOnline(handle)) return false;
            Object message = proto.invoke(request);
            Object source = origin.get(message);
            // The history dispatcher puts the click-specific origin in the request *before*
            // scheduling it. Do not match by keyword/time or let a different handle claim it.
            if (source == null || message != outgoing.get(handle)) return false;
            String text = ((String) requestText.invoke(request)).trim();
            if (text.isEmpty() || text.codePointCount(0, text.length()) > 80) return false;
            Object flags = options.get(request);
            Object listener = requestListener.get(request);
            if (flags == null || !presentationActivity.getDeclaringClass().isInstance(listener)) return false;
            KeywordRequestShape.Action action = KeywordRequestShape.action((byte[]) serialize.invoke(message),
                    selectionType.getInt(flags));
            if (action == null || (action != KeywordRequestShape.Action.RECENT
                    && !text.equals(((String) keyword.get(message)).trim()))) return false;
            if (terminal(handle) || (boolean) canceled.invoke(request)) return true;
            synchronized (pending) {
                if (pending.containsKey(handle)) return true;
                Pending job = new Pending(owner, callback, handle, request, listener, text, session.get());
                pending.put(handle, job);
                // A single key event can start two different handles. The manager cancels
                // the first during the same event. Check ownership before opening any IPC.
                if (!main.postDelayed(job::begin, action == KeywordRequestShape.Action.KEYBOARD ? 150 : 0)) {
                    pending.remove(handle);
                    return false;
                }
            }
            log("transport-deferred " + action);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            log("transport-pass " + unavailable.getClass().getSimpleName());
            return false;
        }
    }

    void clear() {
        session.incrementAndGet();
        Pending[] outstanding;
        synchronized (pending) {
            outstanding = pending.values().toArray(new Pending[0]);
        }
        for (Pending job : outstanding) job.cancel();
    }

    private final class Pending implements Completion {
        final Object owner, callback, handle, request, listener;
        final String text;
        final int epoch;
        final long started = SystemClock.uptimeMillis();
        final Runnable tick = this::check;
        boolean closed;  // All lifecycle operations below run on the main looper.
        Runnable cleanup;
        boolean hadDestination, lostDestination;

        Pending(Object owner, Object callback, Object handle, Object request, Object listener, String text, int epoch) {
            this.owner = owner;
            this.callback = callback;
            this.handle = handle;
            this.request = request;
            this.listener = listener;
            this.text = text;
            this.epoch = epoch;
        }

        boolean destinationLost() throws ReflectiveOperationException {
            // The native request listener owns the activity's presentation registry. Sample
            // its current destination on the main looper. Only a positive request identity
            // establishes ownership. A loading destination can legitimately be replaced by another
            // instance that binds the same request.
            if (lostDestination) return true;
            Object activity = presentationActivity.get(listener);
            Object top = activity == null ? null : primaryFragment.invoke(activity, primarySlot);
            Object holder = loadingRequestRef.getDeclaringClass().isInstance(top) ? loadingRequestRef.get(top) : null;
            // The public holder getter waits for readiness. Read its verified backing value
            // under the same monitor without waiting for a pending fragment transaction.
            Object bound = null;
            if (holder != null) synchronized (holder) { bound = heldRequestValue.get(holder); }
            if (bound == request) {
                hadDestination = true;
            } else if (hadDestination) {
                lostDestination = true;
            }
            return lostDestination;
        }

        boolean current() throws ReflectiveOperationException {
            return activeHandle.get(owner) == handle && activeRequest.get(owner) == request
                    && requestListener.get(request) == listener && !terminal(handle) && !destinationLost();
        }

        void begin() {
            if (closed) return;
            check();
            if (closed) return;
            try {
                Activity activity = (Activity) presentationActivity.get(listener);
                // The hardware-key coalescing interval counts toward the 2.5 s location budget.
                if (!delegate.start(activity, text, started + 2500, this)) fallback();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                fallback();
            }
        }

        void check() {
            if (closed) return;
            try {
                synchronized (owner) {
                    if (!current() || epoch != session.get() || (boolean)canceled.invoke(request)) {
                        cancel();
                        return;
                    }
                }
                if (SystemClock.uptimeMillis() - started >= 16_000) fallback();
                else main.postDelayed(tick, 200);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                fallback();
            }
        }

        @Override public void whileCurrent(Runnable action) {
            if (closed) return;
            synchronized (owner) {
                try {
                    if (epoch != session.get() || !current() || (boolean)canceled.invoke(request)) {
                        cancel();
                        return;
                    }
                    if (!mayGoOnline(handle)) {
                        fallback();
                        return;
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                    fallback();
                    return;
                }
                action.run();
            }
        }

        @Override public void onFinished(Runnable action) {
            if (closed) action.run();
            else cleanup = action;
        }

        @Override public void cancel() { finish(null, true); }
        @Override public void fallback() { finish(null, false); }
        @Override public void success(Object response) { finish(response, false); }

        void finish(Object response, boolean cancelOnly) {
            if (closed) return;
            closed = true;
            synchronized (pending) { pending.remove(handle); }
            main.removeCallbacks(tick);
            if (cleanup != null) {
                try {
                    cleanup.run();
                } catch (RuntimeException failure) {
                    log("transport-cleanup-failed " + failure.getClass().getSimpleName());
                }
            }
            synchronized (owner) {
                try {
                    // Even if the owner has not yet cleared both slots, qM() may have
                    // notified the request listener already. Do not send a second cancellation.
                    boolean pair = activeHandle.get(owner) == handle && activeRequest.get(owner) == request;
                    Object liveListener = requestListener.get(request);
                    boolean sameListener = liveListener == listener;
                    boolean dead = terminal(handle);
                    boolean requestCanceled = (boolean)canceled.invoke(request);
                    if (!pair || dead || requestCanceled || liveListener == null || lostDestination) {
                        log("transport-stale-discard");
                        return;
                    }
                    if (!sameListener) {
                        // A still-current job was adopted by a new listener. Resume native
                        // processing without delivering the previous conversion or canceling the adopter.
                        if (epoch == session.get()) resumeNative();
                        return;
                    }
                    boolean deliverable;
                    try {
                        if (destinationLost()) {
                            log("transport-stale-discard");
                            return;
                        }
                        deliverable = responseType.isInstance(response) && mayGoOnline(handle);
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                        // A lost policy or presentation accessor must not strand a still-owned,
                        // deferred request. Only Maps can complete it safely now.
                        deliverable = false;
                    }
                    if (cancelOnly || epoch != session.get()) {
                        cancel.invoke(owner, request);
                        log("transport-canceled");
                    } else if (deliverable) {
                        // Claim the same latch as native success while owning both the active
                        // request and this unstarted handle. Release the handle BEFORE the callback.
                        synchronized (handle) {
                            if (stopped.getBoolean(handle)) return;
                            stopped.setBoolean(handle, true);
                        }
                        deliver(response);
                    } else {
                        resumeNative();
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                    log("transport-finish-failed " + failure.getClass().getSimpleName());
                }
            }
        }

        void resumeNative() throws ReflectiveOperationException {
            synchronized (handle) {
                if (stopped.getBoolean(handle)) return;
                replay(handle, start, handle);
            }
            log("transport-google-resumed");
        }

        void deliver(Object response) throws ReflectiveOperationException {
            try {
                receive.invoke(callback, response, null, false);
                log("transport-provider-delivered");
            } catch (InvocationTargetException failed) {
                Throwable cause = failed.getCause();
                if (cause instanceof RuntimeException && activeRequest.get(owner) == null
                        && activeHandle.get(owner) == null && !(boolean)canceled.invoke(request)) {
                    for (StackTraceElement f : cause.getStackTrace()) {
                        if (decoder.getDeclaringClass().getName().equals(f.getClassName()) && decoder.getName().equals(f.getMethodName())) {
                            // The host cleared its native handle before decoding. Reissue the
                            // same request with interception bypassed through its new handle.
                            replay(request, execute, owner, request);
                            log("transport-decoder-google-resumed");
                            return;
                        }
                    }
                }
                throw failed;
            }
        }
    }

    private void replay(Object identity, Method method, Object receiver, Object... args)
            throws ReflectiveOperationException {
        Object previous = originalOnly.get();
        originalOnly.set(identity);
        try {
            method.invoke(receiver, args);
        } finally {
            if (previous == null) originalOnly.remove();
            else originalOnly.set(previous);
        }
    }

    private static void log(String stage) {
        if (Log.isLoggable("MapsBridgeQuery", Log.DEBUG)) Log.d("MapsBridgeQuery", stage);
    }
}
