package cn.mapsbridge.hook;

import android.os.Handler;
import android.os.SystemClock;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import dev.mapsbridge.core.RoadTile;

/**
 * One queue per active source, accessed only on the Paint worker. GeoXP can submit
 * all requests for one plane before any of the other. A single download and a single
 * decision cover both orders. Null always means run the original request.
 */
final class PaintQueue {
    private static final int PEER_LIFETIME_MS = 15_000;
    private static final int BASE_WAIT_MS = 900;
    // The reviewed renderer can continue requesting z19/20 road geometry
    // while drawing a single z18 static-label texture over those children.
    private static final int LABEL_LIMIT = 18;
    private static final int MAX_READY_BYTES = 12 * 1024 * 1024;
    private static final int MAX_PENDING = 96;
    private static final int MAX_PRESENTED = 384;
    private static final long PRESENTED_MS = 2 * 60_000;

    interface Loader {
        void load(RoadTile tile, Consumer<byte[]> complete);
    }

    private final Handler worker;
    private final BooleanSupplier visible;
    private final Loader loader;
    private final Map<RoadTile, Pair> pending = new HashMap<>();
    private final Map<RoadTile, Long> presented = new LinkedHashMap<>();
    private int retainedBytes;

    PaintQueue(Handler worker, BooleanSupplier visible, Loader loader) {
        this.worker = worker;
        this.visible = visible;
        this.loader = loader;
    }

    void submit(PaintTile tile, long id, Consumer<byte[]> result) {
        Pair pair = pending.get(tile.cell());
        if (pair == null) {
            if (pending.size() >= MAX_PENDING || !tile.cell().insideMainland()) {
                result.accept(null);
                return;
            }
            pair = new Pair(tile.cell());
            pending.put(pair.cell, pair);
        }
        pair.attach(tile.labels(), id, result);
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
        presented.clear();
        for (Pair pair : new ArrayList<>(pending.values())) {
            pair.release();
            pair.respond(null);
        }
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
        final ArrayList<Slot> slots = new ArrayList<>(2);
        boolean roads, labels;
        byte[] texture;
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
                    respond(texture);
                    if (roads && labels) release();
                }
            } else if (slots.size() == 1) load();
        }

        void load() {
            if (pending.get(cell) != this) return;
            if (visible.getAsBoolean()) {
                try {
                    loader.load(cell, this::ready);
                } catch (RuntimeException | LinkageError unavailable) {
                    ready(null);
                }
            } else if (attempts++ < 6) worker.postDelayed(this::load, 70);
            else ready(null);
        }

        void ready(byte[] jpeg) {
            if (pending.get(cell) != this || resolved) return;
            resolved = true;
            if (jpeg != null && visible.getAsBoolean()) {
                try {
                    texture = PaintTile.response(cell, jpeg);
                    retainedBytes += texture.length;
                } catch (IOException | RuntimeException | OutOfMemoryError invalid) {
                    // Invalid images and allocation failures keep the host map.
                }
            }
            // On 26.49 the label plane carries the visible raster. Sending only a
            // synthetic base while Google supplies its labels can leave a black cell.
            if (texture != null && !labels && presented.getOrDefault(cover, 0L) <= SystemClock.uptimeMillis()) {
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
            respond(texture);
            if (roads && (labels || cell.zoom() > LABEL_LIMIT) || retainedBytes > MAX_READY_BYTES) release();
            else worker.postDelayed(expiry, PEER_LIFETIME_MS);
        }

        void covered() {
            waiting = false;
            respond(texture);
            // No same-zoom label will follow a child of the final label level.
            release();
        }

        void missingLabels() {
            if (!waiting) return;
            waiting = false;
            worker.removeCallbacks(timeout);
            retainedBytes -= texture.length;
            texture = null;
            respond(null);
            if (cell.zoom() > LABEL_LIMIT) release();
            else worker.postDelayed(expiry, PEER_LIFETIME_MS);
        }

        void respond(byte[] response) {
            for (Slot slot : slots) if (slot.label) slot.respond(response);
            for (Slot slot : slots) if (!slot.label) slot.respond(response);
        }

        void release() {
            if (pending.remove(cell, this) && texture != null) retainedBytes -= texture.length;
            worker.removeCallbacks(timeout);
            worker.removeCallbacks(expiry);
        }
    }
}
