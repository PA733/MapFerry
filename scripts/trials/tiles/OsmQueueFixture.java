package com.ypemc.mapferry.ipc;

import android.os.Handler;
import android.os.Looper;

import java.util.Arrays;
import java.util.function.Consumer;

import com.ypemc.mapferry.core.VectorFixture;
import com.ypemc.mapferry.core.VectorNetworkFixture;

/** Real Android LruCache and handler. Run next to the existing Binder timeout cases. */
final class OsmQueueFixture {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final VectorNetworkFixture network = new VectorNetworkFixture();
    private final OsmTileQueue.Store store = new OsmTileQueue.Store();
    private long now;
    private OsmTileQueue queue = connect(store);
    private OsmTileQueue connect(OsmTileQueue.Store data) {
        return new OsmTileQueue(handler, Runnable::run, Runnable::run, data, network.source, () -> now);
    }
    private boolean authorized = true;
    private int replies;

    private OsmTileQueue.Request submit(Consumer<byte[]> callback) {
        var request = queue.new Request(VectorFixture.CELL, false, () -> authorized, bytes -> {
            replies++;
            callback.accept(bytes);
        });
        request.start();
        return request;
    }

    private void stale() {
        submit(original -> {
            check(original != null && network.requests == 4);
            now = 4 * 60_000;
            submit(fresh -> {
                check(Arrays.equals(fresh, original) && network.requests == 4);
                now = 6 * 60_000;
                network.status = 404;
                submit(reused -> {
                    check(Arrays.equals(reused, original) && network.requests == 8);
                    now = 16 * 60_000;
                    submit(expired -> check(expired == null));
                });
            });
        });
    }

    private void cooldown() {
        network.status = 429;
        network.retryAfter = "12";
        submit(failed -> {
            check(failed == null && network.requests == 1 && network.source.retryDelayMillis() == 12_000);
            network.status = 200;
            network.advance(11_999);
            submit(paused -> {
                check(paused == null && network.requests == 1 && network.source.retryDelayMillis() == 1);
                network.advance(1);
                submit(recovered -> check(recovered != null && network.requests == 5));
            });
        });
    }

    private void cachedDuringPause() {
        submit(original -> {
            check(original != null && network.requests == 4);
            now = 6 * 60_000;
            network.status = 503;
            network.retryAfter = "bad";
            submit(stale -> {
                check(Arrays.equals(stale, original) && network.requests == 5);
                check(network.source.retryDelayMillis() == 60_000);
                queue.clear();
                queue = connect(store);
                submit(cached -> {
                    check(Arrays.equals(cached, original) && network.requests == 5);
                    // A settings change discards the old store, but keeps the network deadline.
                    queue.clear();
                    queue = connect(new OsmTileQueue.Store());
                    submit(miss -> check(miss == null && network.requests == 5));
                });
            });
        });
    }

    private void catalogCooldown() {
        network.catalogStatus = 503;
        network.responseDate = "Wed, 21 Oct 2015 07:28:00 GMT";
        network.retryAfter = "Wed, 21 Oct 2015 07:28:12 GMT";
        submit(first -> {
            check(first == null && network.catalogs == 1 && network.requests == 0);
            check(network.source.retryDelayMillis() == 12_000);
            network.advance(11_999);
            network.catalogStatus = 200;
            submit(paused -> {
                check(paused == null && network.catalogs == 1 && network.requests == 0);
                network.advance(1);
                submit(recovered -> check(recovered != null && network.catalogs == 2 && network.requests == 4));
            });
        });
    }

    static void start() {
        var shared = new OsmQueueFixture();
        shared.network.timeouts = 1;
        shared.submit(data -> check(data != null));
        shared.submit(data -> check(data != null));

        var exhausted = new OsmQueueFixture();
        exhausted.network.timeouts = 2;
        exhausted.submit(data -> check(data == null));

        var cancel = new OsmQueueFixture();
        cancel.network.timeouts = 1;
        var request = cancel.submit(data -> { throw new AssertionError("Late reply"); });
        cancel.handler.post(request::cancel);

        var revoked = new OsmQueueFixture();
        revoked.network.timeouts = 1;
        revoked.submit(data -> check(data == null));
        revoked.handler.post(() -> revoked.authorized = false);

        var limited = new OsmQueueFixture();
        limited.network.status = 429;
        limited.submit(data -> check(data == null));
        var malformed = new OsmQueueFixture();
        malformed.network.corrupt = true;
        malformed.submit(data -> check(data == null));

        var stale = new OsmQueueFixture();
        stale.stale();
        var cooldown = new OsmQueueFixture();
        cooldown.cooldown();
        var cachedDuringPause = new OsmQueueFixture();
        cachedDuringPause.cachedDuringPause();
        var catalog = new OsmQueueFixture();
        catalog.catalogCooldown();
        shared.handler.postDelayed(() -> {
            check(shared.network.unique() == 4 && shared.network.requests == 5 && shared.replies == 2);
            check(exhausted.network.requests == 5 && exhausted.replies == 1);
            check(cancel.network.requests == 4 && cancel.replies == 0);
            check(revoked.network.requests == 4 && revoked.replies == 1);
            check(limited.network.requests == 1 && limited.replies == 1);
            check(malformed.network.requests == 4 && malformed.replies == 1);
            check(stale.replies == 4);
            check(cooldown.replies == 3 && cachedDuringPause.replies == 4 && catalog.replies == 3);
        }, 2500);
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("OSM tile cache or network retry");
    }
}
