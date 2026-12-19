package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.ypemc.mapferry.ipc.SourceAccess;
import com.ypemc.mapferry.ipc.TileClient;
import com.ypemc.mapferry.core.MarkerWindow;
import com.ypemc.mapferry.core.OsmVectorTile;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoadTile;
import com.ypemc.mapferry.core.RoadViewport;
import com.ypemc.mapferry.core.RoutePlan;
import io.github.libxposed.api.XposedModule;

/** Intercept GeoXP's Paint dispatch, before the host starts the actual RPC. */
final class NativeBasemap {
    private static final String TAG = "MapsBridgeTile";
    private final class Source {
        final Provider provider;
        final Provider markers;
        final RoutePlan.Mode navigation;
        final PaintQueue queue;
        final OsmRecovery recovery;
        private long nextCheck;
        private boolean credited;
        private final ArrayList<Consumer<RoadViewport>> waiting = new ArrayList<>();
        private RoadViewport lastView;
        private long sampledAt;

        Source(Provider provider, RoutePlan.Mode navigation, Provider markers) {
            this.provider = provider;
            this.markers = markers;
            this.navigation = navigation;
            recovery = provider == Provider.OSM && markerSymbols != null
                    ? new OsmRecovery(tiles, this::settled, this::reload) : null;
            queue = new PaintQueue(tiles, () -> active == this && roadVisible.getAsBoolean(), (tile, done) -> {
                // Check only on a visible mainland request, once per burst. No
                // navigation hook or polling while the map is idle.
                long now = SystemClock.uptimeMillis();
                if (now >= nextCheck) {
                    nextCheck = now + 1000;
                    checkGuidance.run();
                }
                if (markers != null && tile.overview() && cardsReady.getAsBoolean()) {
                    settledMarkers(window -> {
                        if (active != this || !roadVisible.getAsBoolean()) done.accept(null);
                        else load(tile, window, done);
                    });
                } else load(tile, null, done);
            }, provider == Provider.OSM, markers == null ? null : (tile, done) -> {
                if (active == this && cardsReady.getAsBoolean() && roadVisible.getAsBoolean()) {
                    settledMarkers(window -> {
                        if (active == this && roadVisible.getAsBoolean() && window != null && window.includes(tile)) {
                            client.loadMarkers(provider, tile, markers, window, done);
                        } else done.accept(null);
                    });
                } else done.accept(null);
            });
        }

        private void load(RoadTile tile, MarkerWindow view, Consumer<byte[]> done) {
            client.load(provider, tile, navigation, markers, view == null ? null : view.forOverview(), done,
                    recovery == null ? null : delay -> paused(tile, delay, done));
        }

        private void paused(RoadTile tile, int delay, Consumer<byte[]> done) {
            recovery.defer(tile, delay, done);
            long now = SystemClock.uptimeMillis();
            if (delay < 5000 || now < nextNotice || active != this) return;
            nextNotice = now + 5000;
            settled(window -> {
                if (active != this || !recovery.affects(window)) return;
                nextNotice = now + Math.max(60_000, delay);
                main.post(() -> {
                    if (active == this && roadVisible.getAsBoolean()) showPause.run();
                });
            });
        }

        private void reload(RoadTile tile, RoadViewport view, Consumer<byte[]> done) {
            if (active != this || !roadVisible.getAsBoolean()) {
                done.accept(null);
                return;
            }
            trace("vector-resumed");
            // A failed second attempt goes back to GeoXP. Do not build a polling loop.
            MarkerWindow window = markers != null && tile.overview() && cardsReady.getAsBoolean() ? view.markers() : null;
            client.load(provider, tile, navigation, markers, window == null ? null : window.forOverview(), done);
        }

        void clear() {
            if (recovery != null) recovery.cancel();
            queue.clear();
        }

        // Share projection reads for the whole visible burst. Do not start a search
        // for every intermediate frame while Maps flies between two cities.
        private void settledMarkers(Consumer<MarkerWindow> reply) {
            settled(view -> reply.accept(view == null ? null : view.markers()));
        }

        private void settled(Consumer<RoadViewport> reply) {
            if (waiting.size() >= 96) {
                reply.accept(null);
                return;
            }
            waiting.add(reply);
            if (waiting.size() == 1) main.post(() -> {
                if (active == this && lastView != null && SystemClock.uptimeMillis() - sampledAt < 1200
                        && lastView.equals(camera.get())) {
                    deliver(lastView);
                } else main.postDelayed(() -> sample(null, 0, 0), 350);
            });
        }

        private void sample(RoadViewport last, int matches, int attempt) {
            RoadViewport now = active == this ? camera.get() : null;
            int count = now != null && now.equals(last) ? matches + 1 : 0;
            boolean stable = count >= 3;
            if (!stable && active == this && attempt < cameraRechecks) {
                main.postDelayed(() -> sample(now, count, attempt + 1), 160);
                return;
            }
            lastView = stable ? now : null;
            sampledAt = SystemClock.uptimeMillis();
            deliver(lastView);
        }

        private void deliver(RoadViewport settled) {
            tiles.post(() -> {
                var batch = new ArrayList<>(waiting);
                waiting.clear();
                for (var reply : batch) reply.accept(active == this ? settled : null);
            });
        }
    }

    private final XposedModule module;
    private final GeoXpTiles bridge;
    private final BooleanSupplier roadVisible;
    private final BooleanSupplier cardsReady;
    private final Supplier<RoadViewport> camera;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HostSymbols markerSymbols;
    private final int cameraRechecks;
    private final Consumer<Activity> rememberMapType;
    private final Runnable checkGuidance;
    private final Runnable showCredit;
    private final Runnable showPause;
    private long nextNotice;
    private final Handler tiles;
    private final TileClient client;
    private HostHooks hooks;
    private volatile RecommendationReplies mixed;
    private volatile Object isolated;
    private volatile Source active;
    private volatile boolean preparing = true;
    private volatile Boolean road;
    private volatile Provider selected;
    private Provider selectedMarkers;
    private long markerGeneration;
    private boolean redraw;

    NativeBasemap(XposedModule module, Context app, GeoXpTiles.Revision revision, HostSymbols markerSymbols,
                  BooleanSupplier roadVisible,
                  Consumer<Activity> rememberMapType, Runnable checkGuidance, Runnable showCredit,
                  BooleanSupplier cardsReady, Supplier<RoadViewport> camera)
            throws ReflectiveOperationException {
        this.module = module;
        this.cardsReady = cardsReady;
        this.camera = camera;
        this.markerSymbols = markerSymbols;
        // On 26.51 a cross-city jump can still be moving at the ninth 160 ms
        // recheck. Allow the final viewport to settle before releasing the batch.
        cameraRechecks = revision == GeoXpTiles.Revision.MAPS_26_51 ? 16 : 11;
        this.roadVisible = roadVisible;
        this.rememberMapType = rememberMapType;
        this.checkGuidance = checkGuidance;
        this.showCredit = showCredit;
        showPause = () -> Toast.makeText(app, "OpenStreetMap 加载暂停，稍后自动重试", Toast.LENGTH_LONG).show();
        bridge = new GeoXpTiles(app.getClassLoader(), revision);
        HandlerThread thread = new HandlerThread("MapsBridge Paint");
        thread.start();
        tiles = new Handler(thread.getLooper());
        client = new TileClient(app, tiles);
    }

    void install() {
        HostHooks group = new HostHooks(module);
        try {
            group.add(bridge.create, "road-map-cache", chain -> {
                try {
                    isolated = bridge.isolate(chain.getThisObject());
                    trace(isolated == null ? "cache-unavailable" : "cache-isolated");
                } catch (ReflectiveOperationException | RuntimeException | LinkageError unsupported) {
                    isolated = null;
                    trace("cache-unavailable-" + unsupported.getClass().getSimpleName());
                }
                return chain.proceed();
            });
            group.add(bridge.fetch, "road-map-paint", chain -> {
                Source source = active;
                Object network = chain.getThisObject();
                if ((source != null || preparing || selected == Provider.OSM)
                        && isolated == network && !Boolean.FALSE.equals(road)) {
                    try {
                        byte[] body = (byte[]) chain.getArg(1), meta = (byte[]) chain.getArg(2);
                        PaintTile tile = PaintTile.read(body, meta, source == null || source.provider == Provider.OSM);
                        if (tile != null) {
                            GeoXpTiles.Call call = bridge.new Call(network, (Long) chain.getArg(0), body, meta,
                                    (Boolean) chain.getArg(3));
                            if (tiles.post(() -> enqueue(source, tile, call, 0))) return null;
                        } else if (markerSymbols != null && (source == null || replacing(source))) {
                            var recommendations = PaintTile.recommendations(body, meta);
                            if (recommendations != null) {
                                GeoXpTiles.Call call = bridge.new Call(network, (Long) chain.getArg(0), body, meta,
                                        (Boolean) chain.getArg(3));
                                if (tiles.post(() -> recommendations(source, recommendations, call, 0))) return null;
                            }
                        }
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError unsupported) {
                        trace("original-request");
                    }
                }
                return chain.proceed();
            });
            hooks = group;
            group.activate();
        } catch (RuntimeException | LinkageError unavailable) {
            group.discard();
            Log.w(TAG, "Road map integration unavailable");
        }
    }

    /** GeoXP can start requesting the visible area before onResume returns. */
    void resume() {
        if (active == null && hooks != null) preparing = true;
    }

    boolean enabled() { return active != null && isolated != null; }

    /** Main looper only. Revoke before late replies and cancel outstanding work. */
    void suspend() {
        preparing = false;
        Source old = active;
        active = null;
        RecommendationReplies observer = mixed;
        mixed = null;
        if (observer != null) observer.close();
        if (old == null) return;
        tiles.post(() -> {
            old.clear();
            client.close();
        });
    }

    void configure(SourceAccess.MapChoice choice, Activity owner, BasemapTrip trip, Set<RoutePlan.Mode> navigation) {
        Provider provider = choice == null ? null : choice.source();
        RoutePlan.Mode mode = trip == null ? null : trip.mode();
        if (mode != null) {
            if (provider != null && navigation.contains(mode)) {
                // Only legacy all-bound trips retain their original provider. An
                // independent route source is never implicit permission to serve tiles.
                if (choice.followTrip() && provider != trip.provider()) provider = trip.provider();
                else mode = null;
            } else {
                trip.revoke();
                mode = null;
            }
        }
        Provider markers = markerSymbols != null && choice != null && mode == null && (trip == null || !trip.visible())
                ? choice.markers() : null;
        long generation = markers == null ? 0 : choice.generation();
        if (selected != provider || selectedMarkers != markers || markerGeneration != generation) {
            if (isolated != null && (selected != null || hooks == null)) redraw = true;
            if (active != null) suspend();
            selected = provider;
            selectedMarkers = markers;
            markerGeneration = generation;
        }
        if (provider == null) {
            if (hooks != null) hooks.discard();
            hooks = null;
        } else {
            if (active != null && active.navigation != mode) suspend();
            if (active == null) active = new Source(provider, mode, markers);
            if (provider == Provider.OSM && markers != null && mixed == null) {
                try {
                    mixed = new RecommendationReplies(module, markerSymbols);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError unsupported) {
                    trace("mixed-batch-unavailable");
                }
            }
            if (hooks == null) install();
        }
        preparing = false;
        refresh(owner, trip);
    }

    void mapMode(Activity owner, boolean isRoad, boolean changedHere, BasemapTrip trip) {
        Boolean previous = road;
        road = isRoad;
        if (!changedHere || previous == null || previous == isRoad || selected == null || isolated == null) return;
        // Satellite and terrain reuse road/label cache entries even when their image
        // downloads are separate. Flush both directions, retaining the module cache.
        Source old = active;
        if (old != null) {
            active = new Source(old.provider, old.navigation, old.markers);
            tiles.post(() -> {
                old.clear();
                client.cancelAll();
            });
        }
        redraw = true;
        refresh(owner, trip);
    }

    private void refresh(Activity owner, BasemapTrip trip) {
        // Recreating an active navigation UI may end guidance. Apply any pending
        // redraw after its view detaches. Revocation still stops all loads at once.
        if (redraw && (trip == null || !trip.visible()) && owner != null && !owner.isFinishing() && !owner.isDestroyed()) {
            redraw = false;
            try {
                bridge.clearMemory(isolated);
                // The renderer retains its own materials even after forgetting in-memory tiles.
                // Let Maps rebuild the view with its own saved viewport and state.
                rememberMapType.accept(owner);
                owner.recreate();
                trace("map-reloaded");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                Log.w(TAG, "Map refresh unavailable");
            }
        }
    }

    private static boolean replacing(Source source) {
        return source != null && source.provider == Provider.OSM && source.markers != null;
    }

    private void recommendations(Source source, PaintTile.Recommendations batch, GeoXpTiles.Call call, int attempts) {
        if (isolated != call.network || source != null && active != source) {
            call.unavailable(GeoXpTiles.Failure.CANCELED);
            return;
        }
        if (source == null && active != null) {
            recommendations(active, batch, call, attempts);
            return;
        }
        if (attempts < 40 && (source == null && preparing || replacing(source) && !roadVisible.getAsBoolean())) {
            tiles.postDelayed(() -> recommendations(source, batch, call, attempts + 1), 50);
            return;
        }
        if (replacing(source) && roadVisible.getAsBoolean() && cardsReady.getAsBoolean()) {
            try {
                var eligible = batch.covered();
                if (eligible.size() == batch.cells().size()) {
                    byte[] bytes = batch.empty();
                    call.execute(() -> {
                        try {
                            if (active != source || isolated != call.network || !roadVisible.getAsBoolean()) {
                                call.unavailable(GeoXpTiles.Failure.CANCELED);
                            } else if (!call.send(bytes)) call.restore();
                        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                            call.restore();
                        }
                    });
                    return;
                }
                RecommendationReplies replies = mixed;
                if (!eligible.isEmpty() && replies != null) {
                    Object network = call.network;
                    replies.expect(call, batch, eligible,
                            () -> active == source && isolated == network && roadVisible.getAsBoolean());
                }
            } catch (java.io.IOException | RuntimeException | LinkageError unsupported) {
                // Unverified batches keep their original owner.
            }
        }
        call.restore();
    }

    private void enqueue(Source source, PaintTile tile, GeoXpTiles.Call call, int attempts) {
        if (source == null) {
            if (preparing && attempts < 40) {
                tiles.postDelayed(() -> enqueue(active, tile, call, attempts + 1), 50);
            } else if (active != null) {
                enqueue(active, tile, call, 0);
            } else {
                unavailable(null, tile, call);
            }
            return;
        }
        if (active != source || isolated != call.network) {
            unavailable(source, tile, call);
            return;
        }
        if (Boolean.FALSE.equals(road)) {
            call.restore();
            return;
        }
        PaintTile.Action action = tile.action(source.provider == Provider.OSM);
        if (action == PaintTile.Action.ORIGINAL) {
            call.restore();
            return;
        }
        source.queue.submit(tile, call.id, response -> {
            if (action == PaintTile.Action.CACHE_ONLY && response == null) {
                trace("vector-prefetch-deferred");
                call.unavailable(GeoXpTiles.Failure.CANCELED);
                return;
            }
            if (response != null && active == source) {
                try {
                    call.execute(() -> {
                        try {
                            if (active == source && isolated == call.network && roadVisible.getAsBoolean()
                                    && call.send(response)) {
                                if (source.provider == Provider.OSM && !tile.labels()) {
                                    tiles.post(() -> {
                                        if (active != source || source.credited) return;
                                        source.credited = true;
                                        showCredit.run();
                                    });
                                } else if (source.provider != Provider.OSM && tile.labels()) {
                                    tiles.post(() -> {
                                        if (active == source) source.queue.presented(tile.cell());
                                    });
                                }
                                trace((tile.labels() ? "labels-" : "base-") + source.provider);
                                return;
                            }
                        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                            trace("delivery-unavailable");
                        }
                        tiles.post(() -> unavailable(source, tile, call));
                    });
                    return;
                } catch (RuntimeException rejected) {
                    // Let the original executor handle shutdown as it would for a normal tile.
                }
            }
            unavailable(source, tile, call);
        });
    }

    // Only visible, eligible OSM tiles belong to this provider. Checking the
    // complete footprint again here keeps ambiguous edges on the Google path
    // without conflating them with a download failure from the module.
    private void unavailable(Source source, PaintTile tile, GeoXpTiles.Call call) {
        // A late RPC from the previous source can otherwise repopulate the new
        // map's cache after the in-memory flush on a source or map mode change.
        if (isolated != call.network || source != null && active != source) {
            call.unavailable(GeoXpTiles.Failure.CANCELED);
            return;
        }
        Provider provider = source != null ? source.provider : selected;
        if (provider == Provider.OSM && !Boolean.FALSE.equals(road)
                && !OsmVectorTile.covering(tile.cell()).isEmpty()) {
            trace(source == null ? "vector-cancelled" : "vector-retryable");
            call.unavailable(source == null ? GeoXpTiles.Failure.CANCELED : GeoXpTiles.Failure.IO_ERROR);
            return;
        }
        if (tile.labels() && source != null && provider != Provider.OSM) source.queue.labelUnavailable(tile.cell());
        call.restore();
    }

    private static void trace(String event) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, event);
    }
}
