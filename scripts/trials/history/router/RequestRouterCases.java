package com.ypemc.mapferry.hook;

import com.ypemc.mapferry.ipc.PlaceAliasStore;
import com.ypemc.mapferry.ipc.SearchClient;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Common assertions; the caller supplies either real Maps requests or explicit JVM model doubles. */
final class RequestRouterCases {
    interface Requests {
        Object fromSearch(String feature) throws Exception;
        Object fromHistory(String feature) throws Exception;
        Object copies(String outer, String nested) throws Exception;
    }

    interface Registry {
        PlaceAliasStore.PlaceRef find(long high, long low);
    }

    private static final String PUBLIC = "0x3402ff718c5ff213:0x881f42b46d6c3c0f";
    private static final String ZERO = "0x0:0x0";
    private static final int NORMAL = 0, UNAVAILABLE = 1, CANCEL = 2, WRONG_REPLY = 3;
    private final NativeDetailIdentity router;
    private final Registry registry;
    private final PlaceAliasStore.Alias owned;
    private final SearchClient.Result sample;
    private final SearchClient.Result wrongReply;
    private final String poiId;

    RequestRouterCases(ClassLoader host, Registry registry, PlaceAliasStore.Alias owned, String poiId)
            throws ReflectiveOperationException {
        router = new NativeDetailIdentity(host);
        this.registry = registry;
        this.owned = owned;
        this.poiId = poiId;
        this.sample = result(owned, poiId);
        Constructor<PlaceAliasStore.Alias> aliasCtor = PlaceAliasStore.Alias.class
                .getDeclaredConstructor(long.class, long.class);
        aliasCtor.setAccessible(true);
        this.wrongReply = result(aliasCtor.newInstance(owned.high ^ 1L, owned.low), poiId);
    }

    static String text(long high, long low) {
        return "0x" + Long.toHexString(high) + ":0x" + Long.toHexString(low);
    }

    static SearchClient.Result result(PlaceAliasStore.Alias alias, String poi) throws ReflectiveOperationException {
        Constructor<SearchClient.Result> ctor = SearchClient.Result.class.getDeclaredConstructor(String.class,
                String.class, String.class, double.class, double.class, double.class, PlaceAliasStore.Alias.class);
        ctor.setAccessible(true);
        return ctor.newInstance(poi, "广州塔", "阅江西路", 23.106, 113.325, Double.NaN, alias);
    }

    private static void check(boolean valid, String name) {
        if (!valid) throw new AssertionError(name);
    }

    private static final class Outcome implements NativeDetailIdentity.Callback {
        int calls;
        String outcome = "cancelled";
        SearchClient.Result found;

        @Override public void onPassThrough() { calls++; outcome = "native"; }
        @Override public void onOwned(SearchClient.Result place) { calls++; outcome = "provider"; found = place; }
        @Override public void onUnavailable() { calls++; outcome = "unavailable"; }
    }

    private void exercise(String name, Object request, String expected, int expectedLookups,
                          long high, long low, int reply) throws ReflectiveOperationException {
        exercise(name, request, expected, expectedLookups, 0, reply, text(high, low));
    }

    private void exercise(String name, Object request, String expected, int expectedFetches, int expectedResolves,
                          int reply, String... allowedPairs) throws ReflectiveOperationException {
        check(router.requiresDispatch(request) == (expectedFetches + expectedResolves != 0),
                name + " initial request filter");
        int[] fetches = {0}, resolves = {0}, cancels = {0};
        List<Runnable> replies = new ArrayList<>();
        List<String> allow = Arrays.asList(allowedPairs);
        Outcome outcome = new Outcome();
        Runnable cancel = router.dispatch(request, new NativeDetailIdentity.Lookup() {
            @Override public Runnable fetch(long high, long low, SearchClient.DetailListener callback) {
                check(allow.contains(text(high, low)), name + " changed the fetched identity");
                fetches[0]++;
                replies.add(() -> {
                    if (reply == UNAVAILABLE) callback.onUnavailable();
                    else if (reply == WRONG_REPLY) callback.onResult(wrongReply);
                    else if (registry.find(high, low) == null) callback.onMissing();
                    else callback.onResult(sample);
                    callback.onUnavailable(); // Duplicate or late reply.
                });
                return () -> cancels[0]++;
            }
            @Override public Runnable resolve(long high, long low, SearchClient.AliasListener callback) {
                check(allow.contains(text(high, low)), name + " changed the resolved identity");
                resolves[0]++;
                replies.add(() -> {
                    if (reply == UNAVAILABLE) callback.onUnavailable();
                    else callback.onResolved(registry.find(high, low));
                    callback.onUnavailable();
                });
                return () -> cancels[0]++;
            }
        }, outcome);
        if (reply == CANCEL) {
            cancel.run();
            cancel.run();
        }
        // The first negative ownership lookup can enqueue a check for the second copy.
        for (int i = 0; i < replies.size(); i++) replies.get(i).run();
        check(fetches[0] == expectedFetches && resolves[0] == expectedResolves, name + " lookup counts "
                + fetches[0] + "/" + resolves[0]);
        check(outcome.calls == (reply == CANCEL ? 0 : 1), name + " callback count");
        check(cancels[0] == (reply == CANCEL ? 1 : 0), name + " cancellation count");
        check(expected.equals(outcome.outcome), name + " reached " + outcome.outcome);
        if (outcome.found != null) {
            check(poiId.equals(outcome.found.id) && outcome.found.alias != null
                    && owned.high == outcome.found.alias.high && owned.low == outcome.found.alias.low,
                    name + " delivered a different provider result");
        }
        System.out.println("CASE\t" + name + "\t" + expected + "\t" + fetches[0] + "\t" + resolves[0]);
    }

    void run(Requests requests) throws Exception {
        long high = owned.high, low = owned.low;
        check((high >>> 52) == 0xfff && low != 0, "Expected an issued FFF pair");
        String alias = text(high, low);
        long missingLow = low == 1L ? 2L : 1L;
        long foreignHigh = high ^ 1L;
        String missing = text(high, missingLow);
        String wrongHigh = text(foreignHigh, low);
        exercise("search provider place", requests.fromSearch(alias), "provider", 1, high, low, NORMAL);
        exercise("reopened provider place", requests.fromHistory(alias), "provider", 1, high, low, NORMAL);
        exercise("public Google place", requests.fromSearch(PUBLIC), "native", 0, 0, 0, NORMAL);
        exercise("reopened public Google place", requests.fromHistory(PUBLIC), "native", 0, 0, 0, NORMAL);
        exercise("unissued low in same namespace", requests.fromSearch(missing), "native", 1, high, missingLow, NORMAL);
        exercise("foreign high with issued low", requests.fromSearch(wrongHigh), "native", 1, foreignHigh, low, NORMAL);
        exercise("only outer copy", requests.copies(alias, null), "provider", 1, high, low, NORMAL);
        exercise("only nested copy", requests.copies(null, alias), "provider", 1, high, low, NORMAL);
        exercise("zero placeholder alongside owned copy", requests.copies(ZERO, alias), "provider", 1, high, low, NORMAL);
        exercise("owned outer and public nested", requests.copies(alias, PUBLIC), "unavailable", 0, 1, NORMAL, alias);
        exercise("public outer and owned nested", requests.copies(PUBLIC, alias), "unavailable", 0, 1, NORMAL, alias);
        exercise("owned plus malformed copy", requests.copies(alias, "malformed"), "unavailable", 0, 1, NORMAL, alias);
        exercise("public plus unissued FFF", requests.copies(PUBLIC, missing), "native", 0, 1, NORMAL, missing);
        exercise("both FFF candidates absent", requests.copies(missing, wrongHigh), "native", 0, 2, NORMAL,
                missing, wrongHigh);
        exercise("conflict resolver unavailable", requests.copies(alias, PUBLIC), "unavailable", 0, 1, UNAVAILABLE, alias);
        exercise("unrelated malformed copy", requests.copies("malformed", null), "native", 0, 0, 0, NORMAL);
        exercise("foreign alias in supplier reply", requests.fromSearch(alias), "unavailable", 1, high, low, WRONG_REPLY);
        exercise("cancel during conflict ownership check", requests.copies(alias, PUBLIC), "cancelled", 0, 1, CANCEL, alias);
        exercise("provider unavailable", requests.fromSearch(alias), "unavailable", 1, high, low, UNAVAILABLE);
        exercise("cancel then deliver late result", requests.fromSearch(alias), "cancelled", 1, high, low, CANCEL);
    }
}
