package cn.mapsbridge.hook;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;

import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import cn.mapsbridge.ipc.SourceAccess;
import cn.mapsbridge.ipc.TileClient;
import dev.mapsbridge.core.OsmVectorTile;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;
import io.github.libxposed.api.XposedModule;

/** Intercept GeoXP's Paint dispatch, before the host starts the actual RPC. */
final class NativeBasemap {
    private static final String TAG = "MapsBridgeTile";
    private final class Source {
        final Provider provider;
        final RoutePlan.Mode navigation;
        final PaintQueue queue;
        private long nextCheck;
        private boolean credited;

        Source(Provider provider, RoutePlan.Mode navigation) {
            this.provider = provider;
            this.navigation = navigation;
            queue = new PaintQueue(tiles, () -> active == this && roadVisible.getAsBoolean(), (tile, done) -> {
                // Check only on a visible mainland request, once per burst. No
                // navigation hook or polling while the map is idle.
                long now = SystemClock.uptimeMillis();
                if (now >= nextCheck) {
                    nextCheck = now + 1000;
                    checkGuidance.run();
                }
                client.load(provider, tile, navigation, done);
            }, provider == Provider.OSM);
        }
    }

    private final XposedModule module;
    private final GeoXpTiles bridge;
    private final BooleanSupplier roadVisible;
    private final Consumer<Activity> rememberMapType;
    private final Runnable checkGuidance;
    private final Runnable showCredit;
    private final Handler tiles;
    private final TileClient client;
    private HostHooks hooks;
    private volatile Object isolated;
    private volatile Source active;
    private volatile boolean preparing = true;
    private volatile Boolean road;
    private volatile Provider selected;
    private boolean redraw;

    NativeBasemap(XposedModule module, Context app, GeoXpTiles.Revision revision, BooleanSupplier roadVisible,
                  Consumer<Activity> rememberMapType, Runnable checkGuidance, Runnable showCredit)
            throws ReflectiveOperationException {
        this.module = module;
        this.roadVisible = roadVisible;
        this.rememberMapType = rememberMapType;
        this.checkGuidance = checkGuidance;
        this.showCredit = showCredit;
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
        if (old == null) return;
        tiles.post(() -> {
            old.queue.clear();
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
        if (selected != provider) {
            if (isolated != null && (selected != null || hooks == null)) redraw = true;
            if (active != null) suspend();
            selected = provider;
        }
        if (provider == null) {
            if (hooks != null) hooks.discard();
            hooks = null;
        } else {
            if (active != null && active.navigation != mode) suspend();
            if (active == null) active = new Source(provider, mode);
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
            active = new Source(old.provider, old.navigation);
            tiles.post(() -> {
                old.queue.clear();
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
        switch (tile.action(source.provider == Provider.OSM)) {
            case ORIGINAL -> {
                call.restore();
                return;
            }
            case DEFER -> {
                // Complete the original handle without populating the native cache.
                // The visible request will get its own fresh handle and permission check.
                trace("vector-prefetch-deferred");
                call.unavailable(GeoXpTiles.Failure.CANCELED);
                return;
            }
            case LOAD -> { /* ordinary visible tile */ }
        }
        source.queue.submit(tile, call.id, response -> {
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
