package cn.mapsbridge.ipc;

import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.util.LruCache;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import cn.mapsbridge.hook.OsmPaint;
import dev.mapsbridge.core.OpenFreeMap;
import dev.mapsbridge.core.OsmVectorTile;
import dev.mapsbridge.core.RoadTile;

/** Fan out by WGS84 source cell, fan in by GCJ-02 display cell. Confined to the tile handler. */
final class OsmTileQueue {
    interface Landmarks {
        void load(Consumer<List<OsmPaint.Marker>> done);
    }
    private static final String TAG = "MapsBridgeTile";
    private static final long FRESH_MS = 5 * 60_000;
    private static final long STALE_IF_ERROR_MS = 10 * 60_000;
    private static final long RETRY_DELAY_MS = 350;
    private final Handler handler;
    private final Executor downloads, encoder;
    private final OpenFreeMap source;
    private final LongSupplier clock;
    private final Map<RoadTile, Fetch> pending = new HashMap<>();
    private record Cached(OsmVectorTile tile, long expires) {}
    private final LruCache<RoadTile, Cached> cache = new LruCache<>(24 * 1024 * 1024) {
        @Override protected int sizeOf(RoadTile key, Cached value) { return value.tile.estimatedBytes(); }
    };

    OsmTileQueue(Handler handler, Executor downloads, Executor encoder) {
        this(handler, downloads, encoder, new OpenFreeMap(), SystemClock::elapsedRealtime);
    }

    OsmTileQueue(Handler handler, Executor downloads, Executor encoder, OpenFreeMap source, LongSupplier clock) {
        this.handler = handler;
        this.downloads = downloads;
        this.encoder = encoder;
        this.source = source;
        this.clock = clock;
    }

    final class Request {
        final RoadTile target;
        final boolean night;
        final boolean separatePois;
        final Landmarks landmarks;
        final BooleanSupplier allowed;
        final Consumer<byte[]> callback;
        final List<Fetch> dependencies = new ArrayList<>(4);
        final List<OsmVectorTile> sources = new ArrayList<>(4);
        volatile boolean cancelled;

        Request(RoadTile target, boolean night, BooleanSupplier allowed, Consumer<byte[]> callback) {
            this(target, night, false, null, allowed, callback);
        }

        Request(RoadTile target, boolean night, boolean separatePois, Landmarks landmarks,
                BooleanSupplier allowed, Consumer<byte[]> callback) {
            this.target = target;
            this.night = night;
            this.separatePois = separatePois;
            this.landmarks = landmarks;
            this.allowed = allowed;
            this.callback = callback;
        }

        void start() {
            List<RoadTile> cells = OsmVectorTile.covering(target);
            if (cells.isEmpty()) {
                callback.accept(null);
                return;
            }
            for (RoadTile cell : cells) {
                Cached cached = cache.get(cell);
                if (cached != null && cached.expires > clock.getAsLong()) {
                    sources.add(cached.tile);
                    continue;
                }
                Fetch fetch = pending.get(cell);
                if (fetch == null) {
                    fetch = new Fetch(cell);
                    pending.put(cell, fetch);
                }
                dependencies.add(fetch);
                fetch.clients.add(this);
                if (fetch.clients.size() == 1) downloads.execute(fetch);
            }
            if (dependencies.isEmpty()) encode();
        }

        private void encode() {
            if (landmarks != null && !cancelled && allowed.getAsBoolean()) landmarks.load(this::encode);
            else encode(Collections.emptyList());
        }

        private void encode(List<OsmPaint.Marker> places) {
            if (cancelled) return;
            encoder.execute(() -> {
                byte[] bytes = null;
                try {
                    if (!cancelled && allowed.getAsBoolean()) {
                        bytes = OsmPaint.render(target, sources, night, separatePois, places);
                    }
                } catch (IOException | RuntimeException | OutOfMemoryError invalid) {
                    trace("vector-encoding-unavailable");
                }
                byte[] response = bytes;
                handler.post(() -> { if (!cancelled) callback.accept(response); });
            });
        }

        void cancel() {
            cancelled = true;
            for (Fetch fetch : dependencies) {
                if (fetch.clients.remove(this) && fetch.clients.isEmpty() && pending.remove(fetch.cell, fetch)) {
                    fetch.cancel();
                }
            }
            dependencies.clear();
        }
    }

    private final class Fetch implements Runnable {
        final RoadTile cell;
        final List<Request> clients = new java.util.concurrent.CopyOnWriteArrayList<>();
        final OpenFreeMap.Download download = source.new Download(this::authorized);
        final Runnable retry = () -> downloads.execute(this);
        boolean retried;

        Fetch(RoadTile cell) { this.cell = cell; }

        void cancel() {
            handler.removeCallbacks(retry);
            download.cancel();
        }

        private boolean authorized() {
            for (Request request : clients) {
                if (!request.cancelled && request.allowed.getAsBoolean()) return true;
            }
            return false;
        }

        @Override public void run() {
            OsmVectorTile result = null;
            try {
                if (authorized()) result = download.load(cell);
            } catch (OpenFreeMap.InterruptedTransfer interrupted) {
                handler.post(() -> {
                    if (pending.get(cell) != this) return;
                    if (!retried && authorized()) {
                        retried = true;
                        trace("vector-source-retry");
                        handler.postDelayed(retry, RETRY_DELAY_MS);
                    } else complete(null);
                });
                return;
            } catch (IOException | RuntimeException | OutOfMemoryError unavailable) {
                trace("vector-source-unavailable");
            }
            OsmVectorTile tile = result;
            handler.post(() -> complete(tile));
        }

        void complete(OsmVectorTile tile) {
            if (!pending.remove(cell, this)) return;
            long now = clock.getAsLong();
            if (tile != null) {
                cache.put(cell, new Cached(tile, now + FRESH_MS));
            } else {
                // Keep the old expiry. A failed refresh must not extend the
                // lifetime of the last verified tile or admit a different XYZ.
                Cached last = cache.get(cell);
                if (last != null && last.expires + STALE_IF_ERROR_MS > now) {
                    tile = last.tile;
                    trace("vector-source-reused");
                }
            }
            for (Request request : clients) {
                request.dependencies.remove(this);
                if (request.cancelled) continue;
                if (tile == null) {
                    request.cancel();
                    request.callback.accept(null);
                } else {
                    request.sources.add(tile);
                    if (request.dependencies.isEmpty()) request.encode();
                }
            }
        }
    }

    void clear() {
        for (Fetch fetch : pending.values()) fetch.cancel();
        pending.clear();
        cache.evictAll();
    }

    private static void trace(String event) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, event);
    }
}
