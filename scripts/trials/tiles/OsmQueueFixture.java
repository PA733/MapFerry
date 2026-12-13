package cn.mapsbridge.ipc;

import android.os.Handler;
import android.os.Looper;

import java.util.Arrays;
import java.util.function.Consumer;

import dev.mapsbridge.core.VectorFixture;
import dev.mapsbridge.core.VectorNetworkFixture;

/** Real Android LruCache and handler. Run next to the existing Binder timeout cases. */
final class OsmQueueFixture {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final VectorNetworkFixture network = new VectorNetworkFixture();
    private long now;
    private final OsmTileQueue queue = new OsmTileQueue(handler, Runnable::run, Runnable::run,
            network.source, () -> now);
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
        shared.handler.postDelayed(() -> {
            check(shared.network.unique() == 4 && shared.network.requests == 5 && shared.replies == 2);
            check(exhausted.network.requests == 5 && exhausted.replies == 1);
            check(cancel.network.requests == 4 && cancel.replies == 0);
            check(revoked.network.requests == 4 && revoked.replies == 1);
            check(limited.network.requests == 1 && limited.replies == 1);
            check(malformed.network.requests == 4 && malformed.replies == 1);
            check(stale.replies == 4);
        }, 2500);
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("OSM tile cache or network retry");
    }
}
