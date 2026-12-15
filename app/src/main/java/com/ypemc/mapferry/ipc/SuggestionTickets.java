package com.ypemc.mapferry.ipc;

import android.os.SystemClock;

import java.util.LinkedHashMap;

import com.ypemc.mapferry.ipc.PlaceAliasStore.Alias;
import com.ypemc.mapferry.ipc.PlaceAliasStore.PlaceRef;
import com.ypemc.mapferry.core.Place;
import com.ypemc.mapferry.core.Provider;

/** In-memory bindings for native home suggestions. The ID must survive selection unchanged. */
final class SuggestionTickets {
    private record Key(Provider provider, String poiId) {}
    private record Entry(Alias alias, String name, long settingsVersion, long expires, Place osm) {}
    private final LinkedHashMap<Key, Entry> entries = new LinkedHashMap<>();
    private PlaceAliasStore.Reservation numbers;

    synchronized Alias issue(PlaceAliasStore store, Provider provider, String id, String name, long version) {
        return issue(store, provider, id, name, version, null);
    }

    synchronized Alias issue(PlaceAliasStore store, Provider provider, String id, String name, long version, Place osm) {
        if (!Provider.online(provider) || !SearchWire.completeId(id)) return null;
        long now = SystemClock.elapsedRealtime();
        entries.values().removeIf(e -> now >= e.expires || e.settingsVersion != version);
        Key key = new Key(provider, id);
        Entry previous = entries.remove(key);
        Alias alias = previous != null && store.issued(previous.alias) ? previous.alias : store.existing(provider, id);
        if (alias == null) alias = reserve(store);
        if (entries.size() >= 100) entries.remove(entries.keySet().iterator().next());
        entries.put(key, new Entry(alias, SearchWire.completeDisplayName(name), version, now + 120_000L, osm));
        return alias;
    }

    // A coordinate-only result also needs a unique native map key. It is
    // self-contained and is never redeemable for online POI details.
    synchronized Alias reserve(PlaceAliasStore store) {
        Alias number = numbers == null ? null : numbers.take(store);
        if (number != null) return number;
        numbers = store.reserveNumbers();
        return numbers.take(store);
    }

    /** Enter can submit a page while its suggestions still exist. Use the same namespace and exact pair. */
    synchronized Alias searchResult(PlaceAliasStore store, Provider provider, String id, String name, long version) {
        return searchResult(store, provider, id, name, version, null);
    }

    synchronized Alias searchResult(PlaceAliasStore store, Provider provider, String id, String name, long version, Place osm) {
        Entry entry = entries.get(new Key(provider, id));
        Alias reserved = entry != null && entry.settingsVersion == version
                && SystemClock.elapsedRealtime() < entry.expires && store.issued(entry.alias) ? entry.alias : null;
        return store.bind(provider, id, name, reserved, osm);
    }

    /** Only an explicit native suggestion detail request can turn a temporary binding into history. */
    synchronized PlaceRef select(PlaceAliasStore store, Alias request, Provider provider, long version) {
        for (var item : entries.entrySet()) {
            Entry e = item.getValue();
            if (e.alias.high != request.high || e.alias.low != request.low) continue;
            Key key = item.getKey();
            if (key.provider != provider || e.settingsVersion != version
                    || SystemClock.elapsedRealtime() >= e.expires || !store.issued(e.alias)) return null;
            store.bind(key.provider, key.poiId, e.name, e.alias, e.osm);
            return new PlaceRef(key.provider, key.poiId, e.name);
        }
        return null;
    }

    synchronized void clear() { entries.clear(); }
}
