package com.ypemc.mapferry.hook;

import android.os.Handler;
import android.os.SystemClock;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import com.ypemc.mapferry.core.OsmVectorTile;
import com.ypemc.mapferry.core.RoadTile;

/**
 * One queue per active source, accessed only on the Paint worker. GeoXP can submit
 * all requests for one plane before any of the other. Raster planes depend on one
 * another. Vector responses can be used independently, even on base-only views.
 */
final class PaintQueue {
    private static final int PEER_LIFETIME_MS = 15_000;
    private static final int BASE_WAIT_MS = 900;
    // The reviewed renderer can continue requesting z19/20 road geometry
    // while drawing a single z18 static-label texture over those children.
    private static final int LABEL_LIMIT = 18;
    private static final int MAX_READY_BYTES = 12 * 1024 * 1024;
    private static final int MAX_PENDING = 96;
    private static final int MAX_VECTOR_CELLS = 192;
    private static final long VECTOR_LIFETIME_MS = 2 * 60_000;
    private static final int MAX_PRESENTED = 384;
    private static final long PRESENTED_MS = 2 * 60_000;

    interface Loader {
        void load(RoadTile tile, Consumer<byte[]> complete);
    }

    private final Handler worker;
    private final BooleanSupplier visible;
    private final Loader loader;
    private final Loader markers;
    private final boolean vector;
    private final Map<RoadTile, Pair> pending = new HashMap<>();
    private final Map<RoadTile, Long> presented = new LinkedHashMap<>();
    private record Cached(PaintTile.Planes planes, long expires) {}
    private final Map<RoadTile, Cached> vectors = new LinkedHashMap<>(32, .75f, true);
    private int retainedBytes;
    private int generation;

    PaintQueue(Handler worker, BooleanSupplier visible, Loader loader) {
        this(worker, visible, loader, false);
    }

    PaintQueue(Handler worker, BooleanSupplier visible, Loader loader, boolean vector) {
        this(worker, visible, loader, vector, null);
    }

    PaintQueue(Handler worker, BooleanSupplier visible, Loader loader, boolean vector, Loader markers) {
        this.worker = worker;
        this.visible = visible;
        this.loader = loader;
        this.vector = vector;
        this.markers = markers;
    }

    private PaintTile.Planes cached(RoadTile cell) {
        if (!vector || !visible.getAsBoolean()) return null;
        Cached hit = vectors.get(cell);
        if (hit == null) return null;
        if (hit.expires > SystemClock.uptimeMillis()) return hit.planes;
        retainedBytes -= vectors.remove(cell).planes.size();
        return null;
    }

    void submit(PaintTile tile, long id, Consumer<byte[]> result) {
        PaintTile.Planes hit = cached(tile.cell());
        if (hit != null) {
            if (tile.labels()) labels(tile.cell(), hit.labels(), null, result);
            else result.accept(hit.base());
            return;
        }
        // Only an exact response already produced for a visible cell may
        // populate a background request. Do not join or initiate downloads.
        if (tile.kind() == PaintTile.Kind.ROAD_PREFETCH) {
            result.accept(null);
            return;
        }
        Pair pair = pending.get(tile.cell());
        if (pair == null) {
            if (pending.size() >= MAX_PENDING || !(vector ? OsmVectorTile.coversDisplay(tile.cell())
                    : tile.cell().insideMainland())) {
                result.accept(null);
                return;
            }
            pair = new Pair(tile.cell());
            pending.put(pair.cell, pair);
        }
        pair.attach(tile.labels(), id, result);
    }

    // Only a successful, visible label request can spend search quota. Geometry never waits for it.
    private void labels(RoadTile cell, byte[] original, byte[] jpeg, Consumer<byte[]> result) {
        if (markers == null || cell.overview() || !visible.getAsBoolean() || !cell.supportsMarkers()) {
            result.accept(original);
            return;
        }
        int ticket = generation;
        class Overlay implements Consumer<byte[]> {
            boolean complete;

            @Override public void accept(byte[] data) {
                if (complete) return;
                complete = true;
                if (ticket != generation || !visible.getAsBoolean()) {
                    result.accept(null);
                    return;
                }
                byte[] response = original;
                if (data != null) {
                    try {
                        response = PaintTile.withMarkers(cell, jpeg, data);
                    } catch (IOException | RuntimeException | OutOfMemoryError invalid) {
                        // Keep the original label plane on any optional overlay failure.
                    }
                }
                result.accept(response);
            }
        }
        Overlay overlay = new Overlay();
        try {
            markers.load(cell, overlay);
        } catch (RuntimeException | LinkageError unavailable) {
            overlay.accept(null);
        }
    }

    private void remember(RoadTile cell, PaintTile.Planes planes) {
        if (planes.size() > MAX_READY_BYTES) return;
        Cached old = vectors.put(cell, new Cached(planes, SystemClock.uptimeMillis() + VECTOR_LIFETIME_MS));
        retainedBytes += planes.size() - (old == null ? 0 : old.planes.size());
        while (retainedBytes > MAX_READY_BYTES || vectors.size() > MAX_VECTOR_CELLS) {
            RoadTile oldest = vectors.keySet().iterator().next();
            retainedBytes -= vectors.remove(oldest).planes.size();
        }
    }

    // GeoXP sometimes reloads the base alone while keeping its previous label
    // texture. Remember only successful deliveries in this specific map session.
    void presented(RoadTile cell) {
        presented.remove(cell);
        presented.put(cell, SystemClock.uptimeMillis() + PRESENTED_MS);
        if (presented.size() > MAX_PRESENTED) presented.remove(presented.keySet().iterator().next());
        if (cell.zoom() != LABEL_LIMIT) return;
        for (Pair pair : new ArrayList<>(pending.values())) {
            if (pair.waiting && pair.cover.equals(cell)) pair.covered();
        }
    }

    void labelUnavailable(RoadTile cell) {
        presented.remove(cell);
        if (cell.zoom() != LABEL_LIMIT) return;
        for (Pair pair : new ArrayList<>(pending.values())) {
            if (pair.waiting && pair.cover.equals(cell)) pair.missingLabels();
        }
    }

    void clear() {
        generation++;
        presented.clear();
        for (Pair pair : new ArrayList<>(pending.values())) {
            pair.release();
            pair.respond(null);
        }
        vectors.clear();
        retainedBytes = 0;
    }

    private static final class Slot {
        final long id;
        final boolean label;
        Consumer<byte[]> result;

        Slot(long id, boolean label, Consumer<byte[]> result) {
            this.id = id;
            this.label = label;
            this.result = result;
        }

        void respond(byte[] response) {
            Consumer<byte[]> sender = result;
            result = null;
            if (sender != null) sender.accept(response);
        }
    }

    private final class Pair {
        final RoadTile cell;
        final RoadTile cover;
        final Runnable timeout = this::missingLabels;
        final Runnable expiry = this::release;
        final Runnable retryVisibility = this::load;
        final ArrayList<Slot> slots = new ArrayList<>(2);
        boolean roads, labels;
        PaintTile.Planes planes;
        byte[] jpeg;
        boolean resolved, waiting;
        int attempts;

        Pair(RoadTile cell) {
            this.cell = cell;
            RoadTile parent = cell;
            while (parent.zoom() > LABEL_LIMIT) parent = parent.parent();
            cover = parent;
        }

        void attach(boolean label, long id, Consumer<byte[]> result) {
            for (Slot slot : slots) if (slot.id == id && slot.label == label) return;
            if (slots.size() >= 8) {
                result.accept(null);
                return;
            }
            slots.add(new Slot(id, label, result));
            if (label) labels = true;
            else roads = true;
            if (resolved) {
                if (labels || !waiting) {
                    respond(planes);
                    if (roads && labels) release();
                }
            } else if (slots.size() == 1) load();
        }

        void load() {
            if (pending.get(cell) != this) return;
            // Maps can publish the first layer controller 1.55 s after resume.
            if (!visible.getAsBoolean()) {
                if (attempts++ < (vector ? 28 : 6)) worker.postDelayed(retryVisibility, 70);
                else ready(null);
                return;
            }
            try {
                loader.load(cell, this::ready);
            } catch (RuntimeException | LinkageError unavailable) {
                ready(null);
            }
        }

        void ready(byte[] bytes) {
            if (pending.get(cell) != this || resolved) return;
            resolved = true;
            if (bytes != null && visible.getAsBoolean()) {
                try {
                    planes = PaintTile.Planes.read(cell, bytes, vector);
                    if (!vector) {
                        if (markers != null && cell.supportsMarkers()) jpeg = bytes;
                        retainedBytes += retainedSize();
                    }
                } catch (IOException | RuntimeException | OutOfMemoryError invalid) {
                    // Invalid images and allocation failures keep the host map.
                }
            }
            if (vector) {
                // Never keep a failed decision. GeoXP retries must be able to
                // request the same cell immediately, in either plane order.
                release();
                if (planes != null) remember(cell, planes);
                respond(planes);
                return;
            }
            // On 26.49 the label plane carries the visible raster. Sending only a
            // synthetic base while Google supplies its labels can leave a black cell.
            if (planes != null && !labels && presented.getOrDefault(cover, 0L) <= SystemClock.uptimeMillis()) {
                waiting = true;
                Pair parent = pending.get(cover);
                if (retainedBytes > MAX_READY_BYTES) missingLabels();
                else if (parent != null && parent.labels && !parent.resolved) {
                    // A parent download is already in progress. Only its actual
                    // delivery can authorize using this child's synthetic base.
                    worker.postDelayed(timeout, PEER_LIFETIME_MS);
                } else worker.postDelayed(timeout, BASE_WAIT_MS);
                return;
            }
            respond(planes);
            if (roads && (labels || cell.zoom() > LABEL_LIMIT) || retainedBytes > MAX_READY_BYTES) release();
            else worker.postDelayed(expiry, PEER_LIFETIME_MS);
        }

        void covered() {
            waiting = false;
            respond(planes);
            // No same-zoom label will follow a child of the final label level.
            release();
        }

        void missingLabels() {
            if (!waiting) return;
            waiting = false;
            worker.removeCallbacks(timeout);
            retainedBytes -= retainedSize();
            planes = null;
            jpeg = null;
            respond(null);
            if (cell.zoom() > LABEL_LIMIT) release();
            else worker.postDelayed(expiry, PEER_LIFETIME_MS);
        }

        void respond(PaintTile.Planes response) {
            for (Slot slot : slots) {
                if (!slot.label || slot.result == null) continue;
                if (response == null) slot.respond(null);
                else {
                    Consumer<byte[]> sender = slot.result;
                    slot.result = null;
                    labels(cell, response.labels(), jpeg, sender);
                }
            }
            for (Slot slot : slots) if (!slot.label) slot.respond(response == null ? null : response.base());
        }

        int retainedSize() { return planes.size() + (jpeg == null ? 0 : jpeg.length); }

        void release() {
            if (pending.remove(cell, this) && !vector && planes != null) retainedBytes -= retainedSize();
            worker.removeCallbacks(retryVisibility);
            worker.removeCallbacks(timeout);
            worker.removeCallbacks(expiry);
        }
    }
}
