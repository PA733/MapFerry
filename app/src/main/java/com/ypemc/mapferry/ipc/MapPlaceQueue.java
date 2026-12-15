package com.ypemc.mapferry.ipc;

import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import com.ypemc.mapferry.hook.OsmPaint;
import com.ypemc.mapferry.ipc.MapPlaceTickets.Ticket;
import com.ypemc.mapferry.core.MarkerWindow;
import com.ypemc.mapferry.core.OsmVectorTile;
import com.ypemc.mapferry.core.Place;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoadTile;

/** One page per settled map area. Only the tile handler owns the queue and its in-memory cache. */
final class MapPlaceQueue {
    private static final int GATHER_MS = 180;
    private static final int MAX_WAIT_MS = TileWire.MARKER_TIMEOUT_MS - 350;
    private static final int CACHE_MS = 5 * 60_000;
    private static final String TAG = "MapsBridgeTile";
    private static final TileQuota starts = new TileQuota();

    interface Source {
        List<Ticket> load(Provider provider, MarkerWindow window, BooleanSupplier allowed) throws IOException;
    }

    private record Key(Provider provider, MarkerWindow window) {}
    private record Cached(long expires, List<Ticket> places) {}
    private final Map<Key, Cached> cache = new LinkedHashMap<>(32, .75f, true);
    private final Map<Key, Group> pending = new LinkedHashMap<>();
    private final Handler handler;
    private final Executor worker;
    private final Source source;
    private final Runnable pump = this::startNext;
    private boolean running, scheduled;
    private long retryAfter;

    MapPlaceQueue(Handler handler, Executor worker, Source source) {
        this.handler = handler;
        this.worker = worker;
        this.source = source;
    }

    final class Request {
        final RoadTile tile;
        final Key key;
        final BooleanSupplier allowed;
        final Consumer<List<OsmPaint.Marker>> reply;
        final long deadline = SystemClock.elapsedRealtime() + MAX_WAIT_MS;
        final Runnable timeout = () -> finish(null);
        volatile boolean cancelled;

        Request(RoadTile tile, Provider provider, MarkerWindow window, BooleanSupplier allowed,
                Consumer<List<OsmPaint.Marker>> reply) {
            this.tile = tile;
            this.key = new Key(provider, window);
            this.allowed = allowed;
            this.reply = reply;
        }

        boolean current() {
            return !cancelled && SystemClock.elapsedRealtime() < deadline && allowed.getAsBoolean();
        }

        void start() {
            if (!key.window.includes(tile) || !OsmVectorTile.coversDisplay(tile) || !current()) {
                finish(null);
                return;
            }
            long now = SystemClock.elapsedRealtime();
            Cached found = cache.get(key);
            if (found != null && now < found.expires) {
                finish(found.places);
                return;
            }
            if (now < retryAfter) {
                finish(null);
                return;
            }
            pending.computeIfAbsent(key, Group::new).clients.add(this);
            handler.postDelayed(timeout, MAX_WAIT_MS);
            schedule(GATHER_MS);
        }

        void cancel() {
            cancelled = true;
            handler.removeCallbacks(timeout);
            Group job = pending.get(key);
            if (job != null && job.clients.remove(this) && job.clients.isEmpty()) pending.remove(key);
        }

        void finish(List<Ticket> places) {
            if (cancelled) return;
            List<OsmPaint.Marker> labels = new ArrayList<>();
            if (places != null && current()) {
                try {
                    Set<String> seen = new HashSet<>();
                    // Keep major landmarks through the next few zoom levels, without a second
                    // request. A name is not a provider identity, especially at transit hubs.
                    if (!places.isEmpty() && !tile.overview() && tile.zoom() < 16) {
                        Cached overview = cache.get(new Key(key.provider, key.window.forOverview()));
                        if (overview != null && SystemClock.elapsedRealtime() < overview.expires) {
                            append(overview.places, labels, seen, 6);
                        }
                    }
                    append(places, labels, seen, 25);
                    if (!labels.isEmpty()) trace("markers-" + key.provider);
                } catch (RuntimeException | OutOfMemoryError unavailable) {
                    labels.clear();
                    trace("markers-unavailable");
                }
            }
            cancel();
            reply.accept(labels);
        }

        private void append(List<Ticket> places, List<OsmPaint.Marker> labels, Set<String> seen, int limit) {
            for (Ticket ticket : places) {
                Place place = ticket.place();
                int[] xy = tile.anchor(place.coordinates);
                if (xy == null || MapPlaceTickets.find(ticket.alias(), key.provider) != place || !seen.add(place.id)) continue;
                labels.add(new OsmPaint.Marker(xy[0], xy[1], place.name, place.details.category,
                        ticket.alias().high, ticket.alias().low));
                if (labels.size() == limit) return;
            }
        }
    }

    private final class Group {
        final Key key;
        final List<Request> clients = new CopyOnWriteArrayList<>();
        Group(Key key) { this.key = key; }

        boolean allowed() {
            for (Request client : clients) if (client.current()) return true;
            return false;
        }

        void fetch() {
            List<Ticket> result = null;
            try {
                if (allowed()) result = source.load(key.provider, key.window, this::allowed);
            } catch (IOException | RuntimeException | OutOfMemoryError unavailable) {
                trace("markers-query-unavailable");
            }
            List<Ticket> page = result;
            handler.post(() -> complete(page));
        }

        void complete(List<Ticket> page) {
            running = false;
            if (pending.remove(key, this)) {
                long now = SystemClock.elapsedRealtime();
                if (allowed()) {
                    if (page == null) retryAfter = now + 30_000;
                    else {
                        cache.put(key, new Cached(now + CACHE_MS, page));
                        if (cache.size() > 48) cache.remove(cache.keySet().iterator().next());
                    }
                }
                for (Request client : clients) client.finish(page);
            }
            schedule(0);
        }
    }

    private void schedule(long delay) {
        if (!running && !scheduled && !pending.isEmpty()) scheduled = handler.postDelayed(pump, delay);
    }

    private void startNext() {
        scheduled = false;
        long now = SystemClock.elapsedRealtime();
        Group best = null;
        // Prefer the block covering the most visible cells. Never send a backlog after its clients expired.
        for (Group group : new ArrayList<>(pending.values())) {
            if (!group.allowed() || now < retryAfter) {
                for (Request client : group.clients) client.finish(null);
            } else if (best == null || group.clients.size() > best.clients.size()) best = group;
        }
        if (best == null) return;
        long delay = starts.reserve(best.key.provider, now);
        if (delay > 0) {
            schedule(delay);
            return;
        }
        running = true;
        worker.execute(best::fetch);
    }

    void clear() {
        handler.removeCallbacks(pump);
        scheduled = false;
        retryAfter = 0;
        cache.clear();
        for (Group job : new ArrayList<>(pending.values())) {
            for (Request client : job.clients) client.finish(null);
        }
    }

    private static void trace(String event) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, event);
    }
}
