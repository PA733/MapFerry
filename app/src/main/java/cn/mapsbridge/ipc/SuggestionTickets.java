package cn.mapsbridge.ipc;

import android.os.SystemClock;

import java.security.SecureRandom;
import java.util.LinkedHashMap;

import dev.mapsbridge.core.Provider;

/** Short-lived service-issued choices. Only selecting one can create a persistent place alias. */
final class SuggestionTickets {
    private record Entry(PlaceAliasStore.PlaceRef place, long settingsVersion, long expires) {}
    private final LinkedHashMap<Long, Entry> entries = new LinkedHashMap<>();
    private final SecureRandom random = new SecureRandom();

    synchronized long issue(Provider provider, String id, String name, long settingsVersion) {
        if ((provider != Provider.AMAP && provider != Provider.BAIDU) || !SearchWire.completeId(id)) return 0;
        long now = SystemClock.elapsedRealtime();
        entries.values().removeIf(entry -> now >= entry.expires);
        // Up to ten recent pages across active Maps windows, regardless of editing speed.
        if (entries.size() >= 100) entries.remove(entries.keySet().iterator().next());
        long ticket;
        do {
            ticket = random.nextLong();
        } while (ticket == 0 || entries.containsKey(ticket));
        entries.put(ticket, new Entry(new PlaceAliasStore.PlaceRef(provider, id, SearchWire.completeDisplayName(name)),
                settingsVersion, now + 120_000L));
        return ticket;
    }

    synchronized PlaceAliasStore.PlaceRef resolve(long ticket, long settingsVersion) {
        Entry entry = entries.get(ticket);
        return entry != null && settingsVersion == entry.settingsVersion && SystemClock.elapsedRealtime() < entry.expires
                ? entry.place : null;
    }

    synchronized void clear() { entries.clear(); }
}
