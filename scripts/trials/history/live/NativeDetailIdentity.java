package cn.mapsbridge.hook;

import android.content.Context;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.Supplier;

import cn.mapsbridge.ipc.PlaceAliasStore;
import cn.mapsbridge.ipc.SearchClient;

/** Request identity boundary for the Maps 26.49 cfts detail protocol. */
final class NativeDetailIdentity {
    interface Lookup {
        Runnable fetch(long high, long low, SearchClient.DetailListener listener);
        Runnable resolve(long high, long low, SearchClient.AliasListener listener);
    }

    interface Callback {
        void onPassThrough();
        void onOwned(SearchClient.Result place);
        void onUnavailable();
    }

    private static final Runnable DONE = () -> {};
    private static final Pair MALFORMED = new Pair(0, 0);
    private final Class<?> requestType;
    private final Field requestBits, rootId, reference, referenceBits, identifier, identifierBits, nestedId;
    private final Method parse;
    private final Field highBits, lowBits;

    NativeDetailIdentity(ClassLoader host) throws ReflectiveOperationException {
        requestType = host.loadClass("cfts");
        requestBits = requestType.getField("b");
        rootId = requestType.getField("d");
        reference = requestType.getField("f");
        referenceBits = reference.getType().getField("b");
        identifier = reference.getType().getField("c");
        identifierBits = identifier.getType().getField("b");
        nestedId = identifier.getType().getField("c");
        Class<?> feature = host.loadClass("bkal");
        parse = feature.getMethod("f", String.class);
        highBits = feature.getField("b");
        lowBits = feature.getField("c");
        if (requestBits.getType() != int.class || referenceBits.getType() != int.class
                || identifierBits.getType() != int.class
                || rootId.getType() != String.class || nestedId.getType() != String.class
                || highBits.getType() != long.class || lowBits.getType() != long.class
                || parse.getReturnType() != feature) throw new NoSuchFieldException("Unsupported detail ID");
    }

    private static final class Pair {
        final long high, low;
        Pair(long high, long low) { this.high = high; this.low = low; }
        boolean matches(Pair other) { return other != null && high == other.high && low == other.low; }
    }

    private static boolean candidate(Pair id) {
        return id != null && id.low != 0 && PlaceAliasStore.hasAliasPrefix(id.high);
    }

    private Pair readId(Object value) throws ReflectiveOperationException {
        Object id = parse.invoke(null, (String) value);
        if (id == null) return MALFORMED;
        long high = highBits.getLong(id), low = lowBits.getLong(id);
        if (low == 0) return high == 0 ? null : MALFORMED;
        return new Pair(high, low);
    }

    private Pair outer(Object request) throws ReflectiveOperationException {
        return (requestBits.getInt(request) & 1) == 0 ? null : readId(rootId.get(request));
    }

    private Pair nested(Object request) throws ReflectiveOperationException {
        if ((requestBits.getInt(request) & 4) == 0) return null;
        Object ref = reference.get(request);
        if (ref == null) return MALFORMED;
        if ((referenceBits.getInt(ref) & 1) == 0) return null;
        Object id = identifier.get(ref);
        if (id == null) return MALFORMED;
        return (identifierBits.getInt(id) & 1) == 0 ? null : readId(nestedId.get(id));
    }

    boolean requiresDispatch(Object request) throws ReflectiveOperationException {
        return requestType.isInstance(request) && (candidate(outer(request)) || candidate(nested(request)));
    }

    /** Start, receive results and cancel on the main thread, as required by SearchClient. */
    Runnable dispatch(Object request, Context context, Callback callback) {
        return dispatch(request, new Lookup() {
            public Runnable fetch(long high, long low, SearchClient.DetailListener listener) {
                return SearchClient.fetchAliasDetails(context, high, low, listener);
            }
            public Runnable resolve(long high, long low, SearchClient.AliasListener listener) {
                return SearchClient.resolveAlias(context, high, low, listener);
            }
        }, callback);
    }

    Runnable dispatch(Object request, Lookup lookup, Callback callback) {
        Pair outer = null, inner = null;
        try {
            if (requestType.isInstance(request)) {
                outer = outer(request);
                inner = nested(request);
            }
        } catch (ReflectiveOperationException unavailable) {
            callback.onUnavailable();
            return DONE;
        }
        if (!candidate(outer) && !candidate(inner)) {
            callback.onPassThrough();
            return DONE;
        }
        Pending call = new Pending(lookup, callback);
        Pair first = candidate(outer) ? outer : inner;
        if (outer != null && inner != null && !outer.matches(inner)) {
            // A corrupt record may mix a native ID with an owned alias. Check ownership locally
            // before returning it to Maps, without requesting either place from its provider.
            call.checkConflict(first, candidate(outer) && candidate(inner) ? inner : null);
        } else {
            call.fetch(first);
        }
        return call;
    }

    private static final class Pending implements Runnable {
        final Lookup lookup;
        Callback callback;
        Runnable cancel;
        int attempt;

        Pending(Lookup lookup, Callback callback) { this.lookup = lookup; this.callback = callback; }

        Callback take(int ticket) {
            if (attempt != ticket) return null;
            Callback receiver = callback;
            callback = null;
            cancel = null;
            return receiver;
        }

        void unavailable(int ticket) {
            Callback receiver = take(ticket);
            if (receiver != null) receiver.onUnavailable();
        }

        void pass(int ticket) {
            Callback receiver = take(ticket);
            if (receiver != null) receiver.onPassThrough();
        }

        void start(int ticket, Supplier<Runnable> request) {
            // A lookup can complete inline or start the next exact-pair lookup before returning.
            try {
                Runnable handle = request.get();
                if (callback != null && attempt == ticket) cancel = handle;
            } catch (RuntimeException failure) {
                if (callback == null || attempt != ticket) throw failure;
                unavailable(ticket);
            }
        }

        void fetch(Pair id) {
            int ticket = ++attempt;
            start(ticket, () -> lookup.fetch(id.high, id.low, new SearchClient.DetailListener() {
                public void onMissing() { pass(ticket); }
                public void onUnavailable() { unavailable(ticket); }
                public void onResult(SearchClient.Result place) {
                    if (place == null || place.alias == null || place.alias.high != id.high
                            || place.alias.low != id.low) {
                        unavailable(ticket);
                        return;
                    }
                    Callback receiver = take(ticket);
                    if (receiver != null) receiver.onOwned(place);
                }
            }));
        }

        void checkConflict(Pair id, Pair next) {
            int ticket = ++attempt;
            start(ticket, () -> lookup.resolve(id.high, id.low, new SearchClient.AliasListener() {
                public void onUnavailable() { unavailable(ticket); }
                public void onResolved(PlaceAliasStore.PlaceRef place) {
                    if (attempt != ticket || callback == null) return;
                    if (place != null) unavailable(ticket);
                    else if (next != null) checkConflict(next, null);
                    else pass(ticket);
                }
            }));
        }

        @Override public void run() {
            Runnable handle = cancel;
            callback = null;
            cancel = null;
            if (handle != null) handle.run();
        }
    }
}
