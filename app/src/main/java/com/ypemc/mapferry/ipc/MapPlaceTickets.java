package com.ypemc.mapferry.ipc;

import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BooleanSupplier;

import com.ypemc.mapferry.ipc.PlaceAliasStore.Alias;
import com.ypemc.mapferry.core.Place;
import com.ypemc.mapferry.core.Provider;

/** Browsing a tile must not add the surrounding businesses to the user's search history.
 * Only the reservation counter is durable. Expired reservations remain local misses.
 */
final class MapPlaceTickets {
    record Ticket(Alias alias, Place place, long expires) {}
    private static final int LIMIT = 2048;
    private static final long LIFETIME = 30 * 60_000;
    private static final LinkedHashMap<Long, Ticket> issued = new LinkedHashMap<>();
    private static PlaceAliasStore.Reservation numbers;

    private MapPlaceTickets() {}

    static synchronized List<Ticket> issue(PlaceAliasStore store, List<Place> places, BooleanSupplier current) {
        long now = SystemClock.elapsedRealtime();
        issued.values().removeIf(t -> t.expires <= now);
        List<Ticket> batch = new ArrayList<>();
        for (Place place : places) {
            if (!place.provider.needsKey() || !SearchWire.completeId(place.id)
                    || SearchWire.completeDisplayName(place.name) == null) continue;
            Alias alias = numbers == null ? null : numbers.take(store);
            if (alias == null) {
                numbers = store.reserveNumbers();
                alias = numbers.take(store);
            }
            batch.add(new Ticket(alias, place, now + LIFETIME));
        }
        if (!current.getAsBoolean()) return Collections.emptyList();
        for (Ticket ticket : batch) {
            issued.put(ticket.alias.low, ticket);
            if (issued.size() > LIMIT) issued.remove(issued.keySet().iterator().next());
        }
        return batch;
    }

    static synchronized Place find(Alias alias, Provider source) {
        Ticket ticket = issued.get(alias.low);
        if (ticket == null || ticket.alias.high != alias.high || ticket.place.provider != source
                || SystemClock.elapsedRealtime() >= ticket.expires) return null;
        return ticket.place;
    }

    static synchronized void clear() { issued.clear(); }
}
