package com.ypemc.mapferry.ipc;

import android.content.Context;
import java.util.ArrayList;
import java.util.List;
import com.ypemc.mapferry.core.Provider;

/** A deterministic service boundary. Deliberately allows late replies after cancellation. */
public class SearchClient {
    public static final class Result {
        public final String id, name = "广州塔", address = "阅江西路";
        public final double latitude = 23.106, longitude = 113.325;
        public final PlaceAliasStore.Alias alias;
        Result(long high, long low) { id = "fixture-" + low; alias = new PlaceAliasStore.Alias(high, low); }
    }
    public interface AliasListener {
        void onResolved(PlaceAliasStore.PlaceRef ref);
        default void onMapPlace(PlaceAliasStore.PlaceRef ref, Result snapshot) { onResolved(ref); }
        void onUnavailable();
    }
    public interface DetailListener { void onResult(Result place); void onMissing(); void onUnavailable(); }
    public record Call(long high, long low, AliasListener owner, DetailListener detail, boolean[] cancelled) {
        public void found() {
            if (detail != null) detail.onResult(new Result(high, low));
            else owner.onResolved(new PlaceAliasStore.PlaceRef(Provider.AMAP, "fixture-" + low));
        }
        public void missing() { if (detail != null) detail.onMissing(); else owner.onResolved(null); }
        public void unavailable() { if (detail != null) detail.onUnavailable(); else owner.onUnavailable(); }
        public void wrongPair() { detail.onResult(new Result(high ^ 1L, low)); }
        public void marker(long payloadLow) {
            owner.onMapPlace(new PlaceAliasStore.PlaceRef(Provider.AMAP, "fixture-" + low),
                    new Result(high, payloadLow));
        }
    }
    public static final List<Call> calls = new ArrayList<>();
    private static Runnable register(long high, long low, AliasListener owner, DetailListener detail) {
        Call call = new Call(high, low, owner, detail, new boolean[1]);
        calls.add(call);
        return () -> call.cancelled()[0] = true;
    }
    public static Runnable resolveAlias(Context c, long h, long l, AliasListener cb) { return register(h, l, cb, null); }
    public static boolean fromSuggestion;
    public static Runnable fetchAliasDetails(Context c, long h, long l, boolean opened, DetailListener cb) {
        fromSuggestion = opened;
        return register(h, l, null, cb);
    }
}
