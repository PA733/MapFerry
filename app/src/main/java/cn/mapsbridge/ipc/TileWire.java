package cn.mapsbridge.ipc;

import android.os.Build;
import android.os.Bundle;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SharedMemory;
import android.system.ErrnoException;
import android.system.OsConstants;

import java.nio.ByteBuffer;
import java.util.function.Consumer;

import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.OsmVectorTile;
import dev.mapsbridge.core.RoadTile;
import dev.mapsbridge.core.RoutePlan;

/** Separate endpoint from search. Only a small descriptor travels through Binder. */
final class TileWire {
    static final String SERVICE = "cn.mapsbridge.ipc.TileService";
    static final int LOAD = 1, CANCEL = 2, IMAGE = 3, MISS = 4;
    static final int MAX_BYTES = 2 * 1024 * 1024;
    // A cold GeoXP view requests multiple zooms, sometimes more than 20 blocks.
    // This is an upper bound for the queue; each HTTP attempt is much shorter.
    static final int TIMEOUT_MS = 13_000;
    static final int CAPACITY = 64;

    record Request(Provider provider, RoadTile tile, RoutePlan.Mode navigation) {
        Request {
            if (!Provider.online(provider) || tile.zoom() < (provider == Provider.OSM ? OsmVectorTile.MIN_ZOOM : 12)
                    || !tile.mayBeMainland()) {
                throw new IllegalArgumentException();
            }
        }

        Message message(int id, Messenger reply) {
            Message m = Message.obtain(null, LOAD, id, 0);
            m.replyTo = reply;
            Bundle b = m.getData();
            b.putString("source", provider.name());
            b.putInt("x", tile.x());
            b.putInt("y", tile.y());
            b.putInt("z", tile.zoom());
            if (navigation != null) b.putString("trip", navigation.name());
            return m;
        }

        static Request read(Bundle b) {
            String trip = b.getString("trip");
            return new Request(Provider.valueOf(b.getString("source")),
                    new RoadTile(b.getInt("z", -1), b.getInt("x", -1), b.getInt("y", -1)),
                    trip == null ? null : RoutePlan.Mode.valueOf(trip));
        }
    }

    static void reply(Messenger target, int id, byte[] jpeg) {
        if (Build.VERSION.SDK_INT >= 27 && jpeg != null && jpeg.length > 0 && jpeg.length <= MAX_BYTES) {
            try (SharedMemory image = SharedMemory.create("road-tile", jpeg.length)) {
                ByteBuffer out = image.mapReadWrite();
                try {
                    out.put(jpeg);
                } finally {
                    SharedMemory.unmap(out);
                }
                if (image.setProtect(OsConstants.PROT_READ)) {
                    target.send(Message.obtain(null, IMAGE, id, 0, image));
                    return;
                }
            } catch (ErrnoException | RuntimeException | RemoteException unavailable) {
                // A failed transfer is a cache miss. Never retry with an inline bitmap.
            }
        }
        try {
            target.send(Message.obtain(null, MISS, id, 0));
        } catch (RemoteException | RuntimeException disconnected) {
            // The client also has an independent deadline.
        }
    }

    static void receive(Message message, Consumer<byte[]> callback) {
        byte[] bytes = null;
        if (Build.VERSION.SDK_INT >= 27 && message.obj instanceof SharedMemory image) {
            try (image) {
                if (callback != null && message.what == IMAGE && image.getSize() <= MAX_BYTES) {
                    ByteBuffer in = image.mapReadOnly();
                    try {
                        bytes = new byte[in.remaining()];
                        in.get(bytes);
                    } finally {
                        SharedMemory.unmap(in);
                    }
                }
            } catch (ErrnoException | RuntimeException unavailable) {
                bytes = null;
            }
        }
        if (callback != null) callback.accept(bytes);
    }

    private TileWire() {}
}
