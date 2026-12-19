package com.ypemc.mapferry.hook;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import com.ypemc.mapferry.ipc.PlaceAliasStore;
import com.ypemc.mapferry.ipc.SearchClient;

/** Routes a Maps ordinary place-details request before its local and online legs start. */
final class NativeDetailTransport {
    private static final String TAG = "MapsBridgeDetail";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadLocal<Object> nativeStart = new ThreadLocal<>();
    private final Map<Object, Pending> pending = new IdentityHashMap<>();
    private final Context context;
    private final BooleanSupplier mainlandForeground;
    private final NativeDetailIdentity identity;
    private final NativePlaceResponse responses;
    private Consumer<Object> rowConsumer;
    interface Arrival {
        void attach(Object transport, Object request, Object binding);
    }
    private volatile Arrival arrivals;
    private final Method start, stop, finish, allowsOnline, encode, parse, accept, detach;
    private final Constructor<?> nativeOnlineCallback;
    private final Field request, terminal, onlinePolicy, callback, sink, decoder, manager, key,
            registered, attached, onlineLeg, localLeg, status, rows, responseRow, detailBits, completeRow;
    private final Object defaultDetail, unavailable;
    private final Method loadRow, model, title, toolbar, address, position, feature;
    private final Constructor<?> builder;
    private final Field latitude, longitude, high, low;

    private NativeDetailTransport(HostSymbols s, Context context, NativePlaceResponse responses,
                                  BooleanSupplier mainlandForeground) throws ReflectiveOperationException {
        this.context = context.getApplicationContext();
        this.mainlandForeground = mainlandForeground;
        this.responses = responses;
        Class<?> handle = s.type("atlo"), req = s.type("cfts"), detail = s.type("cftt");
        Class<?> code = s.type("io.grpc.Status$Code"), online = s.type("atlm"), delegate = s.type("bvzz");
        Class<?> row = s.type("cqyu"), place = s.type("ooi"), placeBuilder = s.type("ool");
        Class<?> proto = s.type("cnrh"), point = s.type("bkas"), pair = s.type("bkal");
        identity = new NativeDetailIdentity(s);
        request = accessible(s, handle, "m");
        terminal = s.field(handle, "i");
        onlinePolicy = accessible(s, handle, "l");
        allowsOnline = s.method(onlinePolicy.getType(), "q");
        callback = s.field(handle, "j");
        sink = s.field(delegate, "b");
        decoder = s.field(delegate, "c");
        Class<?> subscriber = s.type("asya");
        manager = s.field(subscriber, "c");
        key = s.field(subscriber, "a");
        registered = s.field(s.type("asyb"), "g");
        detach = s.declaredMethod(subscriber, "c");
        detach.setAccessible(true);
        attached = accessible(s, s.type("atlq"), "e");
        onlineLeg = accessible(s, handle, "p");
        localLeg = accessible(s, handle, "q");
        status = s.field(handle, "f");
        start = s.method(handle, "c");
        stop = s.method(handle, "a");
        finish = s.method(handle, "b");
        nativeOnlineCallback = s.constructor(online, handle);
        accept = s.method(online, "a", detail, code);
        unavailable = s.enumValue("io.grpc.Status$Code", "UNAVAILABLE");
        rows = s.field(s.type("crbs"), "d");
        defaultDetail = s.field(detail, "a").get(null);
        detailBits = s.field(detail, "b");
        responseRow = s.field(detail, "c");
        completeRow = s.field(row, "S");
        encode = s.method(proto, "toByteArray");
        parse = s.method(proto, "parseFrom", proto, byte[].class);
        builder = placeBuilder.getConstructor();
        loadRow = s.method(placeBuilder, "N", row);
        model = s.method(placeBuilder, "a");
        title = s.method(place, "aQ");
        toolbar = s.method(place, "bq", boolean.class);
        address = s.method(place, "bF");
        position = s.method(place, "u");
        latitude = s.field(point, "a");
        longitude = s.field(point, "b");
        feature = s.method(place, "t");
        high = s.field(pair, "b");
        low = s.field(pair, "c");
        if (request.getType() != req || callback.getType() != delegate || status.getType() != code
                || responseRow.getType() != row || allowsOnline.getReturnType() != boolean.class) {
            throw new NoSuchFieldException("Unexpected ordinary details transport");
        }
    }

    private static Field accessible(HostSymbols s, Class<?> owner, String name) throws NoSuchFieldException {
        Field f = s.declaredField(owner, name);
        f.setAccessible(true);
        return f;
    }

    static NativeDetailTransport install(HostHooks hooks, HostSymbols symbols, Context context,
                                         NativePlaceResponse responses, BooleanSupplier mainlandForeground)
            throws ReflectiveOperationException {
        NativeDetailTransport bridge = new NativeDetailTransport(symbols, context, responses, mainlandForeground);
        hooks.add(bridge.start, "ordinary-place-detail-transport", chain ->
                bridge.divert(chain.getThisObject()) ? null : chain.proceed());
        return bridge;
    }

    private boolean divert(Object handle) throws ReflectiveOperationException {
        if (nativeStart.get() == handle) return false;
        Object proto = request.get(handle);
        boolean local = identity.requiresDispatch(proto);
        Arrival arrival = arrivals;
        if (!local && arrival == null) return false;
        if (!local) {
            Object transport = callback.get(handle), listener = sink.get(transport);
            if (manager.getDeclaringClass().isInstance(listener)) arrival.attach(transport, proto, key.get(listener));
            return false;
        }
        // The host can start a handle on a worker. Never acquire the manager monitor at this hook.
        synchronized (pending) {
            if (pending.containsKey(handle)) return true;
            Pending job = new Pending(handle, proto);
            if (arrival != null && job.indexed) arrival.attach(callback.get(handle), proto, job.publicationKey);
            pending.put(handle, job);
            if (main.post(job::begin)) return true;
            pending.remove(handle);
        }
        stop.invoke(handle);
        return true;
    }

    /** Called on the main looper when the foreground Maps activity pauses. */
    void clear() {
        for (Pending job : jobs()) job.cancel();
    }

    private Pending[] jobs() {
        synchronized (pending) { return pending.values().toArray(new Pending[0]); }
    }

    void onArrival(Arrival handler) { arrivals = handler; }

    void onRow(Consumer<Object> consumer) {
        rowConsumer = consumer;
    }

    /** Build an immutable cftt with the same feature identity as the selected search row. */
    Object detailResponse(SearchClient.Result place) throws ReflectiveOperationException {
        if (place.alias == null) throw new IllegalArgumentException("Missing issued alias");
        Object search = responses.build(place.name, Collections.singletonList(place), 0, 0, false);
        Object source = ((List<?>) rows.get(search)).get(0);
        byte[] encoded = (byte[]) encode.invoke(source);
        NativePlaceResponse.Wire row = new NativePlaceResponse.Wire();
        row.write(encoded, 0, encoded.length);
        NativeDetailFields.append(row, place);
        row.integer(16, 1);  // cqyu.S -> ool.g -> ooi.c (details already present)
        NativePlaceResponse.Wire message = new NativePlaceResponse.Wire();
        message.message(1, row);
        Object result = parse.invoke(null, defaultDetail, message.toByteArray());
        Object decoded = responseRow.get(result);
        if ((detailBits.getInt(result) & 1) == 0 || decoded == null || !completeRow.getBoolean(decoded)) {
            throw new IllegalStateException("No native detail row");
        }
        Object b = builder.newInstance();
        loadRow.invoke(b, decoded);  // Same placemark load used by atlq.b(cftt).
        Object placeModel = model.invoke(b);
        Object id = feature.invoke(placeModel), geo = position.invoke(placeModel);
        List<String> lines = place.address == null || place.address.isEmpty()
                ? Collections.emptyList() : Collections.singletonList(place.address);
        if (id == null || high.getLong(id) != place.alias.high || low.getLong(id) != place.alias.low
                || !place.name.equals(title.invoke(placeModel)) || !place.name.equals(toolbar.invoke(placeModel, true))
                || !lines.equals(address.invoke(placeModel)) || geo == null
                // Submeter tolerance includes native point normalization at the antimeridian.
                || !(Math.abs(latitude.getDouble(geo) - place.latitude) <= 1e-6)
                || !(Math.abs(Math.IEEEremainder(longitude.getDouble(geo) - place.longitude, 360)) <= 1e-6)) {
            throw new IllegalStateException("Native detail model did not preserve the provider row");
        }
        if (rowConsumer != null) rowConsumer.accept(decoded);
        return result;
    }

    // A tapped home result carries the action generated by Maps, distinct from
    // background detail prefetches. Neither the text nor coordinates prove a tap.
    private boolean openedSuggestion(Object proto) {
        try {
            byte[] bytes = (byte[]) encode.invoke(proto);
            if (bytes == null || bytes.length > 256 * 1024) return false;
            NativeProto.Message origin = new NativeProto.Message(ByteBuffer.wrap(bytes)).message(9);
            return origin.integer(12, 0) == 4 && origin.message(4).integer(2, -1) == 6986
                    && origin.integer(7, 0) == 0;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        }
    }

    private final class Pending implements NativeDetailIdentity.Lookup, NativeDetailIdentity.Callback {
        final Object handle, proto, subscriber, publicationLock, publicationKey;
        final boolean indexed;
        final long deadline = SystemClock.uptimeMillis() + 25_000;
        final Runnable watch = this::check;
        boolean fetchingOnline, closed, sawPublication;
        SearchClient.Result localMarker;
        Runnable routerCancel;

        Pending(Object handle, Object proto) throws IllegalAccessException {
            this.handle = handle;
            this.proto = proto;
            Object delegate = callback.get(handle);
            subscriber = sink.get(delegate);
            indexed = manager.getDeclaringClass().isInstance(subscriber);
            publicationLock = indexed ? manager.get(subscriber) : decoder.get(delegate);
            publicationKey = indexed ? key.get(subscriber) : null;
        }

        boolean published() throws IllegalAccessException {
            return indexed ? ((Map<?, ?>) registered.get(publicationLock)).get(publicationKey) == handle
                    : attached.get(publicationLock) == handle;
        }

        boolean eligible() throws ReflectiveOperationException {
            return mainlandForeground.getAsBoolean() && (boolean) allowsOnline.invoke(onlinePolicy.get(handle));
        }

        void begin() {
            if (closed) return;
            try {
                synchronized (publicationLock) {
                    synchronized (handle) {
                        if (terminal.getBoolean(handle) || onlineLeg.get(handle) != null || localLeg.get(handle) != null) {
                            close();
                            return;
                        }
                        if (!published()) {
                            // asyb.h calls start before f publishes to its map or g attaches the handle.
                            // f holds this same manager lock during publication, so a missing indexed
                            // handle here has already been replaced. g publishes under the decoder lock.
                            if (indexed || SystemClock.uptimeMillis() >= deadline) cancel();
                            else main.postDelayed(this::begin, 25);
                            return;
                        }
                        sawPublication = true;
                    }
                }
                main.postDelayed(watch, 200);
                routerCancel = identity.dispatch(proto, this, this);
            } catch (ReflectiveOperationException | RuntimeException failure) {
                Log.w(TAG, "detail-start-failed " + failure.getClass().getSimpleName());
                onUnavailable();
            }
        }

        void check() {
            if (closed) return;
            try {
                synchronized (publicationLock) {
                    synchronized (handle) {
                        if (terminal.getBoolean(handle) || !published()) { cancel(); return; }
                    }
                }
                if (SystemClock.uptimeMillis() >= deadline) { onUnavailable(); return; }
                if (fetchingOnline && !eligible()) {
                    // Stop the supplier call. Recheck the candidate locally so a genuine miss
                    // can still use Maps' own offline backend.
                    if (routerCancel != null) routerCancel.run();
                    routerCancel = identity.dispatch(proto, this, this);
                }
                if (!closed) main.postDelayed(watch, 200);
            } catch (ReflectiveOperationException | RuntimeException failure) {
                onUnavailable();
            }
        }

        @Override public Runnable resolve(long h, long l, SearchClient.AliasListener cb) {
            return SearchClient.resolveAlias(context, h, l, cb);
        }

        @Override public Runnable fetch(long h, long l, SearchClient.DetailListener cb) {
            try {
                fetchingOnline = eligible();
            } catch (ReflectiveOperationException | RuntimeException unavailablePolicy) {
                fetchingOnline = false;
            }
            if (fetchingOnline) return SearchClient.fetchAliasDetails(context, h, l, openedSuggestion(proto), cb);
            return resolve(h, l, new SearchClient.AliasListener() {
                public void onUnavailable() { cb.onUnavailable(); }
                @Override public void onMapPlace(PlaceAliasStore.PlaceRef ref, SearchClient.Result snapshot) {
                    localMarker = snapshot;
                    cb.onResult(snapshot);
                }
                public void onResolved(PlaceAliasStore.PlaceRef ref) {
                    if (ref == null) cb.onMissing();
                    else cb.onUnavailable();
                }
            });
        }

        void close() {
            if (closed) return;
            closed = true;
            synchronized (pending) { pending.remove(handle); }
            main.removeCallbacks(watch);
            if (routerCancel != null) routerCancel.run();
        }

        void cancel() {
            if (closed) return;
            close();
            try {
                synchronized (publicationLock) {
                    synchronized (handle) {
                        stop.invoke(handle);
                        if (indexed && published()) detach.invoke(subscriber);
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException failure) {
                Log.w(TAG, "detail-cancel-failed " + failure.getClass().getSimpleName());
            }
        }

        @Override public void onPassThrough() { deliver(null, true); }
        @Override public void onUnavailable() { deliver(null, false); }
        @Override public void onOwned(SearchClient.Result row) {
            if (closed) return;
            try { deliver(row == localMarker || eligible() ? detailResponse(row) : null, false); }
            catch (ReflectiveOperationException | RuntimeException failure) {
                Log.w(TAG, "detail-response-invalid " + failure.getClass().getSimpleName());
                onUnavailable();
            }
        }

        void deliver(Object result, boolean resume) {
            if (closed) return;
            close();
            try {
                synchronized (publicationLock) {
                    synchronized (handle) {
                        if (terminal.getBoolean(handle)) return;
                        if (!sawPublication || !published()) { stop.invoke(handle); return; }
                        if (resume) {
                            nativeStart.set(handle);
                            try { start.invoke(handle); }
                            finally { nativeStart.remove(); }
                        } else if (result != null) {
                            // atlm.a(cftt,null) -> atlo.e / b() -> a() latches terminal, then bvzz.e.
                            accept.invoke(nativeOnlineCallback.newInstance(handle), result, null);
                            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "provider-detail-delivered");
                        } else {
                            // No backend leg started. Complete the host's error branch immediately.
                            status.set(handle, unavailable);
                            finish.invoke(handle);
                        }
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException failure) {
                // The native consumer may already have entered its callback. Never replay it.
                Log.w(TAG, "detail-completion-failed " + failure.getClass().getSimpleName());
            }
        }
    }
}
