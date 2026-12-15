package com.ypemc.mapferry.hook;

import android.os.Handler;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.function.Consumer;

import com.ypemc.mapferry.core.RoadTile;
import com.ypemc.mapferry.core.RoadViewport;

/** One short, coalesced retry of visible OSM requests on the tile worker. */
final class OsmRecovery {
    private static final int MAX_DELAY_MS = 40_000;
    private static final int MAX_WAITING = 24;

    interface Reload {
        void load(RoadTile tile, RoadViewport view, Consumer<byte[]> done);
    }

    private record Miss(RoadTile tile, Consumer<byte[]> done) {}
    private final LinkedHashMap<RoadTile, Long> notified = new LinkedHashMap<>();
    private final ArrayList<Miss> pending = new ArrayList<>();
    private final Handler worker;
    private final Consumer<Consumer<RoadViewport>> sample;
    private final Reload reload;
    private final Runnable wake = this::checkViewport;
    private long due, latest;
    private boolean cancelled;

    OsmRecovery(Handler worker, Consumer<Consumer<RoadViewport>> sample, Reload reload) {
        this.worker = worker;
        this.sample = sample;
        this.reload = reload;
    }

    void defer(RoadTile tile, int delayMs, Consumer<byte[]> done) {
        if (cancelled || delayMs <= 0) {
            done.accept(null);
            return;
        }
        // Holding the very first request on a cold map can leave GeoXP with
        // no background. Let it try a coarser zoom before retaining a retry.
        long now = SystemClock.uptimeMillis();
        Long previous = notified.put(tile, now + delayMs);
        if (notified.size() > 96) notified.remove(notified.keySet().iterator().next());
        if (previous == null || previous <= now || delayMs > MAX_DELAY_MS) {
            done.accept(null);
            return;
        }
        if (pending.size() == MAX_WAITING) pending.remove(0).done.accept(null);
        pending.add(new Miss(tile, done));
        // Replies from the same burst carry slightly different transit times.
        if (due == 0) latest = now + MAX_DELAY_MS;
        long target = Math.min(latest, now + delayMs);
        if (due == 0 || target > due + 100) {
            worker.removeCallbacks(wake);
            due = target;
            worker.postDelayed(wake, due - now + 100L);
        }
    }

    private void checkViewport() {
        due = 0;
        var batch = new ArrayList<>(pending);
        pending.clear();
        sample.accept(view -> {
            if (cancelled) return; // The owning PaintQueue already retired all of these handles.
            for (Miss miss : batch) {
                if (view != null && view.includes(miss.tile)) reload.load(miss.tile, view, miss.done);
                else miss.done.accept(null);
            }
        });
    }

    boolean affects(RoadViewport view) {
        if (cancelled || view == null) return false;
        long now = SystemClock.uptimeMillis();
        for (var miss : notified.entrySet()) {
            RoadTile tile = miss.getKey();
            if (miss.getValue() > now && view.includes(tile) && Math.abs(view.zoom() - tile.zoom()) <= 1) return true;
        }
        return false;
    }

    void cancel() {
        cancelled = true;
        worker.removeCallbacks(wake);
        pending.clear();
        notified.clear();
    }
}
