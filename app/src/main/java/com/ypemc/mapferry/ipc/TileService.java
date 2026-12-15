package com.ypemc.mapferry.ipc;

import android.app.Service;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.SystemClock;
import android.util.Log;
import android.util.LruCache;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import com.ypemc.mapferry.hook.OsmPaint;
import com.ypemc.mapferry.ui.SearchSettings;
import com.ypemc.mapferry.core.PlaceSearch;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoadTile;
import com.ypemc.mapferry.core.RoutePlan;
import com.ypemc.mapferry.core.StaticRoadMap;

/** Bound by the verified Maps process. Search and routing have separate queues and Binder endpoints. */
public final class TileService extends Service {
    private static final long BLOCK_LIFETIME_MS = 5 * 60_000;
    private static final int PARALLEL = 3;
    private static final String TAG = "MapsBridgeTile";
    // A newly started module process has no tickets for the previous process's visible labels.
    private static final AtomicLong VERSION = new AtomicLong(SystemClock.elapsedRealtimeNanos());

    private static volatile WeakReference<TileService> live = new WeakReference<>(null);
    // Keep the rate limit when Maps unbinds and immediately opens another connection.
    private static final TileQuota quota = new TileQuota();
    // Maps unbinds on background. Reuse only the source data in this process
    // and replace the entire store on a settings change, including late writes.
    private static volatile OsmTileQueue.Store vectorStore = new OsmTileQueue.Store();

    private record Client(IBinder binder, int id) {}
    private record Block(Provider provider, RoadTile area, RoutePlan.Mode navigation) {}
    private record Image(Bitmap bitmap, long expires) {}
    private record Request(Client client, Messenger reply, RoadTile tile, long deadline, long version) {}

    private static final class Job {
        final StaticRoadMap frame;
        final Block block;
        final long version;
        final StaticRoadMap.Download download = new StaticRoadMap.Download();
        final Map<Client, Request> clients = new LinkedHashMap<>();
        boolean running;
        boolean retried;
        volatile boolean cancelled;

        Job(StaticRoadMap frame, Block block, long version) {
            this.frame = frame;
            this.block = block;
            this.version = version;
        }
    }

    private final Map<Block, Job> jobs = new LinkedHashMap<>();
    private final Map<Client, Request> requests = new LinkedHashMap<>();
    private final Map<Client, OsmTileQueue.Request> vectors = new LinkedHashMap<>();
    private final Map<Client, MapPlaceQueue.Request> markers = new LinkedHashMap<>();
    private final ExecutorService places = Executors.newSingleThreadExecutor();
    private MapPlaceQueue mapPlaces;
    private OsmTileQueue osm;
    private final LruCache<Block, Image> cache = new LruCache<>(28 * 1024 * 1024) {
        @Override protected int sizeOf(Block block, Image value) {
            return value.bitmap.getAllocationByteCount();
        }
    };
    private final ExecutorService downloads = Executors.newFixedThreadPool(PARALLEL);
    private final ExecutorService encoder = Executors.newSingleThreadExecutor();
    private final HandlerThread thread = new HandlerThread("MapsBridge tiles", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    private final Runnable pump = this::startNext;
    private Handler queue;
    private Messenger endpoint;
    private SearchSettings settings;
    private long version;
    private int running;
    private boolean scheduled;
    private volatile boolean closed;

    @Override public void onCreate() {
        super.onCreate();
        thread.start();
        queue = new Handler(thread.getLooper(), this::receive);
        endpoint = new Messenger(queue);
        settings = new SearchSettings(this);
        version = VERSION.get();
        osm = new OsmTileQueue(queue, downloads, encoder, vectorStore);
        mapPlaces = new MapPlaceQueue(queue, places, (provider, window, allowed) -> {
            SearchSettings.Profile profile = settings.load(provider);
            if (profile == null || !allowed.getAsBoolean()) return null;
            var page = new PlaceSearch().mapPlaces(provider, window, profile.key, profile.signingKey);
            if (page.isEmpty() || !allowed.getAsBoolean()) return Collections.emptyList();
            try (PlaceAliasStore store = new PlaceAliasStore(this)) {
                return MapPlaceTickets.issue(store, page, allowed);
            }
        });
        live = new WeakReference<>(this);
    }

    static long generation() { return VERSION.get(); }

    static void settingsChanged() {
        vectorStore = new OsmTileQueue.Store();
        VERSION.incrementAndGet();
        MapPlaceTickets.clear();
        TileService service = live.get();
        if (service != null) service.queue.post(service::checkVersion);
    }

    @Override public IBinder onBind(Intent intent) {
        return Build.VERSION.SDK_INT >= 27 ? endpoint.getBinder() : null;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        stopSelf(startId);
        return START_NOT_STICKY;
    }

    private boolean receive(Message msg) {
        if (closed || msg.replyTo == null || !SearchService.isMapsUid(getPackageManager(), msg.sendingUid)) return true;
        checkVersion();
        Client client = new Client(msg.replyTo.getBinder(), msg.arg1);
        if (msg.what == TileWire.CANCEL) {
            cancel(client);
            return true;
        }
        if (msg.what != TileWire.LOAD || requests.containsKey(client)) return true;
        try {
            if (requests.size() < TileWire.CAPACITY && enqueue(client, msg.replyTo, TileWire.Request.read(msg.getData()))) {
                return true;
            }
        } catch (RuntimeException invalid) {
            cancel(client);
        }
        TileWire.reply(msg.replyTo, client.id, null);
        return true;
    }

    private void loadPlaces(Request request, TileWire.Request input, Consumer<List<OsmPaint.Marker>> done) {
        MapPlaceQueue.Request labels = mapPlaces.new Request(input.tile(), input.markers(), input.window(),
                () -> !closed && request.version == VERSION.get() && request.client.binder.isBinderAlive()
                        && SystemClock.elapsedRealtime() < request.deadline
                        && settings.engines().allowsMarkers(input.provider(), input.markers()), done);
        markers.put(request.client, labels);
        labels.start();
    }

    private boolean enqueue(Client client, Messenger reply, TileWire.Request input) {
        if (!settings.mayLoadTiles(input.provider(), input.navigation())) return false;
        long now = SystemClock.elapsedRealtime();
        Request request = new Request(client, reply, input.tile(), now + TileWire.TIMEOUT_MS - 400, version);
        // Both static map providers supply light imagery even when Android uses dark mode.
        boolean night = input.provider() == Provider.OSM
                && (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (input.markersOnly()) {
            if (!settings.engines().allowsMarkers(input.provider(), input.markers())) return false;
            requests.put(client, request);
            loadPlaces(request, input, labels -> {
                byte[] data = null;
                try {
                    data = OsmPaint.markers(input.tile(), labels, night,
                            input.markers() == Provider.AMAP ? "高德地图" : "百度地图");
                } catch (IOException | RuntimeException | OutOfMemoryError invalid) {
                    // Do not replace the original plane if the optional labels cannot be encoded.
                }
                finish(request, data);
            });
            return true;
        }
        if (input.provider() == Provider.OSM) {
            requests.put(client, request);
            OsmTileQueue.Request vector = osm.new Request(input.tile(), night, input.separatePois(),
                    input.markers() == null ? null : done -> loadPlaces(request, input, done),
                    () -> !closed && request.version == VERSION.get() && request.client.binder.isBinderAlive()
                            && SystemClock.elapsedRealtime() < request.deadline
                            && settings.mayLoadTiles(Provider.OSM, input.navigation()),
                    data -> finish(request, data));
            vectors.put(client, vector);
            vector.start();
            return true;
        }
        // Recheck the full footprint here too. The IPC caller cannot supply a URL or a custom centre.
        StaticRoadMap frame = StaticRoadMap.covering(input.provider(), input.tile());
        if (frame == null) return false;
        Block key = new Block(input.provider(), frame.area, input.navigation());
        requests.put(client, request);
        Image existing = cache.get(key);
        if (existing != null && existing.expires > now) {
            encode(key, existing.bitmap, request);
        } else {
            if (quota.coolingDown(input.provider(), version, now)) {
                requests.remove(client);
                return false;
            }
            Job job = jobs.computeIfAbsent(key, k -> new Job(frame, k, version));
            job.clients.put(client, request);
            schedule(60);
        }
        return true;
    }

    private void schedule(long delay) {
        if (!closed && !scheduled && running < PARALLEL && !jobs.isEmpty()) {
            scheduled = queue.postDelayed(pump, delay);
        }
    }

    // All scheduling, cache lookups and completion checks run on the tile handler.
    // Spread starts evenly, giving a newer viewport priority over stale zoom levels.
    private void startNext() {
        scheduled = false;
        if (closed) return;
        checkVersion();
        long now = SystemClock.elapsedRealtime();
        for (Request r : new ArrayList<>(requests.values())) {
            if (!r.client.binder.isBinderAlive()) cancel(r.client);
            else if (r.deadline <= now) finish(r, null);
        }
        if (running >= PARALLEL) return;
        Job candidate = null;
        for (Job job : jobs.values()) {
            if (!job.running && !job.clients.isEmpty()) candidate = job;
        }
        if (candidate == null) return;
        Provider provider = candidate.block.provider;
        if (quota.coolingDown(provider, version, now)) {
            for (Job job : new ArrayList<>(jobs.values())) {
                if (!job.running && job.block.provider == provider) complete(job, null);
            }
            return;
        }
        long delay = quota.reserve(provider, now);
        if (delay > 0) {
            schedule(delay);
            return;
        }
        Job next = candidate;
        next.running = true;
        running++;
        downloads.execute(() -> fetch(next));
        schedule(0);
    }

    private void fetch(Job job) {
        Bitmap result = null;
        try {
            SearchSettings.Profile profile = settings.load(job.block.provider);
            if (profile != null && !closed && !job.cancelled && job.version == VERSION.get()
                    && settings.mayLoadTiles(job.block.provider, job.block.navigation)) {
                if (quota.coolingDown(job.block.provider, job.version, SystemClock.elapsedRealtime())) {
                    throw new IOException("Static map delayed");
                }
                byte[] image = job.download.fetch(job.frame, profile.key, profile.signingKey);
                if (!job.cancelled && !closed) result = RoadRaster.decode(job.frame, image);
            }
        } catch (StaticRoadMap.Unavailable error) {
            if (!job.cancelled && job.version == VERSION.get()) {
                boolean throttled = quota.reject(job.block.provider, job.version,
                        SystemClock.elapsedRealtime(), error.code);
                if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "static-map-status-" + error.code);
                if (throttled && !job.retried) {
                    queue.post(() -> {
                        running--;
                        job.running = false;
                        job.retried = true;
                        schedule(0);
                    });
                    return;
                }
            }
        } catch (IOException | RuntimeException | OutOfMemoryError unavailable) {
            // Do not report raw network exceptions, image data or view coordinates.
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "static-map-unavailable");
        }
        Bitmap response = result;
        queue.post(() -> complete(job, response));
    }

    private void complete(Job job, Bitmap result) {
        if (job.running) running--;
        if (closed) return;
        if (jobs.remove(job.block, job)) {
            boolean current = !job.cancelled && job.version == VERSION.get();
            if (current && result != null) {
                cache.put(job.block, new Image(result, SystemClock.elapsedRealtime() + BLOCK_LIFETIME_MS));
            }
            for (Request r : job.clients.values()) {
                if (current && result != null) encode(job.block, result, r);
                else finish(r, null);
            }
        }
        schedule(0);
    }

    private void encode(Block block, Bitmap image, Request request) {
        encoder.execute(() -> {
            byte[] result = null;
            try {
                if (!closed && request.version == VERSION.get()
                        && request.deadline > SystemClock.elapsedRealtime()) {
                    result = RoadRaster.cut(image, block.area, request.tile);
                }
            } catch (IOException | RuntimeException | OutOfMemoryError unavailable) {
                // Fall back as a pair if any part of the transfer failed.
            }
            byte[] bytes = result;
            queue.post(() -> finish(request, bytes));
        });
    }

    private void finish(Request request, byte[] image) {
        if (requests.get(request.client) != request) return;
        OsmTileQueue.Request vector = vectors.get(request.client);
        cancel(request.client);
        boolean current = request.version == VERSION.get() && SystemClock.elapsedRealtime() < request.deadline;
        int retry = current && image == null && vector != null ? vector.retryDelayMillis() : 0;
        if (!current) image = null;
        if (!closed) TileWire.reply(request.reply, request.client.id, image, retry);
    }

    private void cancel(Client client) {
        if (requests.remove(client) == null) return;
        MapPlaceQueue.Request labels = markers.remove(client);
        if (labels != null) labels.cancel();
        OsmTileQueue.Request vector = vectors.remove(client);
        if (vector != null) {
            vector.cancel();
            return;
        }
        for (Iterator<Job> it = jobs.values().iterator(); it.hasNext();) {
            Job job = it.next();
            if (job.clients.remove(client) == null) continue;
            if (job.clients.isEmpty()) {
                it.remove();
                job.cancelled = true;
                if (job.running) job.download.cancel();
            }
            break;
        }
    }

    private void checkVersion() {
        long current = VERSION.get();
        if (current != version) {
            reset();
            version = current;
            osm = new OsmTileQueue(queue, downloads, encoder, vectorStore);
        }
    }

    private void reset() {
        queue.removeCallbacks(pump);
        scheduled = false;
        for (Request request : new ArrayList<>(requests.values())) finish(request, null);
        cache.evictAll();
        osm.clear();
        mapPlaces.clear();
    }

    @Override public void onDestroy() {
        closed = true;
        if (live.get() == this) live.clear();
        queue.post(() -> {
            reset();
            downloads.shutdownNow();
            places.shutdownNow();
            encoder.shutdownNow();
            thread.quitSafely();
        });
        super.onDestroy();
    }
}
